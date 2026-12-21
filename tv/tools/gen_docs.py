# -*- coding: utf-8 -*-
"""生成 QQbox 仓库的 README / 分端说明 / 对接规则 / 移植流程 / CI。"""
import os, json, hashlib, zipfile

W = r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02"
Q = os.path.join(W, "_QQbox")
D = os.path.join(W, "交付", "AVBox-CatTV对接梳理-v0.1")
APK = os.path.join(D, "CatTV-TV-ARM32-v84-secv2.apk")
SRC = os.path.join(D, "TV端APK-源码.zip")
b = open(APK, "rb").read()
APK_MD5, APK_SHA, APK_BYTES = hashlib.md5(b).hexdigest(), hashlib.sha256(b).hexdigest(), len(b)
z = zipfile.ZipFile(APK)
ENTRIES = len(z.namelist())
R = json.load(open(os.path.join(Q, "rules", "upstream_diff_rules.json"), encoding="utf-8"))
B = json.load(open(os.path.join(Q, "rules", "upstream_baseline.json"), encoding="utf-8"))
st = B["diff_stats"]
_TV_TOOLS = os.path.join(Q, "tv", "tools")
TOOLS_COUNT = len([x for x in os.listdir(_TV_TOOLS)
                   if os.path.isfile(os.path.join(_TV_TOOLS, x))])


def put(rel, text):
    p = os.path.join(Q, rel.replace("/", os.sep))
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, "w", encoding="utf-8") as f:
        f.write(text)


put("README.md", """# QQbox

TV 端与手机版**二开源码汇总仓库**。后台 PHP 源码零改动，对接规则全部落在双端源码与 TV APK 注入层。

## 目录导航

| 路径 | 内容 |
|---|---|
| `tv/src/tvsec/` | TV 端 14 个 Java 注入层（secv2 / 分片 / ini / Room 注入 / 会员 / 设置界面重组） |
| `tv/tools/` | %d 个构建、注入、重签、真机抽验与验收脚本 |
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
| 手机版 | `https://github.com/XiaochangXu/AVBox` | main `%s` (2026-12-05) |
| TV 版 | `https://github.com/cx342662/CatTV` | tv-v66 `%s`，main `f856b763` |


## 差异有多大

上游 %d 文件、二开 %d 文件：**SAME %d / MODIFIED %d / ADDED %d / REMOVED %d**。
逐字节一致只有 %d 个，所以上游更新**不能直接 merge**，一律走规则驱动移植：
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
| TV APK | `%s` |
| bytes / entries | %d / %d |
| MD5 | `%s` |
| SHA256 | `%s` |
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
""" % (TOOLS_COUNT, B["upstreams"]["mobile"]["baseline_commit"][:12],
       B["upstreams"]["tv"]["baseline_commit"][:12],
       st["upstream_files"], st["local_files"], st["same"], st["modified"],
       st["added"], st["removed"], st["same"],
       os.path.basename(APK), APK_BYTES, ENTRIES, APK_MD5, APK_SHA))

