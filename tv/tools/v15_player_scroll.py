# -*- coding: utf-8 -*-
"""补验：播放设置窗口滚动到底，9 项播放参数全部平铺可见、无「播放参数」入口。"""
import json, sys, os
sys.path.insert(0, r"C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/_analysis")
import v15_verify as V

V.ensure_setting("ps")
sh = V.sh
ui = V.ui
texts = V.texts
print("setting:", texts(ui("v15_ps_home"))[:12])

V.tap(1323, 274, 0.8)
V.key(66, 1.5)
t0 = texts(ui("v15_ps_top"))
sh(["shell", "input", "swipe", "960", "900", "960", "280", "600"])
import time; time.sleep(1.2)
t1 = texts(ui("v15_ps_bottom"))
V.shot("tv_v15_16_播放设置_滚动到底.png")
merged = t0 + [x for x in t1 if x not in t0]
print("TOP:", t0[:40])
print("BOTTOM:", t1[:40])
items = V.PLAYER_ITEMS
hit = [x for x in items if x in " ".join(merged)]
print("PLAYER ITEMS:", hit, "missing:", [x for x in items if x not in hit])
print("弹幕设置/聚合搜索:", [x for x in ("弹幕设置", "聚合搜索") if x in " ".join(merged)])
print("播放参数 in window:", "播放参数" in " ".join(merged))

res = {"top_texts": t0, "bottom_texts": t1, "player_items_visible": hit,
       "player_items_missing": [x for x in items if x not in hit],
       "danmaku_search_visible": [x for x in ("弹幕设置", "聚合搜索") if x in " ".join(merged)],
       "播放参数_entry_removed": "播放参数" not in " ".join(merged)}
p = os.path.join(V.EV, "播放参数平铺-真机抽验.json")
json.dump(res, open(p, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
mp = os.path.join(V.EV, "设置界面v15-真机抽验.json")
d = json.load(open(mp, encoding="utf-8"))
d["player_scroll"] = res
json.dump(d, open(mp, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
print("DONE", p)
