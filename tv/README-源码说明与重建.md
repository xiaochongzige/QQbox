# CatTV TV 端 APK 源码与重建说明

本包是 `CatTV-TV-ARM32-v84-secv2.apk` 的完整源码集合：本次对接新增/修改的
全部 Java 源码、全套构建与验证脚本、重建所必需的输入资源、上游参考源码、
方案与编译/验收证据。每次 APK 修改后重跑 `tools/pack_tv_source.py` 重新生成同名包，
包名固定，始终对应当前交付目录下的成品 APK。

## 当前成品 APK 事实

    path     交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk
    bytes          36574381
    md5            eb367c8b3ac599d3d3c927484a405cd7
    sha256         9f89af27c32626383939e90640ab093ee4408012ca2c43089d4320fa0fe12888
    entries        1682
    signer_sha256  4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded
    version        1.7 / 源码完整性复查 + 双端 APK 打包

## 目录树与文件职责

| 路径 | 职责 |
|---|---|
| `src/tvsec/*.java` | 注入层（14 个）：`SecApplication` 挂载点、`SecBootstrap` 启动编排、`BackendIni` 后台 ini 取接口、`SecureConfig` 分片/证书绑定、`SecureLinkV2` secv2 握手与业务请求、`SecCrypto` HMAC-CTR/RC4/Base64、`ShardLoader`/`ShardMeta` 分片重组、`SecConfigInject` Room Config 与偏好注入、`TvAuthFilter` 权限过滤、`SecProxy` 本地代理、`SecLog` 日志、`SettingSections` 设置页五板块重组与去自定义输入、`MemberCenter` 后台会员通道 |
| `tools/build_tv.py` | 一键编译流水线（10 步），产出最终 APK 与 `build_report.json` |
| `tools/tv_patch.py` | 从手机端 donor 抽 6 个分片载体注入 TV APK、剥离旧签名，产出 unsigned 基线包 |
| `tools/dex_unfinal.py` | 清 `com.fongmi.android.tv.App` 生命周期方法 `ACC_FINAL` 并重算 dex SHA1/checksum |
| `tools/key_prep.py` | PEM 私钥转 PKCS#8 DER `.pk8`，证书转 DER |
| `tools/axml_app.py` | 二进制 AXML 里改 `<application android:name>` |
| `tools/verify_shards.py` | 6/6 载体解密，对账 11 条明文与后台 build |
| `tools/secv2_probe.py` | secv2 握手 / `ini` / `get_info` 探测 |
| `tools/test_domain.py` | 域名对接一键自检（分片、握手、门禁、代理、ini 真实接口、后台会员链路） |
| `tools/final_verify.py` / `login_verify.py` | 设置界面五板块与去输入框抽验、个人中心注册登录会员闭环抽验 |
| `tools/entry_verify.py` | 四卡入口窗口化抽验：框内无参数条目、四窗口逐一开关、BACK 返回不泄露 |
| `tools/v15_verify.py` | 四卡对齐 / 只显示板块名 / 整卡点击范围 / 四窗口内容抽验（TV 端 tap 落焦点 + OK 键触发） |
| `tools/v15_player_scroll.py` | 播放设置窗口滚动到底：9 项播放参数全可见、弹幕设置与聚合搜索同级、无「播放参数」二级入口 |
| `tools/v17_flash_verify.py` | 首帧闪屏修复抽验：detected/Displayed/rebuilt 时序、五板块结构、EditText/URL 泄漏、播放设置宿主注入时序 |
| `tools/build_manifest.py` | 交付清单与版本矩阵生成 |
| `tools/pack_tv_source.py` | 本源码包生成器（幂等） |
| `tools/*.py`（其余） | 反汇编取证、证书绑定校验、后台联调抽验等分析脚本 |
| `build-inputs/keystore/` | `release.key.pem` / `release.cert.pem`，与后台 `sig_digest` 绑定，重签必需 |
| `build-inputs/carriers/` | 6 个 secv2 分片载体，直接从当前 APK 抽出 |
| `build-inputs/BASELINE.md` | 原始基线 APK 路径、哈希、unsigned 包生成命令 |
| `upstream-reference/` | CatTV 仓库 TV 分支关键 Kotlin 源码（参数分析参考，非编译输入） |
| `backend-apkgen-patch/` | 后台「生成 APK」双端补丁：`new/`（5 个 PHP 现行源码）、`orig/`（改前原样，可回滚）、`patch.diff`（完整差异）、`tools/`（部署、母版上传、双端异步出包验证脚本） |
| `docs/` | 方案、编译过程报告、验收报告、版本矩阵、后台交付说明、真机抽验 JSON 与 logcat 摘录 |
| `源码清单.json` | 包内每个文件的 SHA256、大小，及对应 APK/构建报告哈希 |

