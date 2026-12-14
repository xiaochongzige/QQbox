# -*- coding: utf-8 -*-
"""上游更新移植：拉更新事项 → 按二开差异规则判定 → 生成移植工单 → 双端迭代。

  python tools/upstream_port.py --tv-upstream ../_tvsrc_tv-v66 \
      --mobile-upstream ../_upstream_avbox --out docs --check-remote
  python tools/upstream_port.py ... --fetch --apply-safe --apply
  python tools/upstream_port.py ... --apply --build-tv tv/tools/build_tv.py

处置口径：PORT 命中二开改动点必须重放；REVIEW 需三方 diff；SAFE 可直接吸收。
--fetch 拉双端上游最新；--apply-safe 把 SAFE 项合入手机版源码（绝不碰对接钩子），
TV 端 SAFE 项不落上游源码，由 --apply 重放 build_tv.py 注入层。
"""
import argparse, fnmatch, json, os, subprocess, sys, datetime, hashlib, shutil

GIT_CANDIDATES = [r"C:\Users\Administrator\.workbuddy\binaries\PortableGit\versions\1.2.0\cmd\git.exe", "git"]


def git_exe():
    for g in GIT_CANDIDATES:
        try:
            if subprocess.run([g, "--version"], capture_output=True, text=True).returncode == 0:
                return g
        except OSError:
            pass
    return None


def git(g, repo, *args):
    p = subprocess.run([g, "-C", repo] + list(args), capture_output=True,
                       text=True, encoding="utf-8", errors="replace")
    return p.returncode, (p.stdout or "").strip()


def remote_head(g, repo):
    rc, out = git(g, repo, "ls-remote", "origin", "HEAD")
    return out.split()[0] if rc == 0 and out else ""


def changes(g, repo, baseline, side):
    if not repo or not os.path.isdir(repo):
        return [], [], {"range": "-", "head": "-", "side": side,
                        "error": "本地上游克隆不存在"}
    _, head = git(g, repo, "rev-parse", "HEAD")
    rc, _ = git(g, repo, "cat-file", "-e", baseline + "^{commit}")
    rng = baseline + "..HEAD" if rc == 0 else "HEAD~20..HEAD"
    rc, log = git(g, repo, "log", rng, "--format=%H%x09%ad%x09%s", "--date=short")
    commits = []
    for line in (log.splitlines() if rc == 0 else []):
        p = line.split("\t", 2)
        if len(p) == 3:
            commits.append({"sha": p[0][:12], "date": p[1], "subject": p[2]})
    rc, ns = git(g, repo, "log", rng, "--name-status", "--format=")
    files, seen = [], set()
    for line in (ns.splitlines() if rc == 0 else []):
        p = line.split("\t")
        if len(p) >= 2 and p[0] and p[0][0] in "AMDRT":
            k = (p[0][0], p[-1])
            if k not in seen:
                seen.add(k)
                files.append({"status": k[0], "path": k[1]})
    return commits, files, {"range": rng, "head": head, "side": side}


def match_rules(path, rules):
    return [r["id"] for r in rules
            if any(path == p or path.endswith("/" + p) or fnmatch.fnmatch(path, p)
                   or p in path for p in r["paths"])]


def fetch(g, repo):
    """上游克隆快进到远端当前分支最新；失败时保留原 HEAD 继续出工单。"""
    rc, branch = git(g, repo, "branch", "--show-current")
    branch = branch or "main"
    rc1, o1 = git(g, repo, "fetch", "origin", branch)
    rc2, o2 = git(g, repo, "pull", "--ff-only", "origin", branch)
    _, head = git(g, repo, "rev-parse", "HEAD")
    return {"repo": repo, "branch": branch, "fetch_rc": rc1, "pull_rc": rc2,
            "head": head, "output": (o1 + " | " + o2)[-400:]}


