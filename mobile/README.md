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
