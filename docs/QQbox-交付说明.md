# QQbox 仓库交付说明（2026-12-14）

## 本轮完成

1. TV 设置界面按参考图改为左侧大卡 + 右侧 2×2 卡片网格，五板块名称与全部功能不变；
   删除点播/直播/壁纸标题里的「后台下发」。
2. 新建 GitHub 仓库 `xiaochongzige/QQbox`，汇总 TV 端与手机版二开源码。
3. 按用户指定的两个上游（`XiaochangXu/AVBox`、`cx342662/CatTV`）统计真实差异，
   产出 23 条修改规则、上游基线、移植工具与移植流程。

## 真实差异

| 项 | 值 |
|---|---|
| 手机版上游 | `XiaochangXu/AVBox` main `4c978a19145f` (2026-12-05, first commit) |
| TV 版上游 | `cx342662/CatTV` tv-v66 `7f70b5f35347` / main `f856b763` |
| 上游 / 本地文件 | 1462 / 1036 |
| SAME / MODIFIED / ADDED / REMOVED | 99 / 34 / 903 / 1329 |
| 规则条数 | 23（TV 12 / Mobile 6 / Both 5） |

## 真机抽验（emulator-5554）

- 五板块全部命中；个性设置 11 项、播放设置 3 项、订阅管理 3 项、关于软件版本行。
- 点播行点击后 UI 树 `EditText` 数 0；文本中无「后台下发」。
- 卡片标题 bounds：个人中心 [108,826][687,918]、订阅管理 [751,359][1249,451]、
  播放设置 [1313,365][1812,457]、关于软件 [1313,656][1812,748]，符合左大卡 + 右 2×2。
- 「首页模式」紧凑化后单行 [775,542][927,583]，不再竖排。
- 日志 `rebuilt 5 sections, rows=18, input_disabled=3, member_rows=4, layout=card-grid`。

## 产物

- `交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk`（36570285 B, MD5 `ee8ba0d99ebd1ede2aa6a72a62ad1661`）
- `交付/AVBox-CatTV对接梳理-v0.1/TV端APK-源码.zip` + `源码清单.json`（覆盖式重打）
- 本仓库：`https://github.com/xiaochongzige/QQbox`
