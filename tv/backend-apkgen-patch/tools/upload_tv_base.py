# -*- coding: utf-8 -*-
"""把 TV 端母版 APK 上传到后台 apkgen 的 data/base/（flavor=tv）。"""
import http.cookiejar, urllib.request, urllib.parse, json, os, sys

BASE = "http://fixbox.tmde.top/admin/"
APK = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk"
NAME = "secv2_master_cattv_tv.apk"
USER, PWD = "xiaochongge", "131521a"

cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))
op.open(urllib.request.Request(BASE + "index.php?action=login",
        data=urllib.parse.urlencode({"user": USER, "pwd": PWD}).encode()), timeout=40)
print("[LOGIN] ok")

data = open(APK, "rb").read()
print("[APK] %d bytes, name=%s" % (len(data), NAME))
boundary = "----qqboxTvBaseBoundary"
parts = []
for k, v in (("flavor", "tv"),):
    parts.append(("--%s\r\nContent-Disposition: form-data; name=\"%s\"\r\n\r\n%s\r\n" % (boundary, k, v)).encode())
parts.append(("--%s\r\nContent-Disposition: form-data; name=\"base_apk_file\"; filename=\"%s\"\r\nContent-Type: application/vnd.android.package-archive\r\n\r\n" % (boundary, NAME)).encode())
parts.append(data)
parts.append(("\r\n--%s--\r\n" % boundary).encode())
body = b"".join(parts)
r = urllib.request.Request(BASE + "ajax.php?act=app_apkgen_upload", data=body,
        headers={"Content-Type": "multipart/form-data; boundary=" + boundary,
                 "User-Agent": "Mozilla/5.0"})
with op.open(r, timeout=600) as f:
    txt = f.read().decode("utf-8", "replace")
print("[UPLOAD]", txt[:400])
d = json.loads(txt)
if d.get("code") != 200:
    sys.exit(1)
with op.open(urllib.request.Request(BASE + "ajax.php?act=app_apkgen_meta"), timeout=60) as f:
    m = json.loads(f.read().decode("utf-8", "replace"))["msg"]
print("[META]", [(x["name"], x["size"], x.get("flavor")) for x in m["bases"]],
      "counts", m.get("flavor_counts"))
