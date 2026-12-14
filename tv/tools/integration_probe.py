# -*- coding: utf-8 -*-
"""TV 端编译完成后的真实后台联调抽验（只读后台，不改任何 PHP）。

覆盖：
  1 admin 登录 + 13 个模块可达性 + 出包记录 / 用户日志关键字取证
  2 secv2 真实握手 + ini + get_info（复用 secv2_probe.py）
  3 /app/api.json 的 tvAuth 三态过滤模拟（未登录 / zhangsan / lisi）
  4 V2 门禁对旧协议的拒绝行为
"""
import os, sys, json, ssl, re, http.cookiejar, urllib.request, urllib.parse, subprocess

ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(ROOT, "_analysis", "integration_probe.json")
DELIV = os.path.join(ROOT, "交付", "AVBox-CatTV对接梳理-v0.1")
PY = r"C:\Users\Administrator\.workbuddy\binaries\python\versions\3.13.12\python.exe"
HOST = "http://fixbox.tmde.top"
ADMIN = HOST + "/admin/"
USER, PWD = "xiaochongge", "131521a"

ctx = ssl._create_unverified_context()
cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj),
                                 urllib.request.HTTPSHandler(context=ctx))
op.addheaders = [("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")]


def get(url):
    try:
        with op.open(urllib.request.Request(url), timeout=25) as r:
            return r.status, r.geturl(), r.read().decode("utf-8", "replace")
    except Exception as e:
        return -1, url, "ERR %s %s" % (type(e).__name__, str(e)[:140])


def clean(s):
    s = re.sub(r"<script[\s\S]*?</script>", " ", s, flags=re.I)
    s = re.sub(r"<style[\s\S]*?</style>", " ", s, flags=re.I)
    return re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", s)).strip()


res = {"admin": {}, "handshake": {}, "api_json": {}, "gate": {}}

# ---- 1 admin ----
op.open(ADMIN + "login.php", timeout=20).read()
data = urllib.parse.urlencode({"user": USER, "pwd": PWD}).encode()
with op.open(urllib.request.Request(ADMIN + "index.php?action=login", data=data,
                                   headers={"Content-Type": "application/x-www-form-urlencoded",
                                            "Referer": ADMIN + "login.php"}), timeout=25) as r:
    home = r.read().decode("utf-8", "replace")
res["admin"]["login"] = {"status": r.status,
                         "title": (re.search(r"<title>([^<]*)</title>", home) or ["", ""])[1],
                         "cookie_set": bool(cj)}
print("[admin] login", res["admin"]["login"], flush=True)

MODS = ["?app_adm", "?app_site", "?app_apkgen", "?app_exten", "?app_level",
        "?user_adm", "?kami_adm", "?app_userlog", "?app_jkgl", "?app_dc", "?log", "?web_set"]
res["admin"]["modules"] = {}
for m in MODS:
    st, u, s = get(ADMIN + m)
    title = (re.search(r"<title>([^<]*)</title>", s) or ["", ""])[1]
    res["admin"]["modules"][m] = {"status": st, "bytes": len(s), "title": title}
    print("[admin] %-16s HTTP %d %dB %s" % (m, st, len(s), title[:34]), flush=True)

# 出包记录页 / 用户日志页的关键事实
st, u, s = get(ADMIN + "?app_apkgen")
res["admin"]["apkgen"] = {
    "status": st,
    "has_build_id": "278b7f6027a65de5c30a1a49" in s,
    "has_shards66": bool(re.search(r"\b66\b", s)),
    "has_secv2": "secv2" in s.lower(),
    "text_excerpt": clean(s)[:600],
}
st, u, s = get(ADMIN + "?app_userlog")
res["admin"]["userlog"] = {"status": st, "bytes": len(s), "text_excerpt": clean(s)[:600]}

# ---- 2 secv2 握手 ----
cmd = [PY, os.path.join(DELIV, "secv2_probe.py"),
       "--master", "72a1839cb6f0a3e1912a1b87b49686ea0ca97a1177a69ab2609842fbfb907cb1",
       "--verify", "b3b6775c4fdc9b8d1126d9f5f313d6ec480475963478bb158ce472983098e722",
       "--salt", "4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded",
       "--sig-digest", "4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded",
       "--bid", "278b7f6027a65de5c30a1a49", "--appid", "10000", "--hs-act", "s56506e",
       "--act", "ini", "--act", "get_info",
       "--out", os.path.join(DELIV, "secv2_probe_result.json")]
p = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
res["handshake"] = {"rc": p.returncode, "stdout": (p.stdout or "")[:4000],
                    "stderr": (p.stderr or "")[:1000]}
try:
    d = json.load(open(os.path.join(DELIV, "secv2_probe_result.json"), encoding="utf-8"))
    res["handshake"]["result_keys"] = list(d)
except Exception as e:
    res["handshake"]["result_err"] = str(e)
print("[handshake] rc=%d" % p.returncode, flush=True)
for l in (p.stdout or "").strip().splitlines()[:12]:
    print("  ", l[:180], flush=True)

# ---- 3 api.json + tvAuth 三态 ----
st, u, s = get(HOST + "/app/api.json")
cfg = json.loads(s)
auth = cfg.get("tvAuth", {})
locked = set(auth.get("locked", []))
allow = auth.get("allow", {})


def filtered(user):
    out = {}
    for field in ("sites", "lives"):
        keep = []
        for item in cfg.get(field, []):
            name = item.get("name", "")
            if name not in locked:
                keep.append(item.get("key", name))
                continue
            if not user:
                continue
            if user in allow.get(name, []):
                keep.append(item.get("key", name))
        out[field] = keep
    return out


res["api_json"] = {"status": st, "bytes": len(s), "top_keys": list(cfg),
                   "sites": [x.get("name") for x in cfg.get("sites", [])],
                   "lives": [x.get("name") for x in cfg.get("lives", [])],
                   "locked": sorted(locked), "allow": allow,
                   "users": list(auth.get("users", {}).keys()),
                   "filtered": {"anonymous": filtered(""),
                                "zhangsan": filtered("zhangsan"),
                                "lisi": filtered("lisi")}}
print("[api_json]", res["api_json"]["sites"], res["api_json"]["lives"], flush=True)
print("[tvAuth ]", json.dumps(res["api_json"]["filtered"], ensure_ascii=False), flush=True)

# ---- 4 V2 门禁 ----
for u2 in ["/api.php?act=test", "/api.php?v=1", "/api.php?v=2"]:
    st, u3, s = get(HOST + u2)
    res["gate"][u2] = {"status": st, "body": s[:200]}
    print("[gate] %-22s %s %s" % (u2, st, s[:100]), flush=True)

os.makedirs(os.path.dirname(OUT), exist_ok=True)
json.dump(res, open(OUT, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
print("[OUT]", OUT, flush=True)