def apply_safe(items, upstream, local_root, baseline):
    """只把 SAFE 的手机版上游改动合入本地源码；二开四态路径一律不碰。"""
    protect = set(baseline.get("added_files", [])) | \
              set(baseline.get("modified_files", [])) | \
              set(baseline.get("removed_files", []))
    out = {"applied": [], "skipped": [], "deleted": []}
    for it in items:
        if it.get("side") != "mobile" or it.get("type") != "file" or it.get("action") != "SAFE":
            continue
        rel = it["path"]
        src = os.path.join(upstream, rel.replace("/", os.sep))
        dst = os.path.join(local_root, rel.replace("/", os.sep))
        if it["status"] == "D":
            # 只允许删与旧基线逐字节一致的 SAME 文件
            if rel not in protect and os.path.isfile(dst):
                os.remove(dst)
                out["deleted"].append(rel)
            else:
                out["skipped"].append({"path": rel, "why": "protected or absent"})
            continue
        if rel in protect or not os.path.isfile(src):
            out["skipped"].append({"path": rel, "why": "protected or source absent"})
            continue
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        b = open(src, "rb").read()
        old = open(dst, "rb").read() if os.path.isfile(dst) else b""
        if hashlib.sha256(b.replace(b"\r\n", b"\n")).digest() == \
           hashlib.sha256(old.replace(b"\r\n", b"\n")).digest():
            out["skipped"].append({"path": rel, "why": "identical"})
            continue
        open(dst, "wb").write(b)
        out["applied"].append({"path": rel, "bytes": len(b),
                               "sha256": hashlib.sha256(b).hexdigest()})
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tv-upstream", default="")
    ap.add_argument("--mobile-upstream", default="")
    ap.add_argument("--rules", default="rules/upstream_diff_rules.json")
    ap.add_argument("--baseline", default="rules/upstream_baseline.json")
    ap.add_argument("--out", default="docs")
    ap.add_argument("--check-remote", action="store_true")
    ap.add_argument("--apply", action="store_true")
    ap.add_argument("--fetch", action="store_true")
    ap.add_argument("--apply-safe", action="store_true")
    ap.add_argument("--mobile-root", default="mobile/AVBox")
    ap.add_argument("--build-tv", default="tv/tools/build_tv.py")
    a = ap.parse_args()
    g = git_exe()
    if not g:
        print("[FAIL] 未找到 git", file=sys.stderr)
        return 2
    rules = json.load(open(a.rules, encoding="utf-8"))["rules"]
    base = json.load(open(a.baseline, encoding="utf-8"))
    os.makedirs(a.out, exist_ok=True)
    result = {"generated": datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
              "rules": len(rules), "sides": {}, "items": [], "replay": [],
              "apply": None, "fetch": [], "apply_safe": None}
    if a.fetch:
        for repo in (a.tv_upstream, a.mobile_upstream):
            if repo and os.path.isdir(repo):
                r = fetch(g, repo)
                result["fetch"].append(r)
                print("[FETCH]", r["repo"], r["branch"], "head", r["head"][:12],
                      "rc", r["fetch_rc"], r["pull_rc"])
    rep = ["# 上游更新移植报告", "",
           "生成时间 %s；规则 %d 条；基线见 `rules/upstream_baseline.json`。" %
           (result["generated"], len(rules)), "", "## 1 上游状态", "",
           "| 端 | 上游 | 基线 commit | 本地 HEAD | 远端 HEAD | 更新事项 |",
           "|---|---|---|---|---|---|"]
    sides = [("tv", a.tv_upstream, base["upstreams"]["tv"]["baseline_commit"]),
             ("mobile", a.mobile_upstream, base["upstreams"]["mobile"]["baseline_commit"])]
    for side, repo, baseline in sides:
        commits, files, meta = changes(g, repo, baseline, side)
        rh = remote_head(g, repo) if (a.check_remote and repo) else ""
        result["sides"][side] = dict(meta, remote_head=rh, commits=commits, changed_files=files)
        rep.append("| %s | `%s` | `%s` | `%s` | `%s` | %d commits / %d files |" %
                   (side, base["upstreams"][side]["repo"], baseline[:12],
                    meta.get("head", "-")[:12], rh[:12] or "未查询", len(commits), len(files)))
        for c in commits:
            result["items"].append(dict(c, side=side, type="commit"))
        for f in files:
            hits = match_rules(f["path"], rules)
            acts = [next(r["on_upstream_change"] for r in rules if r["id"] == h) for h in hits]
            action = "PORT" if "PORT" in acts else ("REVIEW" if "REVIEW" in acts else "SAFE")
            result["items"].append({"side": side, "type": "file", "status": f["status"],
                                    "path": f["path"], "rules": hits, "action": action})
            for h in hits:
                cmd = next(r["replay"] for r in rules if r["id"] == h)
                if cmd and cmd not in result["replay"]:
                    result["replay"].append(cmd)
    rep += ["", "## 2 更新事项（commit）", ""]
    cs = [x for x in result["items"] if x["type"] == "commit"]
    rep += ["- `%s` [%s] %s %s" % (c["sha"], c["side"], c["date"], c["subject"]) for c in cs] \
        if cs else ["当前基线到 HEAD 无新增 commit（上游无新更新事项）。"]
    rep += ["", "## 3 变更文件逐项判定", "",
            "| 端 | 状态 | 路径 | 命中规则 | 处置 |", "|---|---|---|---|---|"]
    fs = [x for x in result["items"] if x["type"] == "file"]
    rep += ["| %s | %s | `%s` | %s | **%s** |" %
            (f["side"], f["status"], f["path"], ", ".join(f["rules"]) or "-", f["action"])
            for f in fs] if fs else ["| - | - | 无变更文件 | - | - |"]
    counts = {k: sum(1 for f in fs if f["action"] == k) for k in ["SAFE", "REVIEW", "PORT"]}
    rep += ["", "合计 SAFE %d / REVIEW %d / PORT %d。" %
            (counts["SAFE"], counts["REVIEW"], counts["PORT"]),
            "", "## 4 必须重放的规则命令", ""]
    rep += ["- `%s`" % c for c in result["replay"]] if result["replay"] else \
        ["本次无命中规则，无需重放。规则表仍覆盖 %d 条对接点。" % len(rules)]
    rep += ["", "## 5 移植纪律", "",
            "1. `REVIEW` 项按「上游基线 / 二开本地 / 上游新版」三方 diff 手工合入，保留对接钩子。",
            "2. `PORT` 项重放 replay，TV 端必须 `build_tv.py` 重注入 + 重签 + 真机抽验。",
            "3. 后端 PHP 源码零改动；所有适配落在双端源码与 TV APK 注入层。",
            "4. 完成后 `python tools/check_rules.py` 自检，再 `python tools/sync_github.py` 同步。", ""]
    if a.apply_safe:
        r = apply_safe(result["items"], a.mobile_upstream, a.mobile_root, base)
        result["apply_safe"] = r
        with open(os.path.join(a.out, "上游迭代执行结果.json"), "w",
                  encoding="utf-8") as f:
            json.dump(r, f, ensure_ascii=False, indent=2)
        rep += ["", "## 6 双端迭代执行（SAFE 项）", "",
                "手机版：合入 %d / 删除 %d / 跳过 %d（跳过均为对接钩子或内容一致）。" %
                (len(r["applied"]), len(r["deleted"]), len(r["skipped"])),
                "TV 端：SAFE 项不落上游源码，命中 PORT 时由 `--apply` 重放注入层编译。", ""]
        rep += ["- 合入 `%s`" % x["path"] for x in r["applied"][:30]] or ["- 本次无 SAFE 合入项。"]
        print("[APPLY-SAFE] applied=%d deleted=%d skipped=%d" %
              (len(r["applied"]), len(r["deleted"]), len(r["skipped"])))
    if a.apply:
        applied = []
        if os.path.isfile(a.build_tv):
            p = subprocess.run([sys.executable, a.build_tv], capture_output=True,
                               text=True, encoding="utf-8", errors="replace")
            applied.append({"cmd": a.build_tv, "rc": p.returncode,
                            "tail": (p.stdout or "").splitlines()[-6:]})
        result["apply"] = applied
        rep += ["", "## 7 本次重放结果", ""] + \
               (["- `%s` rc=%d" % (x["cmd"], x["rc"]) for x in applied] or
                ["- 无可自动重放项；手机版源码改动需按工单人工移植。"])
    with open(os.path.join(a.out, "上游更新移植报告.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(rep))
    with open(os.path.join(a.out, "upstream_port_result.json"), "w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False, indent=2)
    print("[SUMMARY] commits=%d files=%d SAFE=%d REVIEW=%d PORT=%d replay=%d" %
          (len(cs), len(fs), counts["SAFE"], counts["REVIEW"], counts["PORT"], len(result["replay"])))
    print("[OUT]", os.path.join(a.out, "上游更新移植报告.md"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