put("tv/README.md", """# TV 端二开源码

基线成品 `CatTV-TV-ARM32-v84.apk`（`1.3.4-TV-v84`），上游 `https://github.com/cx342662/CatTV`。
TV 端二开**不改上游源码**：在最终 APK 上重放注入规则，由 `tools/build_tv.py` 一键完成。

## 注入层 `src/tvsec/`（14 个 Java）

| 文件 | 职责 |
|---|---|
| `SecApplication.java` | Application 挂载点，attachBaseContext 启动代理与早期绑定 |
| `SecBootstrap.java` | 启动编排，子线程跑网络 + join，衔接原生 Config 读取时序 |
| `SecureConfig.java` | 分片密钥、证书绑定、endpoint 读取 |
| `SecureLinkV2.java` | secv2 握手与业务 act 调用 |
| `SecCrypto.java` | HMAC-SHA256-CTR → RC4 → Base64 |
| `ShardLoader.java` / `ShardMeta.java` | 6 分片乱序重组（EPOCH=1, N=6, ORDER=[3,0,5,2,4,1]） |
| `BackendIni.java` | `act=ini` 取 `app_json` / `app_jsonb` / `app_jsonc` |
| `SecConfigInject.java` | Room 库 `tv` 的 Config 表与 `config_0/1` 偏好注入，多仓展开历史线路 |
| `SecProxy.java` / `TvAuthFilter.java` | 127.0.0.1:9979 本地代理与 tvAuth 三态 |
| `MemberCenter.java` | 个人中心后台会员通道 |
| `SettingSections.java` | 设置页五板块 + 四卡入口网格 + 参数设定新窗口 + 去自定义输入 |
| `SecLog.java` | 日志 |

## 编译

`build_tv.py` 自动识别两种布局：交付目录（脚本旁 `tvsec/`）与本仓库（`tv/src/tvsec/`）；
签名 PEM 优先取 `tv/build-inputs/keystore/`。所有工具路径可用 `QQBOX_*` 环境变量覆盖
（`QQBOX_BIN` / `QQBOX_PY` / `QQBOX_PY_CRYPTO` / `QQBOX_KEYSTORE` / `QQBOX_TVSEC` /
`QQBOX_UNSIGNED` / `QQBOX_OUT`），不依赖本机绝对路径。

**外部前置输入**：`CatTV-TV-ARM32-v84-unsigned.apk`（二进制基线包，`.gitignore` 排除 `*.apk`），
生成方式见 `build-inputs/BASELINE.md`，或直接复用交付目录中的同名文件。

```
python tools/build_tv.py        # 在仓库根执行；QQBOX_UNSIGNED 指向 unsigned 基线包
```

流水线：javac → d8 → dex_unfinal（清 ACC_FINAL）→ 注入 dex/6 分片/AXML →
zipalign → key_prep（PEM→PKCS#8）→ apksigner 签 v1/v2/v3 → verify / verify_shards。

重签证书必须是 `release.key.pem` / `release.cert.pem`，签名 DER SHA256 等于后台 `sig_digest`。
2026-12-21 从纯仓库源码重建产出 MD5 `eb367c8b3ac599d3d3c927484a405cd7`，与交付成品一致。

## 设置界面（本次改版）

- 布局参考图：左侧个人中心大卡（36%%）完整不动 + 右侧 2×2 四卡（64%%）。
- 四卡依次放订阅管理 / 播放设置 / 个性设置 / 关于软件，**框内只有板块入口，不显示参数条目**。
- 点入口或标题条 → `SectionWindow` 全屏窗口显示该板块原有条目行；关闭时 detach 回暂存，可反复进入。
- 五板块名称固定：个人中心 / 订阅管理 / 播放设置 / 个性设置 / 关于软件，不带序号。
- 只重组 View 树，不改 dex 字节码、AXML、PHP；名称与点击行为保持上游，标题不追加后缀。
- `vodUrl`/`liveUrl`/`wallUrl` 隐藏，点播/直播/壁纸整行去点击与焦点，右侧图标保留。
- 真机日志 `rebuilt 5 sections, rows=18, input_disabled=3, member_rows=4, layout=card-entry, windows=4, parked_rows=18`。

## 验证

```
python tv/tools/test_domain.py --endpoint http://fixbox.tmde.top
python tv/tools/entry_verify.py
```
""")

