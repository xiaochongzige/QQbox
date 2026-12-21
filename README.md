# QQbox

TV 端与手机版**二开源码汇总仓库**。后台 PHP 源码零改动，对接规则全部落在双端源码与 TV APK 注入层。

## 目录导航

| 路径 | 内容 |
|---|---|
| `tv/src/tvsec/` | TV 端 14 个 Java 注入层（secv2 / 分片 / ini / Room 注入 / 会员 / 设置界面重组） |
| `tv/tools/` | 42 个构建、注入、重签、真机抽验与验收脚本 |
| `tv/docs/` | 编译报告、对接方案、验收报告、真机证据 |
| `tv/upstream-reference/` | TV 上游分支关键 Kotlin 参考 |
| `mobile/AVBox/` | 手机版 `1.3.0-secv2` 完整源码（1007 个文本文件） |
| `mobile/assets-binary/` | 29 个二进制资产分卷（18 卷 `.b64` + manifest），`python mobile/restore_assets.py` 还原 |
| `rules/` | 上游基线、24 条差异/修改规则、前后端对接规则 |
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
| bytes / entries | 36574381 / 1682 |
| MD5 | `eb367c8b3ac599d3d3c927484a405cd7` |
| SHA256 | `9f89af27c32626383939e90640ab093ee4408012ca2c43089d4320fa0fe12888` |
| 签名 DER SHA256 | `4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded` |
| 版本 | v1.7（设置页首帧闪旧界面修复） |
| 固定源码包 | `交付/AVBox-CatTV对接梳理-v0.1/TV端APK-源码.zip` |

每次修改都在既有交付产物上迭代，并覆盖式重打 `TV端APK-源码.zip` + `源码清单.json`，再同步本仓库。

## 从本仓库重建 TV APK

`tv/src/tvsec/`（14 个 Java）、`tv/build-inputs/keystore/`（签名 PEM）与 `tv/tools/`
（构建脚本）已全部入仓；**唯一外部输入**是二进制 unsigned 基线包（`.gitignore` 排除 `*.apk`），
按 `tv/build-inputs/BASELINE.md` 用 `tv_patch.py` 从原始 TV APK 生成，或复用交付目录同名文件。
`build_tv.py` 所有工具路径均可用 `QQBOX_*` 环境变量覆盖，仓库布局/交付布局自动识别：

```
python mobile/restore_assets.py --verify-only     # 校验 29 个二进制资产分卷
python tools/check_rules.py
python tv/tools/build_tv.py                      # 需 QQBOX_UNSIGNED 指向 unsigned 基线包
python tv/tools/test_domain.py
```

2026-12-21 已从纯仓库源码重建一次，成品 MD5 与上表一致（`eb367c8b…`），详见 `docs/源码完整性复查-2026-12-21.md`。
