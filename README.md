# QQbox

TV 端与手机版**二开源码汇总仓库**。后台 PHP 源码零改动，对接规则全部落在双端源码与 TV APK 注入层。

## 目录导航

| 路径 | 内容 |
|---|---|
| `tv/src/tvsec/` | TV 端 14 个 Java 注入层（secv2 / 分片 / ini / Room 注入 / 会员 / 设置界面重组） |
| `tv/tools/` | 33 个构建、注入、重签、真机抽验与验收脚本 |
| `tv/docs/` | 编译报告、对接方案、验收报告、真机证据 |
| `tv/upstream-reference/` | TV 上游分支关键 Kotlin 参考 |
| `mobile/AVBox/` | 手机版 `1.3.0-secv2` 完整源码（1007 个文本文件） |
| `mobile/assets-binary/` | 29 个二进制资产分卷（18 卷 `.b64` + manifest），`python mobile/restore_assets.py` 还原 |
| `rules/` | 上游基线、23 条差异/修改规则、前后端对接规则 |
| `tools/` | 上游更新移植、规则自检、GitHub 同步 |
| `docs/` | 上游更新移植流程、交付说明、移植报告 |

## 上游（用户指定）

| 端 | 上游 | 基线 |
|---|---|---|
| 手机版 | `https://github.com/XiaochangXu/AVBox` | main `4c978a19145f` (2026-12-05) |
| TV 版 | `https://github.com/cx342662/CatTV` | tv-v66 `7f70b5f35347`，main `f856b763` |


## 差异有多大

上游 1462 文件、二开 1036 文件：**SAME 99 / MODIFIED 34 / ADDED 903 / REMOVED 1329**。
逐字节一致只有 99 个，所以上游更新**不能直接 merge**，一律走规则驱动移植：
`tools/upstream_port.py` 出工单 → 三方 diff 保留对接钩子 → 重放 `PORT` 规则 → 同步本仓库。

## 常用命令

```
python tools/check_rules.py
python tools/upstream_port.py --tv-upstream ../_tvsrc_tv-v66 --mobile-upstream ../_upstream_avbox --out docs --check-remote
python tv/tools/build_tv.py
python tools/sync_github.py --root . --repo QQbox
```

## 当前成品事实

| 项 | 值 |
|---|---|
| TV APK | `CatTV-TV-ARM32-v84-secv2.apk` |
| bytes / entries | 36570285 / 1682 |
| MD5 | `ee8ba0d99ebd1ede2aa6a72a62ad1661` |
| SHA256 | `825a0f0f79c15bd62acd51a0a5b4c16f41557c7419bbe61a59a3e3f6e1187049` |
| 签名 DER SHA256 | `4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded` |
| 固定源码包 | `交付/AVBox-CatTV对接梳理-v0.1/TV端APK-源码.zip` |

每次修改都在既有交付产物上迭代，并覆盖式重打 `TV端APK-源码.zip` + `源码清单.json`，再同步本仓库。