put("mobile/README.md", """# 手机版二开源码

`AVBox/`：AVBox `1.3.0-secv2`（versionCode 39），上游 `https://github.com/XiaochangXu/AVBox`。
源码来自本地交付包 `AVBox_1.3.0-secv2_source.zip`（1036 条目），`源码包清单.json` 记录逐文件 SHA256。

## 还原二进制资产

仓库把 1007 个文本源码直接入库，29 个二进制资产（`.so`/`.jar`/`.aar`/`.db`/`.jpg`/`.png` 等，
共约 18.8 MB）按 1 MiB 切卷存为 `assets-binary/part-XX.b64`，manifest 记录每个文件的分卷偏移与 SHA256：

```
python mobile/restore_assets.py
```

还原后 `AVBox/` 与原始 `AVBox_1.3.0-secv2_source.zip` 解压结果逐字节一致，
可直接用 Android Studio 打开。gradle 工程为 Kotlin DSL，包名 `com.github.avbox.osc`。

## 二开对接能力（新增文件）

- `app/src/main/java/com/github/avbox/osc/api/SecureConfig.kt`、`SecureLinkV2.kt`、`ShardMeta.kt`：分片加密通道与 secv2 握手。
- `AdminBootstrap.kt`、`AdminConfigClient.kt`、`BackConfig.kt`、`BackendLiveSource.kt`、`BackendUser.kt`、`RepoAccess.kt`、`RepoConfig.kt`、`UserSession.kt`、`ConfigApplier.kt`：后台配置、会员与线路接入。
- `ui/SecureGate.kt`、`ui/page/BackendManagedScreen.kt`：后台托管态界面。
- `app/src/main/assets/sec/a/n0.dat`、`app/src/main/res/raw/sec_n2.dat`：分片载体。

## 与上游的差异

上游 %d 文件 / 本地 %d 文件：SAME %d / MODIFIED %d / ADDED %d / REMOVED %d。
差异过大，禁止直接 merge；移植流程见 `docs/上游更新移植流程.md` 与 `rules/二开差异与修改规则.md`。
""" % (st["upstream_files"], st["local_files"], st["same"], st["modified"],
       st["added"], st["removed"]))

put("rules/前后端对接规则.md", """# 前后端对接规则（移植时必须保持）

## 硬约束

1. **后端 PHP 源码零改动**。手机端已完美对接，任何后端改动会破坏现有手机端。
2. **APK 内不落域名明文**。接口地址由运行时 secv2 `act=ini` 的 `app_json` / `app_jsonb` / `app_jsonc` 下发。
3. **重签证书固定**：`release.key.pem` / `release.cert.pem`，签名 DER SHA256
   `4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded`（等于后台 `sig_digest`）。
4. **TV 绑定时序**：原生在 `App.onCreate` 后约 160ms 把 Config 读进内存单例，绑定必须在
   `SecApplication.attachBaseContext` 阶段完成（子线程跑网络 + join）。

## secv2 协议

- `api.php` 只接受 `v=2`；请求字段 `p / sig / n / ts / bid / v / act / app / sid`。
- REQ 签名 `HMAC-SHA256('REQ'||p||n||ts||bid, master_eff)`。
- RESP 签名 `HMAC-SHA256('RESP'||payload||t||n, verify)`。
- 加密链 HMAC-SHA256-CTR → RC4 → Base64；CTR 计数用 `pack('J', c)` 大端 uint64。
- `sid` 是自校验 HMAC，无数据库表。
- 分片：`EPOCH=1`、`N=6`、`ORDER=[3,0,5,2,4,1]`；
  `salt=SHA256(certDER)`、`shardKey=HMAC(salt,'SHARD'||epoch_be32)`、`master_eff=HMAC(master,'BIND'||salt)`。

## 后台下发

| 字段 | 用途 | TV 端处理 |
|---|---|---|
| `app_json` | 点播/直播实际接口 | 写 Room `Config` type=0/1 与 `config_0`/`config_1` 偏好 |
| `app_jsonb` | 备用接口 | 同上 |
| `app_jsonc` | 多仓地址 | 展开为历史线路项，**不能**直接写成 Config 记录（VodConfig 展开会替换当前配置） |

## 会员链路

- act：`user_logon` / `user_reg` / `get_vip` / `get_info`。
- 参数：`app`、`account`、`password`、`markcode`(= `certDigest()`)。
- `sl_out_v2` 对非 200 只回 `request rejected`，按 `include/lang/lang_msg.php` 的 code 表还原中文。
- 只有后台登录成功才同步本地 `TvAuthFilter` 权限态，避免 113 时误开 VIP 线路。

## 端口与代理

- TV 本地代理 `127.0.0.1:9978`/`9979` 段：`/api.json`、`/login?u=&p=`、`/logout`、`/status`。
- tvAuth 三态（匿名 / zhangsan / lisi）决定线路可见性；错密码必须 401/403。

## 验收命令

```
python tv/tools/secv2_probe.py
python tv/tools/verify_shards.py --apk <apk> --cert <release.cert.pem>
python tv/tools/test_domain.py --endpoint http://fixbox.tmde.top
python tools/check_rules.py
```
""")

