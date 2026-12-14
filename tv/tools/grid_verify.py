# -*- coding: utf-8 -*-
"""真机抽验：参考图卡片网格布局 + 去「后台下发」 + 五板块名称/功能不变。"""
import subprocess, time, re, os, sys, json

ADB = r"C:/Users/Administrator/.workbuddy/binaries/android-sdk/platform-tools/adb.exe"
APK = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk"
OUT = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/_analysis"
EV = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/evidence"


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


def nodes(s):
    return [dict(re.findall(r'(\w[\w-]*)="([^"]*)"', m))
            for m in re.findall(r'<node ([^>]*)/>', s)]


def texts(s):
    return re.findall(r'text="([^"]+)"', s)


def main():
    if "--no-install" not in sys.argv:
        sh(["uninstall", "com.cattv.tv"])
        print("install:", sh(["install", "-r", APK]).replace("\n", " "))
        sh(["logcat", "-c"])
        sh(["shell", "monkey", "-p", "com.cattv.tv",
            "-c", "android.intent.category.LAUNCHER", "1"])
        time.sleep(12)
    for k in range(5):
        t = texts(ui("grid_step%d" % k))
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
    time.sleep(3)
    probe = texts(ui("grid_enter"))
    print("enter probe:", probe[:12])
    # 只有 tap 仅聚焦而未进设置页时才补回车；多余的 ENTER 会把设置页退回首页
    if not any("个人中心" in x for x in probe):
        sh(["shell", "input", "keyevent", "66"])
        time.sleep(5)
    else:
        time.sleep(3)

    s = ui("grid_final")
    ns = nodes(s)
    ts = [n.get("text", "") for n in ns if n.get("text")]
    print("TEXTS:", ts[:90])
    print("EDITTEXT:", [n.get("bounds") for n in ns if n.get("class", "").endswith("EditText")])
    want = ["个人中心", "订阅管理", "播放设置", "个性设置", "关于软件"]
    joined = " ".join(ts)
    print("SECTIONS:", {w: any(w in x for x in ts) for w in want})
    print("MEMBER_ROWS:", {w: any(w == x for x in ts)
                           for w in ["登录", "注册", "我的会员", "退出登录"]})
    print("BACKEND_SUFFIX_PRESENT:", "后台下发" in joined)
    print("SUB_ROWS:", [x for x in ts if x in ("点播", "直播", "壁纸")])
    print("TITLE_BOUNDS:")
    for n in ns:
        t = n.get("text", "")
        if any(w in t for w in want):
            print("  ", t, n.get("bounds"), n.get("class", "").split(".")[-1])

    png = os.path.join(EV, "tv_grid_01_setting.png")
    p = subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True)
    open(png, "wb").write(p.stdout)
    print("png", os.path.getsize(png))

    log = sh(["logcat", "-d", "-t", "6000"])
    open(os.path.join(EV, "logcat_grid_final.txt"), "w",
         encoding="utf-8", errors="replace").write(log)
    hits = [l for l in log.splitlines()
            if "SettingSections" in l or "FATAL EXCEPTION" in l or "BackendIni" in l]
    print("--- key logs ---")
    for l in hits[-30:]:
        print(l[:260])

    res = {
        "layout": "card-grid (left 36% + right 2x2)",
        "sections": {w: any(w in x for x in ts) for w in want},
        "member_rows": {w: any(w == x for x in ts)
                        for w in ["登录", "注册", "我的会员", "退出登录"]},
        "backend_suffix_removed": "后台下发" not in joined,
        "sub_rows": [x for x in ts if x in ("点播", "直播", "壁纸")],
        "edittext_count": sum(1 for n in ns if n.get("class", "").endswith("EditText")),
        "texts": ts,
        "key_logs": hits[-30:],
    }
    open(os.path.join(EV, "设置界面卡片网格-真机抽验.json"), "w",
         encoding="utf-8").write(json.dumps(res, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
