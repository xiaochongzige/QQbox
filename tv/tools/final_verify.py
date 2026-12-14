# -*- coding: utf-8 -*-
"""设置界面改版 · 最终真机抽验。

顺序：重装最新 APK → 处理权限/须知 → 进入设置页 → 五板块与去输入框抽验
      → 关于软件/个性设置滚动抽验 → 个人中心注册/登录链路 → 导出证据。
"""
import subprocess, time, re, os, json, sys

ADB = r"C:/Users/Administrator/.workbuddy/binaries/android-sdk/platform-tools/adb.exe"
APK = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk"
OUT = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/_analysis"
EVD = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/evidence"
PKG = "com.cattv.tv"
RESULT = {}

USER = "tvsec2026"
PWD = "tvsec2026"


def sh(args):
    p = subprocess.run([ADB] + args, capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    return (p.stdout or "").strip()


def ui(tag, folder=OUT):
    remote = "/sdcard/fv_" + tag + ".xml"
    local = os.path.join(folder, "fv_" + tag + ".xml")
    sh(["shell", "uiautomator", "dump", remote])
    sh(["pull", remote, local])
    return open(local, encoding="utf-8", errors="replace").read() if os.path.isfile(local) else ""


def nodes(s):
    out = []
    for m in re.finditer(r"<node[^>]*>", s):
        t = m.group(0)
        x = re.search(r'text="([^"]*)"', t)
        b = re.search(r'bounds="([^"]+)"', t)
        c = re.search(r'class="([^"]+)"', t)
        if x and x.group(1).strip() and b:
            g = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b.group(1))
            if g:
                out.append((x.group(1).strip(),
                            tuple(int(z) for z in g.groups()),
                            c.group(1) if c else ""))
    return out


def texts(s):
    return [t for t, _, _ in nodes(s)]


def tap_text(s, needle, offset=0.25):
    for t, (x0, y0, x1, y1), cls in nodes(s):
        if needle in t:
            px = int(x0 + (x1 - x0) * offset)
            py = (y0 + y1) // 2
            sh(["shell", "input", "tap", str(px), str(py)])
            time.sleep(0.7)
            # TV 遥控器语义：tap 只聚焦，必须回车才触发点击
            sh(["shell", "input", "keyevent", "66"])
            time.sleep(1.3)
            return True, (px, py)
    return False, None


def shot(tag, folder=EVD):
    p = os.path.join(folder, "tv_sections_" + tag + ".png")
    with open(p, "wb") as f:
        f.write(subprocess.run([ADB, "exec-out", "screencap", "-p"],
                               capture_output=True).stdout)
    return os.path.getsize(p)


def swipe_down(times=5):
    seen = []
    for i in range(times):
        sh(["shell", "input", "swipe", "960", "900", "960", "200", "450"])
        time.sleep(0.6)
        seen.append(texts(ui("scroll%d" % i)))
    return seen


def swipe_up(times=8):
    for i in range(times):
        sh(["shell", "input", "swipe", "960", "200", "960", "900", "350"])
        time.sleep(0.4)


