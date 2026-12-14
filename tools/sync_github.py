# -*- coding: utf-8 -*-
"""把 QQbox 本地目录同步到 GitHub 仓库 xiaochongzige/QQbox。

走本机 GitHub MCP 的 HTTP 端点调用 create_repository / push_files，
不依赖 gh CLI，也不需要额外 PAT。分批提交，每批 ≤ MAX_FILES 且 ≤ MAX_BYTES。

  python tools/sync_github.py --root . --repo QQbox
  python tools/sync_github.py --root . --only tools,rules,docs,README.md
"""
import argparse, json, os, sys, urllib.request, time

OWNER, REPO = "xiaochongzige", "QQbox"
MAX_BYTES, MAX_FILES = 900 * 1024, 60
SKIP_DIRS = {".git", "__pycache__", "build", ".gradle", ".idea"}
SKIP_EXT = {".apk", ".idsig", ".zip", ".jks", ".pk8"}


class Mcp:
    def __init__(self):
        cfg = json.loads(os.environ.get("CODEBUDDY_MCP_CONFIG", "{}"))
        srv = cfg["mcpServers"]["github"]
        self.url, self.i = srv["url"], 1
        self.headers = dict(srv["headers"])
        self.headers.update({"Content-Type": "application/json",
                             "Accept": "application/json, text/event-stream"})
        self.call("initialize", {"protocolVersion": "2024-11-05", "capabilities": {},
                                 "clientInfo": {"name": "qqbox-sync", "version": "1.0"}})

    def call(self, method, params):
        body = json.dumps({"jsonrpc": "2.0", "id": self.i, "method": method,
                           "params": params}).encode("utf-8")
        self.i += 1
        req = urllib.request.Request(self.url, data=body, headers=self.headers)
        with urllib.request.urlopen(req, timeout=180) as f:
            raw = f.read().decode("utf-8", errors="replace")
        data = None
        for line in raw.splitlines():
            if line.startswith("data: "):
                try:
                    data = json.loads(line[6:])
                except ValueError:
                    pass
        if data is None:
            data = json.loads(raw)
        if "error" in data:
            raise RuntimeError("MCP error: " + json.dumps(data["error"], ensure_ascii=False)[:400])
        return data.get("result", {})

    def tool(self, name, args):
        r = self.call("tools/call", {"name": name, "arguments": args})
        txt = "".join(c.get("text", "") for c in r.get("content", [])
                      if c.get("type") == "text")
        if r.get("isError"):
            raise RuntimeError("%s 失败: %s" % (name, txt[:400]))
        return txt


def collect(root, only):
    out = []
    for r, ds, fs in os.walk(root):
        ds[:] = [d for d in ds if d not in SKIP_DIRS]
        for f in fs:
            p = os.path.join(r, f)
            rel = os.path.relpath(p, root).replace(os.sep, "/")
            if os.path.splitext(f)[1].lower() in SKIP_EXT:
                continue
            if only and not any(rel == x or rel.startswith(x.rstrip("/") + "/") for x in only):
                continue
            b = open(p, "rb").read()
            try:
                s = b.decode("utf-8")
            except UnicodeDecodeError:
                continue     # 二进制资产已转 .b64 文本
            out.append({"path": rel, "content": s, "_n": len(b)})
    return sorted(out, key=lambda x: x["path"])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=".")
    ap.add_argument("--repo", default=REPO)
    ap.add_argument("--owner", default=OWNER)
    ap.add_argument("--branch", default="main")
    ap.add_argument("--only", default="")
    ap.add_argument("--no-create", action="store_true")
    ap.add_argument("--dry-run", action="store_true")
    a = ap.parse_args()
    only = [x.strip() for x in a.only.split(",") if x.strip()]
    files = collect(a.root, only)
    print("[SCAN] %d files, %d bytes" % (len(files), sum(f["_n"] for f in files)))
    if a.dry_run:
        return 0
    m = Mcp()
    if not a.no_create:
        try:
            print("[REPO]", m.tool("create_repository", {
                "name": a.repo, "description":
                    "QQbox · TV 端与手机版二开源码汇总、上游差异规则与更新移植",
                "private": False, "autoInit": True})[:250])
        except RuntimeError as e:
            print("[REPO] 已存在或跳过:", str(e)[:200])
    batches, cur, size = [], [], 0
    for f in files:
        if cur and (len(cur) >= MAX_FILES or size + f["_n"] > MAX_BYTES):
            batches.append(cur)
            cur, size = [], 0
        cur.append({"path": f["path"], "content": f["content"]})
        size += f["_n"]
    if cur:
        batches.append(cur)
    print("[BATCHES]", len(batches))
    ok = 0
    for i, b in enumerate(batches, 1):
        msg = "chore(qqbox): sync batch %d/%d (%d files)" % (i, len(batches), len(b))
        try:
            r = m.tool("push_files", {"owner": a.owner, "repo": a.repo,
                                      "branch": a.branch, "files": b, "message": msg})
            ok += 1
            print("[OK] %d/%d files=%d %s" % (i, len(batches), len(b), r[:100]))
        except RuntimeError as e:
            print("[FAIL] %d/%d %s" % (i, len(batches), str(e)[:250]))
        time.sleep(0.2)
    print("[SUMMARY] %d/%d batches, %d files" % (ok, len(batches), len(files)))
    return 0 if ok == len(batches) else 1


if __name__ == "__main__":
    sys.exit(main())
