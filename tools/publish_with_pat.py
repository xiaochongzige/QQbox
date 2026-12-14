# -*- coding: utf-8 -*-
"""用 GitHub Personal Access Token 新建 QQbox 仓库并推送本地 git 仓库。

当前 WorkBuddy 的 GitHub 连接是安装级 GitHub App token，POST /user/repos 返回
403 Resource not accessible by integration（无「在个人账号下新建仓库」权限）。
提供用户级 PAT 后走本脚本即可完成建仓 + 推送。

需要的权限（二选一）：
  classic PAT: 勾选 repo
  fine-grained PAT: Repository permissions = Administration(read+write) + Contents(read+write)

  set GITHUB_PAT=ghp_xxxx && python tools/publish_with_pat.py
  python tools/publish_with_pat.py --token ghp_xxxx --private
"""
import argparse, json, os, subprocess, sys, urllib.request, urllib.error

OWNER, REPO = "xiaochongzige", "QQbox"
GIT = r"C:\Users\Administrator\.workbuddy\binaries\PortableGit\versions\1.2.0\cmd\git.exe"


def api(token, method, path, payload=None):
    url = "https://api.github.com" + path
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={
        "Authorization": "Bearer " + token,
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "Content-Type": "application/json",
        "User-Agent": "qqbox-publish"})
    with urllib.request.urlopen(req, timeout=60) as f:
        return f.status, json.loads(f.read().decode("utf-8"))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--token", default=os.environ.get("GITHUB_PAT", ""))
    ap.add_argument("--owner", default=OWNER)
    ap.add_argument("--repo", default=REPO)
    ap.add_argument("--root", default=".")
    ap.add_argument("--private", action="store_true")
    a = ap.parse_args()
    if not a.token:
        print("[FAIL] 缺 GITHUB_PAT；classic PAT 勾 repo，或 fine-grained PAT 给 Administration+Contents read/write",
              file=sys.stderr)
        return 2
    try:
        st, me = api(a.token, "GET", "/user")
        print("[AUTH] %s (id=%s)" % (me.get("login"), me.get("id")))
    except urllib.error.HTTPError as e:
        print("[FAIL] token 无效: %s %s" % (e.code, e.read().decode()[:300]), file=sys.stderr)
        return 2
    owner = me.get("login") or a.owner
    try:
        st, r = api(a.token, "POST", "/user/repos", {
            "name": a.repo,
            "description": "QQbox · TV 端与手机版二开源码汇总、上游差异规则与更新移植",
            "private": a.private, "auto_init": False,
            "has_issues": True, "has_wiki": False})
        print("[REPO] created %s" % r.get("html_url"))
    except urllib.error.HTTPError as e:
        body = e.read().decode()
        if e.code == 422 and "already exists" in body:
            print("[REPO] 已存在，直接推送")
        else:
            print("[FAIL] 建仓失败: %s %s" % (e.code, body[:400]), file=sys.stderr)
            return 2
    remote = "https://%s:%s@github.com/%s/%s.git" % (owner, a.token, owner, a.repo)
    g = GIT if os.path.isfile(GIT) else "git"
    cmd = [g, "-C", a.root, "push", "-f", remote, "HEAD:refs/heads/main"]
    p = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    out = ((p.stdout or "") + (p.stderr or "")).replace(a.token, "***")
    print("[PUSH] rc=%d\n%s" % (p.returncode, out[-1500:]))
    if p.returncode == 0:
        print("[OK] https://github.com/%s/%s" % (owner, a.repo))
    return p.returncode


if __name__ == "__main__":
    sys.exit(main())
