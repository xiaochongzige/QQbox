# -*- coding: utf-8 -*-
"""卡片网格二次抽验：滚动查看下半部、验证首页模式单行、点播行无输入框、登录弹窗。"""
import subprocess, time, re, os, json

ADB = r"C:/Users/Administrator/.workbuddy/binaries/android-sdk/platform-tools/adb.exe"
OUT = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/_analysis"
EV = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/evidence"


def sh(args):
    p = subprocess.run([ADB] + args, capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    return (p.stdout or "").strip()


def ui(tag):
    remote, local = "/sdcard/" + tag + ".xml", os.path.join(OUT, tag + ".xml")
    sh(["shell", "uiautomator", "dump", remote])
    sh(["pull", remote, local])
    return open(local, encoding="utf-8", errors="replace").read() if os.path.isfile(local) else ""


def nodes(s):
    return [dict(re.findall(r'(\w[\w-]*)="([^"]*)"', m))
            for m in re.findall(r'<node ([^>]*)/>', s)]


def texts(s):
    return re.findall(r'text="([^"]+)"', s)


def snap(name):
    p = subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True)
    f = os.path.join(EV, name)
    open(f, "wb").write(p.stdout)
    return os.path.getsize(f)


def bounds_of(ns, text):
    for n in ns:
        if n.get("text") == text:
            return n.get("bounds")
    return None


def main():
    cur = texts(ui("g2_start"))
    print("START:", cur[:12])
    if not any("个人中心" in x for x in cur):
        sh(["shell", "input", "tap", "1386", "65"])
        time.sleep(3)
        cur = texts(ui("g2_enter"))
        if not any("个人中心" in x for x in cur):
            sh(["shell", "input", "keyevent", "66"])
            time.sleep(5)
    s = ui("g2_top")
    ns = nodes(s)
    print("TOP texts:", texts(s)[:60])
    print("首页模式 bounds:", bounds_of(ns, "首页模式"))
    print("标准模式 bounds:", bounds_of(ns, "标准模式"))
    print("EDITTEXT top:", sum(1 for n in ns if n.get("class", "").endswith("EditText")))
    print("png1", snap("tv_grid_01_setting.png"))

    # 点播整行点击：不应弹出任何输入框
    b = bounds_of(ns, "点播")
    print("点播 bounds", b)
    if b:
        v = [int(x) for x in re.findall(r"\d+", b)]
        sh(["shell", "input", "tap", str((v[0] + v[2]) // 2), str((v[1] + v[3]) // 2)])
        time.sleep(1)
        sh(["shell", "input", "keyevent", "66"])
        time.sleep(1.5)
    s2 = ui("g2_after_vod")
    ns2 = nodes(s2)
    edit = [n.get("bounds") for n in ns2 if n.get("class", "").endswith("EditText")]
    print("EDITTEXT after 点播:", edit)
    print("png_vod", snap("tv_grid_02_no_input.png"))

    # 滚动到下半部，检查个性设置标题和底部栏
    for _ in range(4):
        sh(["shell", "input", "swipe", "960", "900", "960", "300", "400"])
        time.sleep(0.7)
    s3 = ui("g2_bottom")
    ns3 = nodes(s3)
    t3 = texts(s3)
    print("BOTTOM texts:", t3[:80])
    print("个性设置 title:", [x for x in t3 if "个性设置" in x])
    print("关于软件 count:", sum(1 for x in t3 if "关于软件" in x))
    print("png_bottom", snap("tv_grid_03_bottom.png"))

    res = {
        "首页模式_bounds": bounds_of(ns, "首页模式"),
        "标准模式_bounds": bounds_of(ns, "标准模式"),
        "edittext_top": sum(1 for n in ns if n.get("class", "").endswith("EditText")),
        "edittext_after_vod": edit,
        "backend_suffix": "后台下发" in " ".join(texts(s) + t3),
        "bottom_texts": t3,
        "sections_bottom": [x for x in t3 if any(w in x for w in
                            ["个人中心", "订阅管理", "播放设置", "个性设置", "关于软件"])],
    }
    open(os.path.join(EV, "设置界面卡片网格-真机抽验.json"), "w",
         encoding="utf-8").write(json.dumps(res, ensure_ascii=False, indent=2))
    print(json.dumps(res, ensure_ascii=False, indent=2)[:2000])


if __name__ == "__main__":
    main()
