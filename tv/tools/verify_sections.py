# -*- coding: utf-8 -*-
"""真机验证设置界面改版：自动处理权限弹窗 → 进设置 → 抓 UI/截图/日志。"""
import subprocess, time, re, os, sys

ADB = r"C:/Users/Administrator/.workbuddy/binaries/android-sdk/platform-tools/adb.exe"
APK = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk"
OUT = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/_analysis"


def sh(args):
    p = subprocess.run([ADB] + args, capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    return (p.stdout or "").strip()


def ui(tag):
    remote = "/sdcard/" + tag + ".xml"
    local = os.path.join(OUT, tag + ".xml")
    sh(["shell", "uiautomator", "dump", remote])
    sh(["pull", remote, local])
    if os.path.isfile(local):
        return open(local, encoding="utf-8", errors="replace").read()
    return ""


def texts(s):
    return re.findall(r'text="([^"]+)"', s)


def main():
    do_install = "--no-install" not in sys.argv
    if do_install:
        sh(["uninstall", "com.cattv.tv"])
        print("install:", sh(["install", "-r", APK]).replace("\n", " "))
        sh(["logcat", "-c"])
        sh(["shell", "monkey", "-p", "com.cattv.tv",
            "-c", "android.intent.category.LAUNCHER", "1"])
        time.sleep(12)
    for k in range(5):
        t = texts(ui("sec_step%d" % k))
        print("step", k, t[:10])
        if any("允许" in x for x in t) and any("拒绝" in x for x in t):
            sh(["shell", "input", "tap", "1350", "605"])
            time.sleep(3)
            continue
        if any("同 意" in x or "同意" in x for x in t):
            sh(["shell", "input", "tap", "960", "837"])
            time.sleep(5)
            continue
        break
    sh(["shell", "input", "tap", "1386", "65"])
    time.sleep(2)
    sh(["shell", "input", "keyevent", "66"])
    time.sleep(6)
    s = ui("sec_final")
    print("FINAL texts:", texts(s)[:80])
    png = os.path.join(OUT, "tv_sections_final.png")
    with open(png, "wb") as f:
        p = subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True)
        f.write(p.stdout)
    print("png bytes", os.path.getsize(png))
    log = os.path.join(OUT, "logcat_sections_final.txt")
    with open(log, "w", encoding="utf-8", errors="replace") as f:
        f.write(sh(["logcat", "-d", "-t", "5000"]))
    lines = open(log, encoding="utf-8", errors="replace").read().splitlines()
    hits = [l for l in lines if "SettingSections" in l or "FATAL EXCEPTION" in l
            or "SecBootstrap: ready" in l or "BackendIni" in l]
    print("--- key logs ---")
    for l in hits[-30:]:
        print(l[:260])


if __name__ == "__main__":
    main()
