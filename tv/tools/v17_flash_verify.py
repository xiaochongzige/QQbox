# -*- coding: utf-8 -*-
"""v1.7 首帧闪屏修复验证：时序 + 界面结构 + 播放设置窗口 + 录屏帧判据。

用法：
  python v17_flash_verify.py            # 安装 APK 后冷启动验证
  python v17_flash_verify.py --no-install
输出：交付/AVBox-CatTV对接梳理-v0.1/evidence/设置页首帧闪屏修复-真机抽验.json
"""
import json
import os
import re
import subprocess
import sys
import time

ADB = r"C:\Users\Administrator\.workbuddy\binaries\android-sdk\platform-tools\adb.exe"
W = r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02"
D = os.path.join(W, "交付", "AVBox-CatTV对接梳理-v0.1")
OUT = os.path.join(W, "_analysis")
EVI = os.path.join(D, "evidence")
APK = os.path.join(D, "CatTV-TV-ARM32-v84-secv2.apk")
PKG = "com.cattv.tv"
NAMES = ["个人中心", "订阅管理", "播放设置", "个性设置", "关于软件"]


def sh(args, timeout=240):
    return subprocess.run([ADB] + args, capture_output=True, text=True,
                          encoding="utf-8", errors="replace", timeout=timeout).stdout


def ui(tag):
    sh(["shell", "uiautomator", "dump", "/sdcard/v17.xml"])
    sh(["pull", "/sdcard/v17.xml", os.path.join(OUT, tag + ".xml")])
    p = os.path.join(OUT, tag + ".xml")
    return open(p, encoding="utf-8", errors="replace").read() if os.path.isfile(p) else ""


def texts(s):
    return [t for t in re.findall(r'text="([^"]*)"', s) if t]


def logcat():
    # 只取 SecV2 与 ActivityManager，避免业务网络异常栈把时序行挤掉
    return sh(["logcat", "-d", "-v", "time", "-s", "SecV2:I", "ActivityManager:I"], timeout=120)


def ts(t):
    clock = t.split()[-1]          # -v time 输出 "12-14 17:14:27.052"
    h, m, rest = clock.split(":")
    sec, ms = rest.split(".")
    return (int(h) * 3600 + int(m) * 60 + int(sec)) * 1000 + int(ms)


def timeline(lg):
    p = re.compile(r"(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}).*"
                   r"(Displayed com\.cattv\.tv.*|SettingSections: .*|START u0 .*SettingActivity.*)")
    return [(m.group(1), m.group(2).strip()) for m in
            (p.search(l) for l in lg.splitlines()) if m]


def pick(rows, needle):
    return next((ts(t) for t, e in rows if needle in e), None)


res = {"version": "v1.7", "apk_md5": None, "install": None}

# 1 安装
if "--no-install" not in sys.argv:
    r = subprocess.run([ADB, "install", "-r", APK], capture_output=True, text=True,
                       encoding="utf-8", errors="replace", timeout=600)
    res["install"] = (r.stdout + r.stderr).strip().splitlines()[-2:]
p = subprocess.run(["md5sum", APK], capture_output=True, text=True, shell=True)
res["apk_md5"] = sh(["shell", "md5sum", "/data/app/%s-" % PKG]).strip() or None
try:
    import hashlib
    res["apk_md5"] = hashlib.md5(open(APK, "rb").read()).hexdigest()
except Exception:
    pass

# 2 冷启动，等主页数据加载完再进设置
sh(["logcat", "-c"])
sh(["shell", "am", "force-stop", PKG])
time.sleep(1)
sh(["shell", "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1"])
time.sleep(7)
# TV 端右上角设置图标；tap 落焦点 + OK 键触发
sh(["shell", "input", "tap", "1386", "65"])
time.sleep(0.4)
sh(["shell", "input", "keyevent", "66"])
time.sleep(3)

s = ui("v17_setting")
tv = texts(s)
res["structure"] = {
    "names": [n for n in NAMES if any(n in t for t in tv)],
    "edittext_count": s.count('class="android.widget.EditText"'),
    "url_leak": [t for t in tv if "demo.json" in t or "http" in t],
    "texts": tv[:40],
}
lg = logcat()
rows = timeline(lg)
res["timeline"] = [{"t": t, "e": e} for t, e in rows[-26:]]

det = pick(rows, "setting panel detected")
dis = pick(rows, "Displayed com.cattv.tv/com.fongmi.android.tv.ui.activity.SettingActivity")
reb = pick(rows, "rebuilt 5 sections")
rev = pick(rows, "panel revealed")
res["timing_ms"] = {
    "detected": det, "displayed": dis, "rebuilt": reb, "revealed": rev,
    "detected_to_rebuilt": (reb - det) if (reb is not None and det is not None) else None,
    "displayed_minus_rebuilt": (dis - reb) if (reb is not None and dis is not None) else None,
    "hidden_before_display": (det is not None and dis is not None and det <= dis),
    "rebuilt_before_display": (reb is not None and dis is not None and reb <= dis),
}
res["pass_first_frame"] = bool(
    res["timing_ms"]["hidden_before_display"]
    and res["timing_ms"]["detected_to_rebuilt"] is not None
    and res["timing_ms"]["detected_to_rebuilt"] < 150
    and not res["structure"]["url_leak"]
    and res["structure"]["edittext_count"] == 0
    and len(res["structure"]["names"]) == 5)

# 3 播放设置窗口：点卡 + OK，检查宿主页注入时序
sh(["logcat", "-c"])
# 从当前 uiautomator 找「播放设置」整卡 TextView 的中心
card = None
for n in re.findall(r"<node [^>]*/>", s):
    if 'text="播放设置"' in n:
        m = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if m:
            b = [int(x) for x in m.groups()]
            card = [(b[0] + b[2]) // 2, (b[1] + b[3]) // 2]
if card:
    sh(["shell", "input", "tap", str(card[0]), str(card[1])])
    time.sleep(0.4)
    sh(["shell", "input", "keyevent", "66"])
    time.sleep(3)
    ps = ui("v17_player")
    pt = texts(ps)
    lg2 = logcat()
    rows2 = timeline(lg2)
    pd = pick(rows2, "window opened, section=播放设置")
    pr = pick(rows2, "player host revealed")
    res["player_host"] = {
        "card_tap": card,
        "revealed_ms_after_open": (pr - pd) if (pr is not None and pd is not None) else None,
        "native_rows_visible": [t for t in pt if t in ("播放引擎", "解码设置", "缩放比例", "长按倍速")],
        "injected": [t for t in pt if t in ("弹幕设置", "聚合搜索")],
        "resumed_player_activity": "SettingPlayerActivity" in sh(
            ["shell", "dumpsys", "activity", "activities"]),
        "log": [e for t, e in rows2 if "player host" in e or "host rows" in e or "window opened" in e][-6:],
    }
    sh(["shell", "input", "keyevent", "4"])
    time.sleep(1)

res["fatal"] = [l for l in (lg + lg2).splitlines() if "FATAL" in l or "WindowLeaked" in l][-5:]
os.makedirs(EVI, exist_ok=True)
p = os.path.join(EVI, "设置页首帧闪屏修复-真机抽验.json")
json.dump(res, open(p, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
print("install", res["install"])
print("apk_md5", res["apk_md5"])
print("names", res["structure"]["names"], "edittext", res["structure"]["edittext_count"],
      "url_leak", res["structure"]["url_leak"])
print("timing_ms", res["timing_ms"])
print("pass_first_frame", res["pass_first_frame"])
print("player_host", res.get("player_host"))
print("fatal", res["fatal"])
print("saved", p)
