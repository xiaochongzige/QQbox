# 后台「生成 APK」新增 TV 端功能 · 交付说明

站点：`http://fixbox.tmde.top`（`/www/wwwroot/fixbox.tmde.top`）
后台入口：`admin/?app_apkgen` → 应用 / 生成APK
本版时间：2026-12-14

## 一、需求与改动范围

原后台「生成 APK」只有手机端一份母包 `secv2_master_avbox.apk`。本版加入「TV版」「手机版」两个生成端按钮，TV 端以 `CatTV-TV-ARM32-v84-secv2.apk` 为母版。

改动只落在 `extend/adm/app/apkgen/` 与 `extend/adm/app/{api,view}/apkgen.php` 共 5 个 PHP 文件，**其余后端 PHP、接口、手机端已对接逻辑零改动**；新增服务器文件仅 `data/base/*_tv.apk`（母版）、`data/jobs/*`（异步任务日志）、`data/out/*`（成品）。

| 文件 | 改动 |
|---|---|
| `apkgen/Store.php` | `flavorOf()` 按文件名识别端；`bases($flavor)` 分流；`saveBase()` 上传时打 `_tv` 标记 |
| `apkgen/ApkGen.php` | `validate()` 接收 flavor 白名单；`resolveBase()` 只在同端母包里选；去重签名纳入 flavor；记录落 flavor；health 增加端计数与环境诊断 |
| `api/apkgen.php` | meta 返回各端母包数；upload/build 接收 flavor；download 文件名 TV 用 `CatTV_TV_*`；新增 `async` / `status` 两个接口 |
| `view/apkgen.php` | 顶部「TV版 / 手机版」两个功能按钮；母包下拉按端过滤；构建/上传带端；记录表加「端」列；异步轮询结果 |
| `apkgen/build_cli.php` | 新增 `--flavor mobile\|tv`，CLI 与界面共用同一 ApkGen |

## 二、关键技术点

1. **TV 母版兼容原 secv2 全链路**
   `inspectBase()` 要求的 4 个分片载体、`res/` 原始资源（TV 为 `res/IT.dat`，334 B，魔数 `A7 5C`）、ShardDex 分片 dex（TV 为 `classes10.dex`，2648 B，与 `sec/shard_dex_template.dex` 等长）全部具备。因此 `SecVault` 66 分片、`SecDex` 等长补丁、`V2Signer` v2 重签、`readbackSecv2` 回读验收、构建密钥注册都不需要为 TV 另写实现。

2. **端分流**
   文件名含 `_tv.apk` 或以 `tv_` 开头归 TV 版，其余归手机版；界面上传时按当前生成端自动打标记。`resolveBase()` 只在同端母包里选最新一份，TV 版不会误用手机版母包；显式 `base_abs` 仍由管理员自行指定。

3. **异步出包（修复原功能大包 502）**
   40MB 级母包纯 PHP 出包约 126s，撞 PHP-FPM `request_terminate_timeout`（约 100s）后 nginx 返回 502，记录卡在 `building`。`app_apkgen_async` 用 `exec` 拉起独立 CLI 进程跑 `build_cli.php --flavor ...`，HTTP 立即返回 job；`app_apkgen_status` 轮询 `data/jobs/<job>.log` 最后一行 JSON。CLI 进程不受 FPM 请求超时约束，两端大包都走这条路。
   服务器诊断：`php 7.4.33`、`memory_limit 512M`、`max_execution_time 300`、`fastcgi_finish_request=true`、`exec` 可用、CLI PHP `/usr/bin/php`。

4. **ajax act 只能 3 段**
   `admin/ajax.php` 用 `explode('_', $act)` 分发，只接受 2 或 3 段；`app_apkgen_build_async`（4 段）会回「错误的操作接口」。故新接口定名 `app_apkgen_async` / `app_apkgen_status`。

5. **部署通道**
   后台自带 `web_downfile`（curl 拉远程 URL 写入 `extend/adm/` 指定目录）足够，未使用 SSH 与宝塔面板。文件源为 QQbox 的 `tv/backend-apkgen-patch/{new,orig}/`，用**固定 commit SHA** 的 raw 路径（`/main/` 有 CDN 缓存，会拉到上一版）。脚本 `backend-apkgen-patch/tools/deploy_backend_patch.py` 幂等，每写一个文件即调 `app_apkgen_meta` 验证；`--rollback` 用 orig/ 回滚。查最新 commit SHA 用匿名 API，需要更高配额时设环境变量 `GITHUB_PAT`，脚本不落任何明文 token。

## 三、服务器实测结果

- 母包列表（v1.7 更新）：`9f89af27c326_secv2_master_cattv_tv.apk`（36,574,381 B, flavor=tv，**修复版现行母版**，sha256 `9f89af27c32626383939e90640ab093ee4408012ca2c43089d4320fa0fe12888`）、`5ea04b136dc3_secv2_master_cattv_tv.apk`（旧 TV 母版，保留可回滚）、`secv2_master_avbox.apk`（42,689,795 B, flavor=mobile），`flavor_counts = {mobile:1, tv:2}`。`bases('tv')` 按 mtime 降序，新母版排第一为默认。
- 页面 `admin/?app_apkgen` 含 `data-flavor="tv"` / `data-flavor="mobile"` 两个按钮，JS 走 `async` + `status` 轮询。
- TV 版异步出包（endpoint `http://fixbox.tmde.top`, appid 10000）：
  - 耗时 126.5s，记录 id=4，`status=ok`
  - 成品 36,574,275 B，SHA256 `c52c723ccde18d11a0b64b938c9489af748df0d6a110e8c749a9b608525dec05`
  - `build_id=17ae976093e32d8d3831a8da`，`sig_digest`/`cert_sha256` = `4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded`
  - 66 片 / 6 载体 6/6，`dex_patched=true`，`pt_hits=0`，`v2_verified=true`
  - 下载 `app_apkgen_download&id=4` → `CatTV_TV_avbox_4.apk`，36,574,275 B
- 同步出包 `app_apkgen_build` 保留作兼容入口；界面两端均已改走异步。
- **v1.7 修复版母版出包**（`base_path=9f89af27c326_secv2_master_cattv_tv.apk`）：耗时 143s，记录 id=7，`status=ok`，成品 36,574,272 B，SHA256 `0bef3ea835828733ec3250705ec733bde81d6749637437f44cebf696d67674f4`，66 片 / 6 载体 6/6、`dex_patched=true`、`pt_hits=0`、`v2_verified=true`，下载 `CatTV_TV_avbox_7.apk`。
  该包已下载安装到真机复验：detected→rebuilt 37ms、首帧显示前已隐藏、5/5 板块名、EditText=0、无 URL 泄漏、无 FATAL，见 `evidence/后台生成TV端APK-首帧抽验.json` 与 `设置页首帧闪屏-排查与修复.md`。

## 四、使用

1. 后台 → 应用 → 生成APK，顶部点「TV版」或「手机版」。
2. 选应用带出 APPID/APPKEY，endpoint 填目标后台域名。
3. 点「生成 TV版 APK / 生成手机版 APK」；页面自动轮询，完成后显示构建 ID、证书摘要、分片/明文/签名验收与下载按钮。
4. 「生成记录」可看每条的端类型；「说明 / 环境」可看两端母包数与 CLI 环境。

## 五、回滚

```
C:\Users\Administrator\.workbuddy\binaries\python\versions\3.13.12\python.exe ^
  C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02\_analysis\deploy_backend_patch.py --rollback
```
回滚只覆盖这 5 个 PHP 文件，母版与成品不受影响。