def edits(xml):
    out = []
    for m in re.finditer(r"<node[^>]*>", xml):
        t = m.group(0)
        if "android.widget.EditText" in t:
            b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', t)
            if b:
                g = [int(z) for z in b.groups()]
                out.append((g[0] + 40, (g[1] + g[3]) // 2))
    return out


def submit_dialog(dlg, label):
    cand = [(t, b) for t, b, c in nodes(dlg) if t == label]
    if not cand:
        return False
    t, b = max(cand, key=lambda z: z[1][1])
    # AlertDialog 按钮 tap 即触发 onClick 并自动 dismiss；再补回车会让
    # 焦点回落到设置页「注册/登录」行，把弹窗重新打开。
    sh(["shell", "input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)])
    time.sleep(0.8)
    return True


def enter_setting():
    for k in range(6):
        t = texts(ui("enter%d" % k))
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
    return ui("setting_top", EVD)


def main():
    os.makedirs(EVD, exist_ok=True)
    sh(["uninstall", PKG])
    print("install:", sh(["install", "-r", APK]).replace("\n", " "))
    sh(["logcat", "-c"])
    sh(["shell", "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1"])
    time.sleep(12)

    s = enter_setting()
    top = texts(s)
    print("SETTING TOP:", top[:60])
    RESULT["sections"] = [n for n in top if any(k in n for k in
                          ["个人中心", "订阅管理", "播放设置", "个性设置", "关于软件"])]
    RESULT["setting_top_png"] = shot("01_top")
    RESULT["initial_texts"] = top[:60]

    # 1 订阅管理：点播行不得再弹自定义输入框
    ok, pos = tap_text(s, "点播 · 后台下发")
    after = ui("noinput", EVD)
    RESULT["tap_vod_row"] = ok
    RESULT["vod_row_pos"] = pos
    RESULT["no_edittext_after_vod"] = "android.widget.EditText" not in after
    RESULT["no_input_texts"] = texts(after)[:20]
    RESULT["noinput_png"] = shot("02_noinput")
    print("1) 点播行", ok, pos, "无输入框:", RESULT["no_edittext_after_vod"])

    # 2 滚动抽验个性设置与关于软件
    screens = [top] + swipe_down(6)
    allt = [x for sc in screens for x in sc]
    RESULT["scroll_screens"] = [x[:40] for x in screens]
    RESULT["bottom_png"] = shot("03_bottom")
    need = ["首页模式", "全屏筛选模式", "桌面图标", "MDBList 设置", "海报个性设置",
            "无痕模式", "DoH", "调试日志", "备份恢复", "强制重启", "缓存",
            "弹幕设置", "聚合搜索", "关于软件", "版本"]
    RESULT["present_items"] = {k: any(k in x for x in allt) for k in need}
    print("2) 项目抽验:", RESULT["present_items"])

    # 3 回顶，注册
    swipe_up(9)
    t = ui("backtop", EVD)
    ok2, p2 = tap_text(t, "注册")
    dlg = ui("reg_dialog", EVD)
    RESULT["reg_dialog"] = texts(dlg)[:20]
    RESULT["reg_dialog_png"] = shot("04_reg_dialog")
    ep = edits(dlg)
    print("3) 注册弹窗", ok2, "edits", ep, "texts", RESULT["reg_dialog"])
    if ok2 and len(ep) >= 2:
        sh(["shell", "input", "tap", str(ep[0][0]), str(ep[0][1])])
        sh(["shell", "input", "text", USER])
        sh(["shell", "input", "tap", str(ep[1][0]), str(ep[1][1])])
        sh(["shell", "input", "text", PWD])
        time.sleep(0.5)
        RESULT["reg_submit"] = submit_dialog(ui("reg_filled", EVD), "注册")
        print("   reg_submit", RESULT["reg_submit"])
        time.sleep(7)
        shot("05_reg_result")

    # 4 登录
    t = ui("pre_login", EVD)
    ok3, p3 = tap_text(t, "登录")
    dlg2 = ui("login_dialog", EVD)
    RESULT["login_dialog"] = texts(dlg2)[:20]
    RESULT["login_dialog_png"] = shot("06_login_dialog")
    ep2 = edits(dlg2)
    print("4) 登录弹窗", ok3, "edits", ep2, "texts", RESULT["login_dialog"])
    if ok3 and len(ep2) >= 2:
        sh(["shell", "input", "tap", str(ep2[0][0]), str(ep2[0][1])])
        sh(["shell", "input", "text", USER])
        sh(["shell", "input", "tap", str(ep2[1][0]), str(ep2[1][1])])
        sh(["shell", "input", "text", PWD])
        time.sleep(0.5)
        RESULT["login_submit"] = submit_dialog(ui("login_filled", EVD), "登录")
        print("   login_submit", RESULT["login_submit"])
        time.sleep(8)
        shot("07_login_result")

    # 5 日志与证据
    log = os.path.join(EVD, "logcat_sections_final.txt")
    with open(log, "w", encoding="utf-8", errors="replace") as f:
        f.write(sh(["logcat", "-d", "-t", "6000"]))
    lines = open(log, encoding="utf-8", errors="replace").read().splitlines()
    key = [l for l in lines if "SettingSections" in l or "MemberCenter" in l
           or "SecureLinkV2: call" in l or "Toast callstack! strTip=" in l
           or "FATAL EXCEPTION" in l]
    RESULT["key_logs"] = key[-60:]
    print("5) key logs (last 25):")
    for l in key[-25:]:
        print("  ", l[:240])

    rp = os.path.join(EVD, "设置界面改版-真机抽验.json")
    with open(rp, "w", encoding="utf-8") as f:
        json.dump(RESULT, f, ensure_ascii=False, indent=2)
    print("RESULT", rp)


if __name__ == "__main__":
    main()
