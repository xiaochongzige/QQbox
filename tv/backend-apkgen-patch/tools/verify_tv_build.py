# -*- coding: utf-8 -*-
"""端到端验证后台「TV版」生成：build(flavor=tv) -> records -> download 头部。"""
import http.cookiejar, urllib.request, urllib.parse, json, sys, time

BASE = "http://fixbox.tmde.top/admin/"
USER, PWD = "xiaochongge", "131521a"
APPKEY = "iiS2JrzJzNJ5jw6JhtKbcBdbwYNjzM72"

cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))
op.open(urllib.request.Request(BASE + "index.php?action=login",
        data=urllib.parse.urlencode({"user": USER, "pwd": PWD}).encode()), timeout=40)


def post(act, data, timeout=600):
    r = urllib.request.Request(BASE + "ajax.php?act=app_apkgen_" + act,
            data=urllib.parse.urlencode(data).encode(), headers={"User-Agent": "Mozilla/5.0"})
    try:
        with op.open(r, timeout=timeout) as f:
            return f.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        print("[HTTPERR] %.1fs code=%s headers=%s body=%s" % (
            time.time() - t0, e.code, dict(e.headers), e.read()[:600].decode("utf-8", "replace")))
        raise


t0 = time.time()
txt = post("build", {
    "endpoint": "http://fixbox.tmde.top",
    "appid": "10000", "appkey": APPKEY, "app_name": "avbox",
    "flavor": "tv", "base_path": "", "base_abs": "",
})
print("[BUILD] %.1fs %s" % (time.time() - t0, txt[:900]))
d = json.loads(txt)
if d.get("code") != 200:
    print("[FAIL] build 失败")
    sys.exit(1)
r = d["msg"]
print("[RESULT] id=%s base=%s size=%s shards=%s carriers=%s dex_patched=%s pt_hits=%s v2_verified=%s" % (
    r.get("id"), r.get("base_name"), r.get("out_size"), r.get("shards"),
    r.get("carriers"), r.get("dex_patched"), r.get("pt_hits"), r.get("v2_verified")))
rec = json.loads(post("records", {}))
for x in rec["msg"]["records"][:3]:
    print("[REC]", x.get("id"), x.get("flavor"), x.get("base_name"), x.get("status"), x.get("out_size"))
with op.open(urllib.request.Request(BASE + "ajax.php?act=app_apkgen_download&id=" + str(r["id"])),
            timeout=120) as f:
    print("[DL]", f.status, f.headers.get("Content-Type"), f.headers.get("Content-Disposition"),
          f.headers.get("Content-Length"))