put("docs/上游更新移植流程.md", """# 上游更新移植流程

因为二开源码与上游差异过大（SAME %d / MODIFIED %d / ADDED %d / REMOVED %d），
**禁止**把上游分支直接 merge 到 QQbox。所有上游更新按下面的规则驱动流程处理。

## 1 拉取更新事项

```
python tools/upstream_port.py ^
  --tv-upstream ../_tvsrc_tv-v66 ^
  --mobile-upstream ../_upstream_avbox ^
  --rules rules/upstream_diff_rules.json ^
  --baseline rules/upstream_baseline.json ^
  --out docs --check-remote
```

工具做四件事：
1. 用 `git log baseline..HEAD --name-status` 取上游更新事项（commit + 变更文件）；
2. `git ls-remote` 比对远端 HEAD，判断本地克隆是否落后；
3. 每个变更文件与 %d 条规则的 `paths` 匹配（精确 / 后缀 / glob / 包含）；
4. 输出 `docs/上游更新移植报告.md` 与 `docs/upstream_port_result.json`，含逐项处置与 replay 命令。

有上游新提交时，用 `--fetch` 快进双端克隆，再用 `--apply-safe` 把判定为 SAFE 的
手机版改动合入 `mobile/AVBox/`（四态对接钩子路径一律跳过并记入
`docs/上游迭代执行结果.json`）：

```
python tools/upstream_port.py ... --fetch --apply-safe --out docs
python ../_analysis/gen_rules.py   # 上游 HEAD 前进后重算基线与差异规则
```

## 2 按处置口径处理

| 口径 | 含义 | 动作 |
|---|---|---|
| `SAFE` | 上游改动不触碰二开点 | 可直接吸收进本地源码 |
| `REVIEW` | 落在二开源码区 | 用「上游基线 / 二开本地 / 上游新版」三方 diff，保留对接钩子后手工合入 |
| `PORT` | 命中对接规则 | 重放 `replay`，重编译 / 重签 / 重验 |

## 3 双端落地

TV 端（不改上游源码，重放 APK 注入规则）：

```
python tools/upstream_port.py ... --apply --build-tv tv/tools/build_tv.py
python tv/tools/build_tv.py
python tv/tools/test_domain.py --endpoint http://fixbox.tmde.top
python tv/tools/entry_verify.py
```

手机版（源码工程，按 MB-001~006 工单处理）：

- 保留 `added_files` 全部 %d 个二开新增文件；
- `modified_files` 的 %d 个文件三方 diff，不整文件替换；
- `removed_files` 的 %d 个裁剪路径，上游新增时先判冲突；
- 核对 `app/build.gradle.kts` 的 `1.3.0-secv2` / versionCode 39 与 Manifest；
- 重出母版后由后台 `apkgen` 出包（后端 PHP 仍零改动）。

## 4 自检与同步

```
python tools/check_rules.py
python tools/sync_github.py --root . --repo QQbox
```

`check_rules.py` 校验 %d 条规则字段、上游地址、差异四态自洽、二开新增/修改文件的入仓覆盖率、
TV 注入层 14 个 Java 与证书绑定值。全部 PASS 才允许同步。

## 5 自动化

`.github/workflows/upstream-watch.yml` 每周一 09:00（UTC 01:00）与手动触发时运行
`check_rules.py` + `upstream_port.py`，把移植报告作为 artifact 上传，提醒按工单处理，
不自动 merge 上游。
""" % (st["same"], st["modified"], st["added"], st["removed"],
       len(R["rules"]), st["added"], st["modified"], st["removed"], len(R["rules"])))

