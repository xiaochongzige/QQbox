# -*- coding: utf-8 -*-
"""验证后台异步出包：build_async -> build_status 轮询 -> records/download。"""
import http.cookiejar, urllib.request, urllib.parse, json, time, sys

BASE = "http://fixbox.tmde.top/admin/"
USER, PWD = "xiaochongge", "131521a"
APPKEY = "iiS2JrzJzNJ5jw6JhtKbcBdbwYNjzM72"
FLAVOR = sys.argv[1] if len(sys.argv) > 1 else "tv"
BASE_PATH = sys.argv[2] if len(sys.argv) > 2 else ""

cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))
op.open(urllib.request.Request(BASE + "index.php?action=login",
        data=urllib.parse.urlencode({"user": USER, "pwd": PWD}).encode()), timeout=40)


def call(act, data=None, timeout=120):
    if data is None:
        r = urllib.request.Request(BASE + "ajax.php?act=app_apkgen_" + act)
    else:
        r = urllib.request.Request(BASE + "ajax.php?act=app_apkgen_" + act,
                data=urllib.parse.urlencode(data).encode())
    with op.open(r, timeout=timeout) as f:
        return json.loads(f.read().decode("utf-8", "replace"))


t0 = time.time()
d = call("async", {
    "endpoint": "http://fixbox.tmde.top", "appid": "10000", "appkey": APPKEY,
    "app_name": "avbox", "flavor": FLAVOR, "base_path": BASE_PATH, "base_abs": "",
})
print("[SUBMIT] %.1fs %s" % (time.time() - t0, json.dumps(d, ensure_ascii=False)[:400]))
if d.get("code") != 200:
    sys.exit(1)
job = d["msg"]["job"]
for i in range(160):
    time.sleep(3)
    s = call("status&job=" + job)
    m = s.get("msg", {})
    state = m.get("state")
    if i % 5 == 0 or state != "running":
        print("[POLL] %3.0fs state=%s %s" % (time.time() - t0, state,
              json.dumps(m, ensure_ascii=False)[:300] if state != "running" else ""))
    if state != "running":
        break
if state == "ok":
    r = m["result"]
    print("[RESULT] id=%s size=%s sha256=%s shards=%s carriers=%s dex=%s pt=%s v2=%s" % (
        r.get("id"), r.get("size"), r.get("sha256"), r.get("shards"), r.get("carriers"),
        r.get("dex_patched"), r.get("pt_hits"), r.get("v2_verified")))
    rec = call("records")
    print("[REC]", [(x.get("id"), x.get("flavor"), x.get("status"), x.get("out_size"))
                    for x in rec["msg"]["records"][:4]])
    with op.open(urllib.request.Request(BASE + "ajax.php?act=app_apkgen_download&id=" + str(r["id"])),
                timeout=120) as f:
        print("[DL]", f.status, f.headers.get("Content-Disposition"), f.headers.get("Content-Length"))
    sys.exit(0)
print("[FAIL]", json.dumps(m, ensure_ascii=False)[:900])
sys.exit(1)
