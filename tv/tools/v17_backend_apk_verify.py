# -*- coding: utf-8 -*-
"""下载后台新生成的 TV 端 APK（指定记录 id），安装到真机并复验首帧闪屏修复。"""
import hashlib
import http.cookiejar
import json
import os
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request

ADB = r"C:\Users\Administrator\.workbuddy\binaries\android-sdk\platform-tools\adb.exe"
W = r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02"
D = os.path.join(W, "交付", "AVBox-CatTV对接梳理-v0.1")
EVI = os.path.join(D, "evidence")
BASE = "http://fixbox.tmde.top/admin/"
REC = sys.argv[1] if len(sys.argv) > 1 else "7"
OUT = os.path.join(W, "_analysis", "CatTV_TV_avbox_%s.apk" % REC)
PKG = "com.cattv.tv"
NAMES = ["个人中心", "订阅管理", "播放设置", "个性设置", "关于软件"]

cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))
op.open(urllib.request.Request(BASE + "index.php?action=login",
        data=urllib.parse.urlencode({"user": "xiaochongge", "pwd": "131521a"}).encode()), timeout=40)

with op.open(urllib.request.Request(BASE + "ajax.php?act=app_apkgen_download&id=" + REC), timeout=300) as f:
    data = f.read()
    disp = f.headers.get("Content-Disposition", "")
open(OUT, "wb").write(data)
res = {"record_id": int(REC), "download": disp, "size": len(data),
       "md5": hashlib.md5(data).hexdigest(), "sha256": hashlib.sha256(data).hexdigest()}


def sh(args, timeout=300):
    return subprocess.run([ADB] + args, capture_output=True, text=True,
                          encoding="utf-8", errors="replace", timeout=timeout).stdout


def ui(tag):
    sh(["shell", "uiautomator", "dump", "/sdcard/bk.xml"])
    sh(["pull", "/sdcard/bk.xml", os.path.join(W, "_analysis", tag + ".xml")])
    p = os.path.join(W, "_analysis", tag + ".xml")
    return open(p, encoding="utf-8", errors="replace").read() if os.path.isfile(p) else ""


r = subprocess.run([ADB, "install", "-r", OUT], capture_output=True, text=True,
                   encoding="utf-8", errors="replace", timeout=600)
res["install"] = (r.stdout + r.stderr).strip().splitlines()[-2:]

sh(["logcat", "-c"])
sh(["shell", "am", "force-stop", PKG])
time.sleep(1)
sh(["shell", "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1"])
time.sleep(7)
sh(["shell", "input", "tap", "1386", "65"])
time.sleep(0.4)
sh(["shell", "input", "keyevent", "66"])
time.sleep(3)

s = ui("v17_backend_setting")
tv = [t for t in re.findall(r'text="([^"]*)"', s) if t]
res["structure"] = {"names": [n for n in NAMES if any(n in t for t in tv)],
                    "edittext_count": s.count('class="android.widget.EditText"'),
                    "url_leak": [t for t in tv if "demo.json" in t or "http" in t]}
lg = sh(["logcat", "-d", "-v", "time", "-s", "SecV2:I", "ActivityManager:I"], 120)
p = re.compile(r"(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}).*"
               r"(Displayed com\.cattv\.tv.*SettingActivity.*|SettingSections: .*)")
rows = [(m.group(1), m.group(2).strip()) for m in (p.search(l) for l in lg.splitlines()) if m]


def ts(t):
    h, m, rest = t.split()[-1].split(":")
    sec, ms = rest.split(".")
    return (int(h) * 3600 + int(m) * 60 + int(sec)) * 1000 + int(ms)


def pick(needle):
    return next((ts(t) for t, e in rows if needle in e), None)


det, dis, reb, rev = (pick("setting panel detected"), pick("Displayed com.cattv.tv"),
                      pick("rebuilt 5 sections"), pick("panel revealed"))
res["timing_ms"] = {"detected": det, "displayed": dis, "rebuilt": reb, "revealed": rev,
                    "detected_to_rebuilt": (reb - det) if (reb and det) else None,
                    "displayed_minus_rebuilt": (dis - reb) if (reb and dis) else None,
                    "hidden_before_display": bool(det and dis and det <= dis)}
res["pass"] = bool(res["timing_ms"]["hidden_before_display"]
                   and res["timing_ms"]["detected_to_rebuilt"] is not None
                   and res["timing_ms"]["detected_to_rebuilt"] < 150
                   and not res["structure"]["url_leak"]
                   and res["structure"]["edittext_count"] == 0
                   and len(res["structure"]["names"]) == 5)
res["timeline"] = [{"t": t, "e": e} for t, e in rows
                   if any(k in e for k in ["Displayed", "setting panel", "panel revealed", "rebuilt 5", "aligned"])]
res["fatal"] = [l for l in lg.splitlines() if "FATAL" in l or "WindowLeaked" in l][-5:]

os.makedirs(EVI, exist_ok=True)
p = os.path.join(EVI, "后台生成TV端APK-首帧抽验.json")
json.dump(res, open(p, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
print("download", res["download"], "size", res["size"], "md5", res["md5"], "sha256", res["sha256"])
print("install", res["install"])
print("structure", res["structure"])
print("timing_ms", res["timing_ms"], "pass", res["pass"])
for x in res["timeline"]:
    print(" ", x["t"], x["e"][:120])
print("fatal", res["fatal"])
print("saved", p)
