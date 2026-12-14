# -*- coding: utf-8 -*-
"""Read-only probe of the running eruyi admin panel.
Logs in, fetches key modules, extracts structured evidence. Never POSTs a mutation.
"""
import urllib.request, urllib.parse, ssl, re, json, http.cookiejar, os

HOST = "http://fixbox.tmde.top"
ADMIN = HOST + "/admin/"
USER, PWD = "xiaochongge", "131521a"
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "_analysis", "admin_probe.json")

ctx = ssl._create_unverified_context()
cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj), urllib.request.HTTPSHandler(context=ctx))
op.addheaders = [("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")]

def get(url):
    try:
        with op.open(urllib.request.Request(url), timeout=25) as r:
            return r.status, r.geturl(), r.read().decode("utf-8", "replace")
    except Exception as e:
        return -1, url, "ERR %s %s" % (type(e).__name__, str(e)[:120])

def clean(s):
    s = re.sub(r"<script[\s\S]*?</script>", " ", s, flags=re.I)
    s = re.sub(r"<style[\s\S]*?</style>", " ", s, flags=re.I)
    s = re.sub(r"<[^>]+>", " ", s)
    return re.sub(r"\s+", " ", s).strip()

res = {"login": {}, "pages": {}, "endpoints": {}}
_, u, s = get(ADMIN + "login.php")
data = urllib.parse.urlencode({"user": USER, "pwd": PWD}).encode()
try:
    with op.open(urllib.request.Request(ADMIN + "index.php?action=login", data=data,
                                       headers={"Content-Type": "application/x-www-form-urlencoded",
                                                "Referer": ADMIN + "login.php"}), timeout=25) as r:
        body = r.read().decode("utf-8", "replace")
        res["login"] = {"status": r.status, "url": r.geturl(),
                        "title": (re.search(r"<title>([^<]*)</title>", body) or ["", ""])[1],
                        "cookie": [(c.name, c.value) for c in cj]}
except Exception as e:
    res["login"] = {"error": str(e)}

PAGES = ["", "?app_adm", "?app_site", "?app_apkgen", "?app_exten", "?app_level",
         "?user_adm", "?kami_adm", "?app_userlog", "?app_jkgl", "?app_dc", "?log", "?web_set"]
for p in PAGES:
    key = p or "?index"
    st, u2, s = get(ADMIN + ("" if not p else p.lstrip("?") if False else p))
    text = clean(s)
    res["pages"][key] = {
        "status": st, "url": u2, "bytes": len(s),
        "title": (re.search(r"<title>([^<]*)</title>", s) or ["", ""])[1],
        "forms": re.findall(r"<form[^>]*>", s, re.I)[:6],
        "text": text[:1400],
        "has_apkgen": "apkgen" in s.lower(),
        "has_build_id": bool(re.search(r"278b7f6027a65de5c30a1a49|[0-9a-f]{24}", s)),
        "has_api_json": "api.json" in s.lower(),
    }
    print("[PAGE] %-18s HTTP %s %6dB  %s" % (key, st, len(s), res["pages"][key]["title"][:40]), flush=True)

# Static / API endpoints read-only
EPS = ["/app/api.json", "/api.php?act=test", "/api.php", "/app/demo_public_vod.json"]
for e in EPS:
    st, u2, s = get(HOST + e)
    res["endpoints"][e] = {"status": st, "bytes": len(s), "head": s[:220]}
    print("[EP] %-32s HTTP %s %dB %s" % (e, st, len(s), s[:60].replace("\n", " ")), flush=True)

os.makedirs(os.path.dirname(OUT), exist_ok=True)
json.dump(res, open(OUT, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
print("[OUT]", OUT, flush=True)
