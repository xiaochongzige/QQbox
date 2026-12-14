# -*- coding: utf-8 -*-
"""真机抽验：四卡入口化 + 新窗口参数设定 + 左侧个人中心不动。"""
import subprocess, time, re, os, sys, json

ADB = r"C:/Users/Administrator/.workbuddy/binaries/android-sdk/platform-tools/adb.exe"
APK = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk"
OUT = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/_analysis"
EV = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/evidence"

SECTIONS = ["订阅管理", "播放设置", "个性设置", "关于软件"]
CONTENT = ["点播", "直播", "壁纸", "播放参数", "弹幕设置", "聚合搜索",
           "首页模式", "全屏筛选模式", "桌面图标", "MDBList 设置", "无痕模式", "版本"]
EXPECT = {
    "订阅管理": ["点播", "直播", "壁纸"],
    "播放设置": ["播放参数", "弹幕设置", "聚合搜索"],
    "个性设置": ["首页模式", "全屏筛选", "桌面图标", "MDBList", "无痕模式", "缓存"],
    "关于软件": ["版本"],
}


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
    return [n.get("text", "") for n in nodes(s) if n.get("text")]


def bounds_of(ns, needle, exact=False):
    for n in ns:
        t = n.get("text", "")
        if (t == needle) if exact else (needle in t):
            m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n.get("bounds", ""))
            if m:
                return [int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4))]
    return None


def center(b):
    return ((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)


def tap(b):
    x, y = center(b)
    sh(["shell", "input", "tap", str(x), str(y)])
    time.sleep(1.0)


def shot(name):
    p = subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True)
    path = os.path.join(EV, name)
    open(path, "wb").write(p.stdout)
    print("  png", name, os.path.getsize(path))
    return path


def enter_setting():
    for k in range(5):
        t = texts(ui("entry_step%d" % k))
        print("step", k, t[:8])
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
    probe = texts(ui("entry_enter"))
    print("enter probe:", probe[:10])
    if not any("个人中心" in x for x in probe):
        sh(["shell", "input", "keyevent", "66"])
        time.sleep(5)
    else:
        time.sleep(3)


def main():
    if "--no-install" not in sys.argv:
        sh(["uninstall", "com.cattv.tv"])
        print("install:", sh(["install", "-r", APK]).replace("\n", " "))
        sh(["logcat", "-c"])
        sh(["shell", "monkey", "-p", "com.cattv.tv",
            "-c", "android.intent.category.LAUNCHER", "1"])
        time.sleep(12)
    enter_setting()

    s = ui("entry_home")
    ns, ts = nodes(s), texts(s)
    joined = " ".join(ts)
    print("HOME TEXTS:", ts[:80])
    print("EDITTEXT:", sum(1 for n in ns if n.get("class", "").endswith("EditText")))
    print("ENTRY_HINTS:", sum(1 for x in ts if x == "点击进入设置"))
    leaked = [x for x in CONTENT if any(x in t for t in ts)]
    print("CONTENT_LEAK_IN_CARDS:", leaked)
    print("MEMBER_ROWS:", {w: (w in ts) for w in ["登录", "注册", "我的会员", "退出登录"]})
    print("SECTION_TITLES:")
    card_bounds = {}
    for w in SECTIONS:
        b = bounds_of(ns, w + "  ▸")
        card_bounds[w] = b
        print("  ", w, b)
    shot("tv_entry_01_home.png")

    results = {}
    for w in SECTIONS:
        b = bounds_of(nodes(ui("entry_before_" + w)), w + "  ▸")
        if b is None:
            print("MISSING TITLE", w)
            results[w] = {"opened": False}
            continue
        tap(b)
        cur = texts(ui("entry_probe_" + w))
        if not any(x == w for x in cur) or not any(x in " ".join(cur) for x in EXPECT[w]):
            sh(["shell", "input", "keyevent", "66"])
            time.sleep(2)
        s2 = ui("entry_win_" + w)
        n2, t2 = nodes(s2), texts(s2)
        if w == "个性设置":
            # 条目多，ScrollView 需滚动一次再抓，合并可见文本
            sh(["shell", "input", "swipe", "960", "760", "960", "300", "500"])
            time.sleep(1.2)
            t3 = texts(ui("entry_scroll_" + w))
            shot("tv_entry_15_个性设置_滚动.png")
            t2 = t2 + [x for x in t3 if x not in t2]
        j2 = " ".join(t2)
        hit = [x for x in EXPECT[w] if x in j2]
        # 别的板块内容不应混进本窗口
        other = [x for k, v in EXPECT.items() if k != w for x in v if x in j2]
        et = sum(1 for n in n2 if n.get("class", "").endswith("EditText"))
        print("WINDOW", w, "hit=", hit, "other=", other, "edittext=", et)
        print("  texts:", t2[:30])
        shot("tv_entry_1%d_%s.png" % (SECTIONS.index(w) + 1, w))
        results[w] = {"opened": bool(hit), "hit": hit, "other_leak": other,
                      "edittext_count": et, "texts": t2[:60]}
        sh(["shell", "input", "keyevent", "4"])   # BACK 关闭新窗口
        time.sleep(2)
        back = texts(ui("entry_back_" + w))
        results[w]["back_to_setting"] = any("点击进入设置" in x for x in back)
        results[w]["content_hidden_after_back"] = not any(
            x in " ".join(back) for x in CONTENT)
        print("  back:", results[w]["back_to_setting"],
              "hidden:", results[w]["content_hidden_after_back"])

    log = sh(["logcat", "-d", "-t", "8000"])
    open(os.path.join(EV, "logcat_entry_final.txt"), "w",
         encoding="utf-8", errors="replace").write(log)
    hits = [l for l in log.splitlines()
            if "SettingSections" in l or "FATAL EXCEPTION" in l or "WindowLeaked" in l]
    print("--- key logs ---")
    for l in hits[-40:]:
        print(l[:260])

    res = {
        "layout": "card-entry (left 36% member + right 2x2 entry cards)",
        "home_texts": ts,
        "entry_hints": sum(1 for x in ts if x == "点击进入设置"),
        "content_leak_in_cards": leaked,
        "member_rows": {w: (w in ts) for w in ["登录", "注册", "我的会员", "退出登录"]},
        "card_title_bounds": card_bounds,
        "windows": results,
        "key_logs": hits[-40:],
        "fatal": [l for l in hits if "FATAL" in l or "WindowLeaked" in l],
    }
    open(os.path.join(EV, "设置界面入口窗口化-真机抽验.json"), "w",
         encoding="utf-8").write(json.dumps(res, ensure_ascii=False, indent=2))
    print("DONE")


if __name__ == "__main__":
    main()