put("docs/QQbox-交付说明.md", """# QQbox 仓库交付说明（2026-12-14）

## 本轮完成

1. TV 设置界面四卡入口窗口化：左侧个人中心大卡不动，右侧 2×2 四卡只放板块入口，
   点击后在独立窗口显示该板块参数条目；四框内不显示任何条目内容。
2. 手机版源码与本次改完的 TV 端源码全部同步到 `https://github.com/xiaochongzige/QQbox`。
3. 按用户指定的两个上游（`XiaochangXu/AVBox`、`cx342662/CatTV`）再次校验差异规则，
   新增 TV-013 设置窗口规则；`upstream_port.py --fetch --apply-safe` 支持上游更新时双端迭代。

## 真实差异

| 项 | 值 |
|---|---|
| 手机版上游 | `XiaochangXu/AVBox` main `%s` (2026-12-05, first commit) |
| TV 版上游 | `cx342662/CatTV` tv-v66 `%s` / main `f856b763` |
| 上游 / 本地文件 | %d / %d |
| SAME / MODIFIED / ADDED / REMOVED | %d / %d / %d / %d |
| 规则条数 | %d（TV 13 / Mobile 6 / Both 5） |

## 真机抽验（emulator-5554）

- 设置页首页只有 5 个板块名 + 4 个「点击进入设置」+ 个人中心 4 行；`CONTENT_LEAK_IN_CARDS` 为空。
- 四个入口窗口逐一打开：订阅管理 3 行、播放设置 3 行、个性设置 11 行、关于软件版本行，
  无跨板块内容、无 `EditText`，BACK 返回后条目全部隐藏；无 FATAL / WindowLeaked。
- 卡片标题 bounds：订阅管理 [751,276][1249,368]、播放设置 [1313,276][1812,368]、
  个性设置 [751,600][1249,692]、关于软件 [1313,600][1812,692]，符合右侧 2×2。
- 日志 `rebuilt 5 sections, rows=18, input_disabled=3, member_rows=4, layout=card-entry, windows=4, parked_rows=18`。

## 产物

- `交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk`（%d B, MD5 `%s`）
- `交付/AVBox-CatTV对接梳理-v0.1/TV端APK-源码.zip` + `源码清单.json`（覆盖式重打）
- 本仓库：`https://github.com/xiaochongzige/QQbox`
""" % (B["upstreams"]["mobile"]["baseline_commit"][:12],
       B["upstreams"]["tv"]["baseline_commit"][:12],
       st["upstream_files"], st["local_files"], st["same"], st["modified"],
       st["added"], st["removed"], len(R["rules"]), APK_BYTES, APK_MD5))

put(".gitignore", """.gradle/
.idea/
build/
__pycache__/
*.pyc
*.apk
*.idsig
*.jks
*.pk8
local.properties
""")

put(".github/workflows/upstream-watch.yml", """name: upstream-watch
on:
  schedule:
    - cron: '0 1 * * 1'
  workflow_dispatch:

jobs:
  watch:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-python@v5
        with:
          python-version: '3.13'
      - name: 规则自检
        run: python tools/check_rules.py --json docs/规则自检.json
      - name: 上游更新事项与移植工单
        run: |
          git clone --depth 50 https://github.com/XiaochangXu/AVBox.git /tmp/avbox-upstream
          git clone --depth 50 --branch tv-v66 https://github.com/cx342662/CatTV.git /tmp/cattv-upstream
          python tools/upstream_port.py \
            --tv-upstream /tmp/cattv-upstream \
            --mobile-upstream /tmp/avbox-upstream \
            --out docs --check-remote
      - uses: actions/upload-artifact@v4
        with:
          name: upstream-port-report
          path: |
            docs/上游更新移植报告.md
            docs/upstream_port_result.json
            docs/规则自检.json
""")

print("docs generated")
for p in ["README.md", "tv/README.md", "mobile/README.md", "rules/前后端对接规则.md",
          "docs/上游更新移植流程.md", "docs/QQbox-交付说明.md",
          ".github/workflows/upstream-watch.yml"]:
    print(" ", p, os.path.getsize(os.path.join(Q, p.replace("/", os.sep))))