包内文件：

    README-源码说明与重建.md
    backend-apkgen-patch/new/api/apkgen.php
    backend-apkgen-patch/new/apkgen/ApkGen.php
    backend-apkgen-patch/new/apkgen/Store.php
    backend-apkgen-patch/new/apkgen/build_cli.php
    backend-apkgen-patch/new/view/apkgen.php
    backend-apkgen-patch/orig/api/apkgen.php
    backend-apkgen-patch/orig/apkgen/ApkGen.php
    backend-apkgen-patch/orig/apkgen/Store.php
    backend-apkgen-patch/orig/apkgen/build_cli.php
    backend-apkgen-patch/orig/view/apkgen.php
    backend-apkgen-patch/patch.diff
    backend-apkgen-patch/tools/be_probe.py
    backend-apkgen-patch/tools/deploy_backend_patch.py
    backend-apkgen-patch/tools/upload_tv_base.py
    backend-apkgen-patch/tools/verify_async_build.py
    backend-apkgen-patch/tools/verify_tv_build.py
    build-inputs/BASELINE.md
    build-inputs/keystore/release.cert.pem
    build-inputs/keystore/release.key.pem
    docs/build_report.json
    docs/evidence/device_probe.json
    docs/evidence/logcat_backend_ini.txt
    docs/evidence/logcat_entry_final.txt
    docs/evidence/logcat_grid_final.txt
    docs/evidence/logcat_member_final.txt
    docs/evidence/logcat_sections_final.txt
    docs/evidence/logcat_v15_final.txt
    docs/evidence/个人中心会员链路-真机抽验.json
    docs/evidence/后台双端生成-服务器验收.json
    docs/evidence/后台生成TV端APK-首帧抽验.json
    docs/evidence/播放参数平铺-真机抽验.json
    docs/evidence/设置界面v15-真机抽验.json
    docs/evidence/设置界面入口窗口化-真机抽验.json
    docs/evidence/设置界面卡片网格-真机抽验.json
    docs/evidence/设置界面改版-真机抽验.json
    docs/evidence/设置页首帧闪屏修复-真机抽验.json
    docs/hash_baseline.json
    docs/manifest.json
    docs/test_domain_result.json
    docs/version_matrix.json
    docs/后台生成TV端APK-交付说明.md
    docs/对接方案-后端零改动.md
    docs/源码完整性复查-2026-12-21.md
    docs/源码快照-闪屏修复前/SettingSections.java
    docs/设置页首帧闪屏-排查与修复.md
    docs/验收报告.md
    src/tvsec/BackendIni.java
    src/tvsec/MemberCenter.java
    src/tvsec/SecApplication.java
    src/tvsec/SecBootstrap.java
    src/tvsec/SecConfigInject.java
    src/tvsec/SecCrypto.java
    src/tvsec/SecLog.java
    src/tvsec/SecProxy.java
    src/tvsec/SecureConfig.java
    src/tvsec/SecureLinkV2.java
    src/tvsec/SettingSections.java
    src/tvsec/ShardLoader.java
    src/tvsec/ShardMeta.java
    src/tvsec/TvAuthFilter.java
    tools/axml_app.py
    tools/build_manifest.py
    tools/build_qqbox.py
    tools/build_tv.py
    tools/capture_sections.py
    tools/cert_bind_check.py
    tools/dex_app_methods.py
    tools/dex_dbname.py
    tools/dex_unfinal.py
    tools/entry_verify.py
    tools/expand_sections.py
    tools/extract_src.py
    tools/final_probe.py
    tools/final_verify.py
    tools/gen_docs.py
    tools/gen_rules.py
    tools/grid_verify.py
    tools/grid_verify2.py
    tools/integration_probe.py
    tools/key_prep.py
    tools/login_verify.py
    tools/pack_tv_source.py
    tools/secv2_probe.py
    tools/test_domain.py
    tools/tv_patch.py
    tools/v15_player_scroll.py
    tools/v15_verify.py
    tools/v17_backend_apk_verify.py
    tools/v17_flash_verify.py
    tools/verify_async_build.py
    tools/verify_sections.py
    tools/verify_shards.py
    upstream-reference/app/src/main/java/com/github/avbox/osc/api/ConfigLoader.kt
    upstream-reference/app/src/main/java/com/github/avbox/osc/api/ConfigParser.kt
    upstream-reference/app/src/main/java/com/github/avbox/osc/bean/SourceDepot.kt
    upstream-reference/app/src/main/java/com/github/avbox/osc/player/thirdparty/RemoteTVBox.kt
    upstream-reference/app/src/main/java/com/github/avbox/osc/server/RemoteServer.kt
    upstream-reference/app/src/main/java/com/github/avbox/osc/util/AES.kt
    upstream-reference/app/src/main/java/com/github/avbox/osc/util/KVKeys.kt
    upstream-reference/app/src/main/java/com/github/avbox/osc/util/kv/KVKeySpec.kt
    upstream-reference/app/src/test/java/com/github/avbox/osc/api/ConfigParserTest.kt
    upstream-reference/app/src/test/java/com/github/avbox/osc/bean/SourceDepotTest.kt
    upstream-reference/app/src/test/java/com/github/avbox/osc/server/RemoteServerDnsTest.kt
    upstream-reference/app/src/test/java/com/github/avbox/osc/util/kv/KVKeySpecTest.kt

