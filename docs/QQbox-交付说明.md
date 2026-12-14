# QQbox 仓库交付说明（2026-12-14）

## 本轮完成

1. TV 设置界面四卡入口窗口化：左侧个人中心大卡不动，右侧 2×2 四卡只放板块入口，
   点击后在独立窗口显示该板块参数条目；四框内不显示任何条目内容。
2. 手机版源码与本次改完的 TV 端源码全部同步到 `https://github.com/xiaochongzige/QQbox`。
3. 按用户指定的两个上游（`XiaochangXu/AVBox`、`cx342662/CatTV`）再次校验差异规则，
   新增 TV-013 设置窗口规则；`upstream_port.py --fetch --apply-safe` 支持上游更新时双端迭代。

## 真实差异

| 项 | 值 |
|---|---|
| 手机版上游 | `XiaochangXu/AVBox` main `4c978a19145f` (2026-12-05, first commit) |
| TV 版上游 | `cx342662/CatTV` tv-v66 `7f70b5f35347` / main `f856b763` |
| 上游 / 本地文件 | 1462 / 1036 |
| SAME / MODIFIED / ADDED / REMOVED | 99 / 34 / 903 / 1329 |
| 规则条数 | 24（TV 13 / Mobile 6 / Both 5） |

## 真机抽验（emulator-5554）

- 设置页首页只有 5 个板块名 + 4 个「点击进入设置」+ 个人中心 4 行；`CONTENT_LEAK_IN_CARDS` 为空。
- 四个入口窗口逐一打开：订阅管理 3 行、播放设置 3 行、个性设置 11 行、关于软件版本行，
  无跨板块内容、无 `EditText`，BACK 返回后条目全部隐藏；无 FATAL / WindowLeaked。
- 卡片标题 bounds：订阅管理 [751,276][1249,368]、播放设置 [1313,276][1812,368]、
  个性设置 [751,600][1249,692]、关于软件 [1313,600][1812,692]，符合右侧 2×2。
- 日志 `rebuilt 5 sections, rows=18, input_disabled=3, member_rows=4, layout=card-entry, windows=4, parked_rows=18`。

## 产物

- `交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk`（36574381 B, MD5 `4f5b9ce64a377f878bd7e2cd3881fe5c`）
- `交付/AVBox-CatTV对接梳理-v0.1/TV端APK-源码.zip` + `源码清单.json`（覆盖式重打）
- 本仓库：`https://github.com/xiaochongzige/QQbox`
