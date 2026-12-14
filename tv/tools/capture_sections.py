# -*- coding: utf-8 -*-
"""滚动截屏设置页五板块，并验证去输入 / 登录链路。"""
import subprocess, time, re, os

ADB = r"C:/Users/Administrator/.workbuddy/binaries/android-sdk/platform-tools/adb.exe"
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
    return open(local, encoding="utf-8", errors="replace").read() if os.path.isfile(local) else ""


def texts(s):
    return re.findall(r'text="([^"]+)"', s)


def shot(tag):
    p = os.path.join(OUT, tag + ".png")
    with open(p, "wb") as f:
        f.write(subprocess.run([ADB, "exec-out", "screencap", "-p"],
                               capture_output=True).stdout)
    return os.path.getsize(p)


def click(s, needle):
    for m in re.finditer(r"<node[^>]*>", s):
        t = m.group(0)
        x = re.search(r'text="([^"]*)"', t)
        b = re.search(r'bounds="([^"]+)"', t)
        if x and needle in x.group(1) and b:
            g = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b.group(1))
            if g:
                px = (int(g.group(1)) + int(g.group(3))) // 2
                py = (int(g.group(2)) + int(g.group(4))) // 2
                sh(["shell", "input", "tap", str(px), str(py)])
                time.sleep(0.8)
                sh(["shell", "input", "keyevent", "66"])
                time.sleep(1.2)
                return True, (px, py)
    return False, None


def main():
    s = ui("cap0")
    print("SCREEN 0:", texts(s)[:40])
    print("png", shot("tv_sec_screen0"))
    for i in range(1, 5):
        sh(["shell", "input", "swipe", "960", "900", "960", "260", "500"])
        time.sleep(1.2)
        s = ui("cap%d" % i)
        print("SCREEN %d:" % i, texts(s)[:40])
        print("png", shot("tv_sec_screen%d" % i))
    # 回到顶部，验证点播行不再弹输入框
    for _ in range(6):
        sh(["shell", "input", "swipe", "960", "260", "960", "900", "400"])
        time.sleep(0.5)
    s = ui("cap_top")
    print("TOP:", texts(s)[:25])
    ok, pos = click(s, "点播 · 后台下发")
    s2 = ui("cap_noinput")
    t2 = texts(s2)
    print("tap 点播行", ok, pos)
    print("after tap texts:", t2[:25])
    print("edittext_present:", "EditText" in s2 or "android.widget.EditText" in s2)
    # 登录链路
    ok2, pos2 = click(s2, "登录")
    s3 = ui("cap_login")
    print("tap 登录", ok2, pos2, "dialog texts:", texts(s3)[:20])
    print("edittext_in_dialog:", "android.widget.EditText" in s3)


if __name__ == "__main__":
    main()