## 依赖清单与安装命令

    Python    3.13.12   C:/Users/Administrator/.workbuddy/binaries/python/versions/3.13.12/python.exe
    JDK       17        C:/Users/Administrator/.workbuddy/binaries/jdk/jdk-17/bin/java.exe / javac.exe
    Android build-tools 35.0.0
                        C:/Users/Administrator/.workbuddy/binaries/android-sdk/build-tools/35.0.0/
                        lib/d8.jar, lib/apksigner.jar, zipalign.exe
    android.jar        C:/Users/Administrator/.workbuddy/binaries/android-sdk/platforms/android-35/android.jar
    Python 包          cryptography（仅 key_prep.py 需要）

    "C:/Users/Administrator/.workbuddy/binaries/python/versions/3.13.12/python.exe" -m venv "C:/Users/Administrator/.workbuddy/binaries/python/envs/default"
    "C:/Users/Administrator/.workbuddy/binaries/python/envs/default/Scripts/python.exe" -m pip install cryptography

## 重建步骤

工作目录固定：

    cd "C:/Users/Administrator/WorkBuddy/2026-12-14-09-19-02/交付/AVBox-CatTV对接梳理-v0.1"

    :: 1 生成待签基线包（仅当原始 APK 或分片载体变化时执行）
    python tools/tv_patch.py --tv "E:/AVbox/前后端/CatTV-TV-ARM32-v84.apk" --donor "E:/AVbox/前后端/fixbox.tmde.top/extend/adm/app/apkgen/data/out/build_1.apk" --out CatTV-TV-ARM32-v84-unsigned.apk

    :: 2 一键编译 + 重签 + 验签 + 分片实证
    python build_tv.py

    :: 3 域名对接自检
    python test_domain.py --endpoint http://fixbox.tmde.top

    :: 4 刷新交付清单与验收门禁
    python build_manifest.py
    python "C:/Users/Administrator/.workbuddy/skills/ehszhu-delivery-acceptance/scripts/delivery_checklist.py" --manifest manifest.json --version-matrix version_matrix.json --require-dimensions executable,service,doc,data --title "AVBox×CatTV TV端对接交付验收" --out 验收报告.md

    :: 5 每次修改后重打源码包
    python pack_tv_source.py

上面 `python` 指 `C:/Users/Administrator/.workbuddy/binaries/python/versions/3.13.12/python.exe`。
`build_tv.py` 里的 `KEY`/`CERT` 默认指向后台 keystore 原路径；若只在离线机器重建，
把 `build-inputs/keystore/` 两个 pem 放到该路径，或改 `build_tv.py` 的 `KEYDIR` 常量。

## 验证方法（预期输出）

    python build_tv.py
      [1 javac] rc=0 ... [6c verify_shards] rc=0
      [BUILD OK] ...CatTV-TV-ARM32-v84-secv2.apk
      build_report.json 全部 steps 的 rc=0

    "C:/Users/Administrator/.workbuddy/binaries/jdk/jdk-17/bin/java.exe" -cp "C:/Users/Administrator/.workbuddy/binaries/android-sdk/build-tools/35.0.0/lib/apksigner.jar" com.android.apksigner.ApkSignerTool verify --print-certs CatTV-TV-ARM32-v84-secv2.apk
      Verifies / v2: true / v3: true
      Signer #1 certificate SHA-256: 4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded

    python verify_shards.py --apk CatTV-TV-ARM32-v84-secv2.apk --cert "E:/AVbox/前后端/fixbox.tmde.top/extend/adm/app/apkgen/data/keystore/release.cert.pem" --out verify_final_shards.json
      6/6 载体可解出 11 条明文，ep_http=http://fixbox.tmde.top

    "C:/Users/Administrator/.workbuddy/binaries/android-sdk/platform-tools/adb.exe" install -r CatTV-TV-ARM32-v84-secv2.apk
      Success；设置页点播/直播显示后台 ini.app_json，配置列表显示 ini.app_jsonc 展开的线路

后端 PHP 源码全程零改动；APK 内不落后台域名与接口地址明文，全部由运行时 secv2 `act=ini` 下发。
