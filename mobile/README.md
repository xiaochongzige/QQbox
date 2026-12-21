# 手机版二开源码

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

上游 1462 文件 / 本地 1036 文件：SAME 99 / MODIFIED 34 / ADDED 903 / REMOVED 1329。
差异过大，禁止直接 merge；移植流程见 `docs/上游更新移植流程.md` 与 `rules/二开差异与修改规则.md`。

## 标准迭代流程（每次修改都从这里开始）

所有手机端改动**先改本目录源码**，再从源码编译母包、注入分片、安装雷电模拟器测试。
禁止直接改 APK、禁止从旧成品包做 dex 替换。

```bash
# 1) 还原 29 个二进制资产（首次或清理过工作区后）
python mobile/restore_assets.py

# 2) 改源码后同步 SHA256 清单
python tools/sync_mobile_manifest.py          # 期望 VERIFY 1037/1037

# 3) 从源码编译 release 母包
cd mobile/AVBox
JAVA_HOME="C:/Program Files/Eclipse Adoptium/jdk-21.0.13.10002-hotspot" \
  ./gradlew :app:assembleRelease -x :app:checkReleaseAarMetadata --no-daemon
# 产物：app/build/outputs/apk/release/AVBox_release.apk
# 说明：compileSdk/targetSdk=36 需 SDK platform-36 + build-tools 36.0.0；
#       AGP 9.5.1 的 checkReleaseAarMetadata 会因部分依赖要求 compileSdk 37 而报错，
#       该检查与实际运行无关，按上面 -x 跳过即可。

# 4) 移植 secv2 分片骨架（源码产物不含 ShardDex 占位 dex）
python mobile/transplant_shard_skeleton.py \
  --src   mobile/AVBox/app/build/outputs/apk/release/AVBox_release.apk \
  --master <1.3.0-secv2 母版 APK> \
  --out   mobile/AVBox/app/build/outputs/apk/release/AVBox_uimod_readybase.apk

# 5) 上传母包到后台 apkgen 注入真实分片并下载成品
#    用交付目录 _analysis/build_mobile_uimod.py（登录后台 -> upload -> async -> download）
#    flavor=mobile，endpoint=http://fixbox.tmde.top

# 6) 雷电模拟器测试
adb -s emulator-5554 install -r <成品 APK>
```

### 两个必须遵守的坑

1. **`res/raw/keep.xml` 不能删**：`shrinkResources=true` 会把只用
   `getIdentifier("sec_n2","raw")` 动态读取的 `sec_n2.dat` 当未引用资源裁掉，
   导致 `SecureConfig.init()` 读不到第 2 个分片载体、启动门禁失败。
2. **ShardDex 载体 dex 必须连续编号**：源码产物只有 `classes.dex`/`classes2.dex`/
   `classes3.dex`，移植的 ShardDex 必须是 `classes4.dex`。ART 只加载连续编号的
   dex，跳号（如 `classes90.dex`）不会被加载，反射 `ShardDex.value()` 失败，
   同样卡在启动门禁。`transplant_shard_skeleton.py` 已自动取紧邻编号。

### 本次 UI 三项改动（2026-12-21）

- `SettingsPage.kt`：去掉顶部 `AppInfoHeaderCard`（logo + 版本），移除「仓库」项与
  「关于 / 访问 GitHub 仓库」组；`AboutSheet` 改为 `internal` 供「我的」页复用。
- `UserCenterPage.kt`：用户卡下方新增独立「仓库」卡片（`SINGLE`），菜单最下方新增
  「关于」「访问 GitHub 仓库」（`MIDDLE`/`LAST`），`官网`/`线路权限` 圆角改 `MIDDLE`。
- 后台 `flavor=mobile` 第 14 号出包，雷电模拟器实测：门禁通过、三项布局正确、
  仓库页线路列表正常拉取（后台 `http://fixbox.tmde.top`）。

配套工具：`mobile/build_mobile.sh`（一键编译入口）、`mobile/transplant_shard_skeleton.py`、
`tools/sync_mobile_manifest.py`。后台默认对接地址 `http://fixbox.tmde.top`。
