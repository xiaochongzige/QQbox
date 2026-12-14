# -*- coding: utf-8 -*-
"""站点后台登录探测：拿到 ADMIN_COOKIE 后读 app_apkgen_meta。"""
import http.cookiejar, urllib.request, urllib.parse, json, sys

BASE = "http://fixbox.tmde.top/admin/"
USER, PWD = "xiaochongge", "131521a"
cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))


def req(url, data=None, headers=None):
    body = urllib.parse.urlencode(data).encode() if data is not None else None
    r = urllib.request.Request(url, data=body, headers=headers or {"User-Agent": "Mozilla/5.0"})
    with op.open(r, timeout=60) as f:
        return f.status, f.geturl(), f.read()


st, url, b = req(BASE + "index.php?action=login", {"user": USER, "pwd": PWD})
print("[LOGIN]", st, url, "cookie=", [(c.name, c.value[:16]) for c in cj])
if "login.php?err=2" in url:
    print("[FAIL] 密码不对")
    sys.exit(1)
st, url, b = req(BASE + "ajax.php?act=app_apkgen_meta")
print("[META]", st, url, len(b))
try:
    d = json.loads(b.decode("utf-8", "replace"))
    print("code", d.get("code"))
    m = d.get("msg") or {}
    print("endpoint", m.get("endpoint"))
    print("apps", m.get("apps"))
    print("bases", [(x["name"], x["size"]) for x in m.get("bases", [])])
    print("health", m.get("health"))
except Exception as e:
    print("[RAW]", b[:600].decode("utf-8", "replace"), e)
