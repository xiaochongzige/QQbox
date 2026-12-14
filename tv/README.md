# TV 端二开源码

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

```
cd tv/tools
python build_tv.py
```

流水线：javac → d8 → dex_unfinal（清 ACC_FINAL）→ 注入 dex/6 分片/AXML →
zipalign → key_prep（PEM→PKCS#8）→ apksigner 签 v1/v2/v3 → verify / verify_shards。

重签证书必须是 `release.key.pem` / `release.cert.pem`，签名 DER SHA256 等于后台 `sig_digest`。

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
