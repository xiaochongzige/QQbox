# -*- coding: utf-8 -*-
"""真机抽验 v1.5：四卡对齐 / 只显示板块名且整卡可点 / 播放参数 9 项平铺。"""
import subprocess, time, re, os, sys, json

ADB = r"C:/Users/Administrator/.workbuddy/binaries/android-sdk/platform-tools/adb.exe"
APK = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk"
OUT = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/_analysis"
EV = r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1/evidence"

SECTIONS = ["订阅管理", "播放设置", "个性设置", "关于软件"]
PLAYER_ITEMS = ["播放引擎", "解码设置", "智能去广", "渲染方式", "缩放比例",
                "字幕样式", "长按倍速", "自动换源", "提前切集"]
EXPECT = {
    "订阅管理": ["点播", "直播", "壁纸"],
    "播放设置": PLAYER_ITEMS + ["弹幕设置", "聚合搜索"],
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


def all_nodes(s):
    return [dict(re.findall(r'(\w[\w-]*)="([^"]*)"', m))
            for m in re.findall(r'<node ([^>]*)>', s)]


def texts(s):
    return [n.get("text", "") for n in nodes(s) if n.get("text")]


def bounds(n):
    m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n.get("bounds", ""))
    return [int(m.group(i)) for i in range(1, 5)] if m else None


def bounds_of(ns, needle, exact=False):
    for n in ns:
        t = n.get("text", "")
        if (t == needle) if exact else (needle in t):
            b = bounds(n)
            if b: return b
    return None


def tap(x, y, wait=1.6):
    sh(["shell", "input", "tap", str(x), str(y)])
    time.sleep(wait)


def key(k, wait=1.6):
    sh(["shell", "input", "keyevent", str(k)])
    time.sleep(wait)


def shot(name):
    p = subprocess.run([ADB, "exec-out", "screencap", "-p"], capture_output=True)
    path = os.path.join(EV, name)
    open(path, "wb").write(p.stdout)
    return path


def ensure_setting(tag="es"):
    """确认停在设置页；首页浮层先 BACK 关掉，再点顶部设置图标。"""
    for k in range(8):
        t = texts(ui("v15_%s%d" % (tag, k)))
        if any("个人中心" in x for x in t):
            return True, t
        if any("允许" in x for x in t) and any("拒绝" in x for x in t):
            tap(1350, 605, 3); continue
        if any("同 意" in x or "同意" in x for x in t):
            tap(960, 837, 5); continue
        if any(x == "设置" for x in t):
            tap(1386, 65, 3); continue
        key(4, 1.2)
    return False, texts(ui("v15_%s_fail" % tag))


def clickable_cards(s):
    """四个入口卡：名称 TextView 铺满整卡且 clickable=true，本身就是点击生效范围"""
    out = []
    for n in nodes(s):
        if (n.get("class", "") == "android.widget.TextView"
                and n.get("clickable") == "true"
                and n.get("text", "") in SECTIONS):
            b = bounds(n)
            if b and b[2] - b[0] > 200 and b[3] - b[1] > 80:
                out.append(b)
    return sorted(out, key=lambda b: (b[1], b[0]))


def host_for(nb, cards):
    for b in cards:
        if nb and b[0] <= nb[0] and b[2] >= nb[2] and b[1] <= nb[1] and b[3] >= nb[3]:
            return b
    return None


