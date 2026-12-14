# -*- coding: utf-8 -*-
"""把 apkgen 双端补丁部署到 fixbox.tmde.top。

通道：后台自带 web_downfile（curl 拉取远程 URL 写入 extend/adm/ 下指定目录），
不需要 SSH / 宝塔面板。文件源为已推送到 QQbox 的 tv/backend-apkgen-patch/。

  python deploy_backend_patch.py --verify-only   # 只登录 + 读 meta
  python deploy_backend_patch.py --rollback      # 用 orig/ 回滚五个文件
  python deploy_backend_patch.py                # 部署 new/ 五个文件
"""
import http.cookiejar, urllib.request, urllib.parse, json, sys, argparse, hashlib, os

BASE = "http://fixbox.tmde.top/admin/"
RAW_TPL = "https://raw.githubusercontent.com/xiaochongzige/QQbox/%s/tv/backend-apkgen-patch/"
USER, PWD = "xiaochongge", "131521a"
PAT = os.environ.get("GITHUB_PAT", "")


def head_sha():
    # 固定 commit SHA 而非 main：raw.githubusercontent.com 的 /main/ 有 CDN 缓存，
    # 会拉到上一版文件；SHA 路径首次请求即最新内容，部署幂等可复现。
    r = urllib.request.Request("https://api.github.com/repos/xiaochongzige/QQbox/commits?per_page=1",
            headers=dict({"User-Agent": "qqbox-deploy"}, **({"Authorization": "Bearer " + PAT} if PAT else {})))
    with urllib.request.urlopen(r, timeout=40) as f:
        return json.load(f)[0]["sha"]

# (补丁内相对路径, web_downfile 的 mulu, filename)
FILES = [
    ("apkgen/Store.php",     "app/apkgen/", "Store.php"),
    ("apkgen/ApkGen.php",    "app/apkgen/", "ApkGen.php"),
    ("apkgen/build_cli.php", "app/apkgen/", "build_cli.php"),
    ("api/apkgen.php",       "app/api/",    "apkgen.php"),
    ("view/apkgen.php",      "app/view/",   "apkgen.php"),
]

cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))


def req(url, data=None, timeout=90):
    body = urllib.parse.urlencode(data).encode() if data is not None else None
    r = urllib.request.Request(url, data=body, headers={"User-Agent": "Mozilla/5.0"})
    with op.open(r, timeout=timeout) as f:
        return f.status, f.geturl(), f.read()


def login():
    st, url, b = req(BASE + "index.php?action=login", {"user": USER, "pwd": PWD})
    if "login.php?err=2" in url:
        raise RuntimeError("后台登录失败")
    print("[LOGIN] ok")


def meta():
    st, url, b = req(BASE + "ajax.php?act=app_apkgen_meta")
    d = json.loads(b.decode("utf-8", "replace"))
    if d.get("code") != 200:
        raise RuntimeError("meta 异常: " + str(d)[:300])
    m = d["msg"]
    print("[META] bases=%s counts=%s tv_base=%s" % (
        [(x["name"], x.get("flavor")) for x in m.get("bases", [])],
        m.get("flavor_counts"),
        (m.get("health") or {}).get("tv_base_count")))
    return m


def down(rel, mulu, filename, side, sha):
    url = (RAW_TPL % sha) + side + "/" + rel
    st, _, b = req(BASE + "ajax.php?act=web_downfile", {
        "fileurl": url, "home": "adm", "mulu": mulu, "filename": filename,
    }, timeout=180)
    txt = b.decode("utf-8", "replace")
    print("[WRITE] %s%s -> %s %s" % (mulu, filename, st, txt[:120]))
    if '"code":200' not in txt.replace(" ", ""):
        raise RuntimeError("写入失败: " + txt[:300])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--verify-only", action="store_true")
    ap.add_argument("--rollback", action="store_true")
    a = ap.parse_args()
    login()
    if a.verify_only:
        meta()
        return 0
    side = "orig" if a.rollback else "new"
    sha = head_sha()
    print("[SHA]", sha)
    for rel, mulu, filename in FILES:
        down(rel, mulu, filename, side, sha)
        meta()   # 每写一个文件就验证接口仍可用，坏了立刻停
    print("[OK] deployed side=" + side)
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as e:
        print("[FAIL]", type(e).__name__, str(e)[:500], file=sys.stderr)
        sys.exit(1)
