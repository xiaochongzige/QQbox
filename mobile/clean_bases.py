# -*- coding: utf-8 -*-
"""后台 apkgen 母版清理：保留最新版，删除其余。供 release_mobile.py 调用，也可单独运行。

  python mobile/clean_bases.py --keep secv2_master_avbox_livefix1.apk
  python mobile/clean_bases.py --delete 旧母版.apk 旧母版2.apk

后台请求强制直连（本机 HTTP_PROXY 对 fixbox.tmde.top DNS 解析失败会返回 502）。
"""
import argparse
import http.cookiejar
import json
import os
import urllib.parse
import urllib.request

DEFAULT_TV_MASTER = "9f89af27c326_secv2_master_cattv_tv.apk"


def admin_opener(admin_url, user, pwd):
    cj = http.cookiejar.CookieJar()
    op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj), urllib.request.ProxyHandler({}))
    op.open(urllib.request.Request(
        admin_url + "index.php?action=login",
        data=urllib.parse.urlencode({"user": user, "pwd": pwd}).encode(),
        headers={"User-Agent": "Mozilla/5.0"}), timeout=60)
    print("[LOGIN] ok")
    return op


def call(op, admin_url, act, data=None, timeout=90):
    url = admin_url + "ajax.php?act=app_apkgen_" + act
    req = urllib.request.Request(url) if data is None else urllib.request.Request(
        url, data=urllib.parse.urlencode(data).encode())
    with op.open(req, timeout=timeout) as f:
        return json.loads(f.read().decode("utf-8", "replace"))


def main():
    ap = argparse.ArgumentParser(description="清理后台老旧 apkgen 母版")
    ap.add_argument("--keep", action="append", default=[],
                    help="要保留的母版名（可多次；默认额外保留 TV 母版）")
    ap.add_argument("--delete", nargs="*", help="显式指定要删除的母版名；不给则删除 keep 之外的全部")
    ap.add_argument("--keep-tv", default=os.environ.get("QQBOX_TV_MASTER", DEFAULT_TV_MASTER))
    ap.add_argument("--admin-url", default=os.environ.get("QQBOX_ADMIN_URL", "http://fixbox.tmde.top/admin/"))
    ap.add_argument("--user", default=os.environ.get("QQBOX_ADMIN_USER", "xiaochongge"))
    ap.add_argument("--pwd", default=os.environ.get("QQBOX_ADMIN_PWD", "131521a"))
    a = ap.parse_args()

    op = admin_opener(a.admin_url, a.user, a.pwd)
    before = call(op, a.admin_url, "meta")["msg"]["bases"]
    print("[BEFORE] %d 份:" % len(before))
    for b in before:
        print("   %-52s %11dB %s" % (b["name"], b["size"], b.get("flavor")))

    keep = set(a.keep) | {a.keep_tv}
    missing = [k for k in keep if not any(b["name"] == k for b in before)]
    if missing:
        raise SystemExit("保留母版不存在，终止以免误删: %s" % missing)

    targets = a.delete if a.delete is not None else [b["name"] for b in before if b["name"] not in keep]
    targets = [t for t in targets if t not in keep]
    print("[DELETE] %d 份: %s" % (len(targets), targets))
    for n in targets:
        r = call(op, a.admin_url, "basedel", {"name": n, "keep[]": sorted(keep)})
        print("   %s -> %s %s" % (n, r.get("code"), r.get("msg")))

    after = call(op, a.admin_url, "meta")["msg"]
    print("[AFTER] %d 份:" % len(after["bases"]))
    for b in after["bases"]:
        print("   %-52s %11dB %s" % (b["name"], b["size"], b.get("flavor")))
    print("[COUNTS]", after.get("flavor_counts"))
    print("[VERIFY] 保留最新版:", all(any(x["name"] == k for x in after["bases"]) for k in keep))


if __name__ == "__main__":
    main()