def main():
    if "--no-install" not in sys.argv:
        sh(["uninstall", "com.cattv.tv"])
        print("install:", sh(["install", "-r", APK]).replace("\n", " "))
        sh(["logcat", "-c"])
        sh(["shell", "monkey", "-p", "com.cattv.tv",
            "-c", "android.intent.category.LAUNCHER", "1"])
        time.sleep(12)
    ok, ts = ensure_setting("enter")
    print("ENTER SETTING:", ok, ts[:20])

    s = ui("v15_home")
    ns = nodes(s)
    ts = texts(s)
    print("HOME TEXTS:", ts[:60])
    cards = clickable_cards(s)
    print("CARDS:", cards)
    name_bounds = {w: bounds_of(ns, w, True) for w in SECTIONS}
    print("NAME BOUNDS:", name_bounds)
    left_title = bounds_of(ns, "个人中心  ▾")
    left_shell = [b for b in [bounds(n) for n in all_nodes(s)]
                  if b and b[0] < 100 and b[1] < 100 and b[2] < 800 and b[3] > 900]
    print("LEFT SHELL:", left_shell, "LEFT TITLE:", left_title)
    bottom = [b[3] for b in cards if cards and b[1] > cards[0][3]]
    top = [b[1] for b in cards if cards and b[1] < cards[0][3]]
    shot("tv_v15_01_home.png")

    res = {
        "home_texts": ts,
        "entry_hints": sum(1 for x in ts if x in ("点击进入设置", "订阅管理  ▸",
                                                  "播放设置  ▸", "个性设置  ▸", "关于软件  ▸")),
        "section_names": {w: (w in ts) for w in SECTIONS},
        "cards": cards,
        "name_bounds": name_bounds,
        "left_shell": left_shell,
        "left_title_bounds": left_title,
        "bottom_row_bottoms": bottom,
        "top_row_tops": top,
        "aligned": bool(left_shell and bottom and top
                        and all(abs(b - left_shell[0][3]) <= 4 for b in bottom)
                        and all(abs(t - left_shell[0][1]) <= 4 for t in top)),
        "member_rows": {w: (w in ts) for w in ["登录", "注册", "我的会员", "退出登录"]},
        "name_centered": {},
        "windows": {},
    }
    for b in cards:
        cx, cy = (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
        for w in SECTIONS:
            nb = name_bounds[w]
            if nb and b[0] <= nb[0] and b[2] >= nb[2] and b[1] <= nb[1] and b[3] >= nb[3]:
                res["name_centered"][w] = abs((nb[0] + nb[2]) // 2 - cx) <= 24 and abs((nb[1] + nb[3]) // 2 - cy) <= 24
    print("NAME_CENTERED:", res["name_centered"], "ALIGNED:", res["aligned"])

    for w in SECTIONS:
        nb, host = name_bounds[w], host_for(name_bounds[w], cards)
        if host is None:
            res["windows"][w] = {"opened": False}; continue
        # 点名称之外的卡片左内边缘：验证「整块版块都是点击生效范围」。
        # TV 端 tap 负责把焦点落到该版块，OK 键（keyevent 66）触发点击，与遥控器一致。
        x, y = host[0] + 30, (host[1] + host[3]) // 2
        tap(x, y, 0.8)
        sf = ui("v15_focus_" + w)
        focused = [(n.get("text", ""), bounds(n)) for n in all_nodes(sf)
                   if n.get("focused") == "true"]
        key(66, 1.2)
        s2 = ui("v15_win_" + w)
        n2, t2 = nodes(s2), texts(s2)
        if w == "个性设置":
            sh(["shell", "input", "swipe", "960", "760", "960", "300", "500"])
            time.sleep(1.2)
            t3 = texts(ui("v15_scroll_" + w))
            t2 = t2 + [x for x in t3 if x not in t2]
        j2 = " ".join(t2)
        hit = [x for x in EXPECT[w] if x in j2]
        other = [x for k, v in EXPECT.items() if k != w for x in v if x in j2]
        et = sum(1 for n in n2 if n.get("class", "").endswith("EditText"))
        print("WINDOW", w, "edge_tap=", (x, y), "hit=", hit, "other=", other, "edittext=", et)
        print("  texts:", t2[:40])
        shot("tv_v15_1%d_%s.png" % (SECTIONS.index(w) + 1, w))
        res["windows"][w] = {"opened": bool(hit), "edge_tap": [x, y],
                             "focused_after_edge_tap": focused, "hit": hit,
                             "other_leak": other, "edittext_count": et, "texts": t2[:60],
                             "播放参数_in_window": "播放参数" in j2,
                             "player_items": [x for x in PLAYER_ITEMS if x in j2]}
        key(4, 2)
        ensure_setting("back_" + w[:2])

    log = sh(["logcat", "-d", "-t", "8000"])
    open(os.path.join(EV, "logcat_v15_final.txt"), "w",
         encoding="utf-8", errors="replace").write(log)
    hits = [l for l in log.splitlines()
            if "SettingSections" in l or "FATAL EXCEPTION" in l or "WindowLeaked" in l]
    res["key_logs"] = hits[-45:]
    res["fatal"] = [l for l in hits if "FATAL" in l or "WindowLeaked" in l]
    print("--- key logs ---")
    for l in hits[-25:]:
        print(l[:240])
    open(os.path.join(EV, "设置界面v15-真机抽验.json"), "w",
         encoding="utf-8").write(json.dumps(res, ensure_ascii=False, indent=2))
    print("DONE")


if __name__ == "__main__":
    main()
