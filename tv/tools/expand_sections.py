# -*- coding: utf-8 -*-
"""逐个展开五个板块，抓取每次的 UI 文本与截图，验证迁移与去输入框。"""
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
    if os.path.isfile(local):
        return open(local, encoding="utf-8", errors="replace").read()
    return ""


def nodes(s):
    out = []
    for m in re.finditer(r"<node[^>]*>", s):
        t = m.group(0)
        x = re.search(r'text="([^"]+)"', t)
        b = re.search(r'bounds="([^"]+)"', t)
        rid = re.search(r'resource-id="([^"]+)"', t)
        if x and x.group(1).strip():
            out.append((x.group(1).strip(), b.group(1) if b else "",
                        rid.group(1) if rid else ""))
    return out


def click_text(s, needle):
    for txt, box, rid in nodes(s):
        if needle in txt:
            m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", box)
            if m:
                x = (int(m.group(1)) + int(m.group(3))) // 2
                y = (int(m.group(2)) + int(m.group(4))) // 2
                sh(["shell", "input", "tap", str(x), str(y)])
                time.sleep(0.9)
                # TV 遥控器语义：tap 只把焦点落到条目，ENTER 才真正触发 click
                sh(["shell", "input", "keyevent", "66"])
                return True, (x, y)
    return False, None


def main():
    targets = ["订阅管理", "播放设置", "个性设置", "关于软件"]
    s = ui("exp0")
    print("INIT:", [t for t, _, _ in nodes(s)])
    for i, name in enumerate(targets, 1):
        ok, pos = click_text(s, name)
        print("click", name, ok, pos)
        time.sleep(2)
        s = ui("exp%d" % i)
        print("AFTER %s:" % name, [t for t, _, _ in nodes(s)])
        # 截图
        png = os.path.join(OUT, "tv_exp%d.png" % i)
        with open(png, "wb") as f:
            f.write(subprocess.run([ADB, "exec-out", "screencap", "-p"],
                                   capture_output=True).stdout)
    print("final texts:", [t for t, _, _ in nodes(s)])


if __name__ == "__main__":
    main()
