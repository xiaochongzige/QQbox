# -*- coding: utf-8 -*-
"""个人中心会员闭环抽验：登录 → 我的会员(get_vip) → 退出登录。

承接 final_verify.py 注册成功的账号，不重装 APK。
"""
import subprocess, time, re, os, json

ADB = r"C:/Users/Administrator/.workbuddy/binaries/android-sdk/platform-tools/adb.exe"
OUT = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/_analysis"
EVD = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/evidence"
USER, PWD = "tvsec2026", "tvsec2026"


def sh(args):
    p = subprocess.run([ADB] + args, capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    return (p.stdout or "").strip()


def ui(tag):
    remote = "/sdcard/lv_" + tag + ".xml"
    local = os.path.join(OUT, "lv_" + tag + ".xml")
    sh(["shell", "uiautomator", "dump", remote])
    sh(["pull", remote, local])
    return open(local, encoding="utf-8", errors="replace").read() if os.path.isfile(local) else ""


def nodes(s):
    out = []
    for m in re.finditer(r"<node[^>]*>", s):
        t = m.group(0)
        x = re.search(r'text="([^"]*)"', t)
        b = re.search(r'bounds="([^"]+)"', t)
        if x and x.group(1).strip() and b:
            g = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b.group(1))
            if g:
                out.append((x.group(1).strip(), tuple(int(z) for z in g.groups())))
    return out


def texts(s):
    return [t for t, _ in nodes(s)]


def tap_text(s, needle, offset=0.25):
    for t, (x0, y0, x1, y1) in nodes(s):
        if needle in t:
            px, py = int(x0 + (x1 - x0) * offset), (y0 + y1) // 2
            sh(["shell", "input", "tap", str(px), str(py)])
            time.sleep(0.7)
            sh(["shell", "input", "keyevent", "66"])
            time.sleep(1.3)
            return True, (px, py)
    return False, None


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


def submit(dlg, label):
    cand = [(t, b) for t, b in nodes(dlg) if t == label]
    if not cand:
        return False
    t, b = max(cand, key=lambda z: z[1][1])
    sh(["shell", "input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)])
    time.sleep(0.8)
    return True


def shot(tag):
    p = os.path.join(EVD, "tv_sections_" + tag + ".png")
    with open(p, "wb") as f:
        f.write(subprocess.run([ADB, "exec-out", "screencap", "-p"],
                               capture_output=True).stdout)
    return os.path.getsize(p)


def main():
    r = {}
    sh(["logcat", "-c"])
    # 关掉上一轮遗留弹窗；若已在设置页则保持不变
    for k in range(3):
        t = texts(ui("close%d" % k))
        if any(x in t for x in ["取消", "昵称（可选）"]):
            sh(["shell", "input", "keyevent", "4"])
            time.sleep(1.5)
        else:
            break
    top = ui("top")
    print("TOP:", texts(top)[:40])
    r["top"] = texts(top)[:40]
    if "个人中心" not in " ".join(texts(top)):
        # 不在设置页：回首页再点设置
        sh(["shell", "input", "keyevent", "4"])
        time.sleep(2)
        sh(["shell", "input", "tap", "1386", "65"])
        time.sleep(2)
        sh(["shell", "input", "keyevent", "66"])
        time.sleep(6)
        top = ui("top2")
        print("TOP2:", texts(top)[:40])

    ok, pos = tap_text(top, "登录")
    dlg = ui("login_dialog")
    r["login_dialog"] = texts(dlg)[:20]
    r["login_dialog_png"] = shot("08_login_dialog")
    ep = edits(dlg)
    print("登录弹窗", ok, pos, ep, r["login_dialog"])
    if ok and len(ep) >= 2:
        sh(["shell", "input", "tap", str(ep[0][0]), str(ep[0][1])])
        sh(["shell", "input", "text", USER])
        sh(["shell", "input", "tap", str(ep[1][0]), str(ep[1][1])])
        sh(["shell", "input", "text", PWD])
        time.sleep(0.5)
        r["submit"] = submit(ui("login_filled"), "登录")
        print("submitted", r["submit"])
        time.sleep(9)
        r["login_result_png"] = shot("09_login_result")
        r["after_login"] = texts(ui("after_login"))[:30]

    # 我的会员 → get_vip
    t = ui("pre_vip")
    ok2, _ = tap_text(t, "我的会员")
    time.sleep(4)
    vip = ui("vip_dialog")
    r["vip_dialog"] = texts(vip)[:20]
    r["vip_png"] = shot("10_my_vip")
    print("我的会员", ok2, r["vip_dialog"])

    log = os.path.join(EVD, "logcat_member_final.txt")
    with open(log, "w", encoding="utf-8", errors="replace") as f:
        f.write(sh(["logcat", "-d", "-t", "6000"]))
    lines = open(log, encoding="utf-8", errors="replace").read().splitlines()
    key = [l for l in lines if "MemberCenter" in l or "SecureLinkV2: call" in l
           or "Toast callstack! strTip=" in l or "FATAL EXCEPTION" in l]
    r["key_logs"] = key[-40:]
    print("--- key logs ---")
    for l in key[-20:]:
        print(" ", l[:240])
    p = os.path.join(EVD, "个人中心会员链路-真机抽验.json")
    with open(p, "w", encoding="utf-8") as f:
        json.dump(r, f, ensure_ascii=False, indent=2)
    print("RESULT", p)


if __name__ == "__main__":
    main()
