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

**第 3 步起统一用 `mobile/release_mobile.py`，不要再写一次性出包脚本。**

```bash
# 1) 还原 29 个二进制资产（首次或清理过工作区后）
python mobile/restore_assets.py

# 2) 改源码后同步 SHA256 清单
python tools/sync_mobile_manifest.py          # 期望 VERIFY 1037/1037

# 3) 一条命令：编译 -> 骨架移植 -> 后台注入 -> 下载成品 -> 对齐重签 -> 清理旧母版
python mobile/release_mobile.py --build \
  --master <已注入的 secv2 母版 APK> \
  --name secv2_master_avbox_<版本>.apk \
  --out  ../交付/双端APK-<日期>/AVBox_<版本>.apk \
  --clean-old

# 4) 成品门禁复核（应 [VERIFY] PASS）
python mobile/apk_compat_fix.py --check-only --in ../交付/双端APK-<日期>/AVBox_<版本>.apk

# 5) 雷电模拟器验收
adb -s emulator-5554 install -r <成品 APK>
```

工具内部固定：`-x :app:checkReleaseAarMetadata`（依赖要求 compileSdk 37，与运行无关）、
`res/IT.dat` + 连续编号 `classes4.dex` 移植、后台直连绕过 502、
`flavor=mobile` + `endpoint=http://fixbox.tmde.top`、
末尾自动跑 `apk_compat_fix.py` 对齐 `resources.arsc` 并用后台持久证书重签。
已有合格 readybase 时用 `--ready-base <apk>` 跳过前两步；
`--no-compat-fix` 仅用于排障，产出的包在 Android 11+ 真机会报 `-124`。
完整参数、验收清单、回滚与坑见 `docs/变更说明与出包流程-2026-12-21.md`。

### 三个必须遵守的坑

1. **`res/raw/keep.xml` 不能删**：`shrinkResources=true` 会把只用
   `getIdentifier("sec_n2","raw")` 动态读取的 `sec_n2.dat` 当未引用资源裁掉，
   导致 `SecureConfig.init()` 读不到第 2 个分片载体、启动门禁失败。
2. **ShardDex 载体 dex 必须连续编号**：源码产物只有 `classes.dex`/`classes2.dex`/
   `classes3.dex`，移植的 ShardDex 必须是 `classes4.dex`。ART 只加载连续编号的
   dex，跳号（如 `classes90.dex`）不会被加载，反射 `ShardDex.value()` 失败，
   同样卡在启动门禁。`transplant_shard_skeleton.py` 已自动取紧邻编号。
3. **成品必须做 `resources.arsc` 4 字节对齐**：后台 `apkgen` 替换 6 个分片载体后
   不重跑 zipalign，条目整体平移，`targetSdk=36` 的包在 Android 11+ 会报
   `-124`（小米显示「该安装包与您的系统不兼容」）。雷电是 Android 9，验不出来。
   `release_mobile.py` 已把对齐 + 重签接在下载之后，见
   `docs/小米15安装兼容性修复-2026-12-21.md`。

### 直播闪退修复（2026-12-21）

现象：加载完接口后点底部「直播」，`LivePlayActivity.onResume` 里 SIGABRT，进程被杀。
tombstone（`_analysis/tombstone_09.txt`）关键栈：

```
Abort message: 'art_method.cc:116] Check failed: !ext.IsNull() '
#04 libart.so  art::ArtMethod::GetObsoleteDexCache()+478
#05 libart.so  art::interpreter::DoCall<false,false>+1497
#06 libart.so  MterpInvokeVirtualQuick+618
#08 /data/data/com.github.avbox.osc/files/csp/oat/x86_64/70f36d1f9a475c369817f6316e1bd7cd.vdex
    (com.github.catvod.spider.Init$1.onActivityResumed+130)
#57 base.vdex (com.github.avbox.osc.ui.LivePlayActivity.onResume)
```

链路：`SpiderLoader.loadJarAsync` -> `JarLoader.load` -> `invokeInit()` 反射调用动态 spider jar 的
`com.github.catvod.spider.Init.init(Context)`；该 Init 注册 `Init$1`（ActivityLifecycleCallbacks），
播放器页 `onResume` 时构造 `com.github.catvod.spider.DanmakuSearchButton` 注入弹幕白圈按钮。
宿主用同名占位类把注入变空操作（fix12），但 jar 的 vdex 已把该调用 quicken 为
`invoke-virtual-quick`，跨 dex 解析到宿主占位类的方法时 ART 走
`ArtMethod::GetObsoleteDexCache()` 并在 `CHECK(!ext.IsNull())` 处 abort。

修复：`JarLoader.kt` 增加 `JAR_LIFECYCLE_INIT_ENABLED=false`，出包路径不再触发 jar 的 Init，
因此 `Init$1` 不会被注册；`invokeProxy` / `injectProxyPort` / `getSpider` 等其余加载链不变，
fix12 的白圈屏蔽也继续生效。要排查 jar 自身初始化才把该常量置 true（不可用于出包）。

### 本次 UI 三项改动（2026-12-21）

- `SettingsPage.kt`：去掉顶部 `AppInfoHeaderCard`（logo + 版本），移除「仓库」项与
  「关于 / 访问 GitHub 仓库」组；`AboutSheet` 改为 `internal` 供「我的」页复用。
- `UserCenterPage.kt`：用户卡下方新增独立「仓库」卡片（`SINGLE`），菜单最下方新增
  「关于」「访问 GitHub 仓库」（`MIDDLE`/`LAST`），`官网`/`线路权限` 圆角改 `MIDDLE`。
- 后台 `flavor=mobile` 第 14 号出包，雷电模拟器实测：门禁通过、三项布局正确、
  仓库页线路列表正常拉取（后台 `http://fixbox.tmde.top`）。

配套工具：`mobile/release_mobile.py`（唯一出包入口）、`mobile/apk_compat_fix.py`（对齐重签 + 门禁）、
`mobile/clean_bases.py`（母版清理）、
`mobile/build_mobile.sh`（仅编译）、`mobile/transplant_shard_skeleton.py`（骨架移植）、
`tools/sync_mobile_manifest.py`。后台默认对接地址 `http://fixbox.tmde.top`。
