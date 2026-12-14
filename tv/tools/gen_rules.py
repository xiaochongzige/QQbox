# -*- coding: utf-8 -*-
"""生成 QQbox 的上游基线、差异规则与人读规则文档（数据来自真实 diff）。"""
import os, zipfile, hashlib, json, subprocess, glob

W = r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02"
Q = os.path.join(W, "_QQbox")
D = os.path.join(W, "交付", "AVBox-CatTV对接梳理-v0.1")
U_MOBILE = os.path.join(W, "_upstream_avbox")   # 用户指定：https://github.com/XiaochangXu/AVBox
U_TV = os.path.join(W, "_tvsrc_tv-v66")         # 用户指定：https://github.com/cx342662/CatTV
Z = r"E:\AVbox\最新一套\AVBox_full_bundle_20261207_v4\frontend\AVBox_1.3.0-secv2_source.zip"
GIT = r"C:\Users\Administrator\.workbuddy\binaries\PortableGit\versions\1.2.0\cmd\git.exe"


def h(b):
    return hashlib.sha256(b.replace(b"\r\n", b"\n")).hexdigest()


def git(d, *a):
    p = subprocess.run([GIT, "-C", d] + list(a), capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    return (p.stdout or "").strip()


def main():
    os.makedirs(os.path.join(Q, "rules"), exist_ok=True)
    os.makedirs(os.path.join(Q, "tools"), exist_ok=True)
    os.makedirs(os.path.join(Q, "docs"), exist_ok=True)

    up = {}
    for r, ds, fs in os.walk(U_MOBILE):
        if ".git" in ds:
            ds.remove(".git")
        for f in fs:
            p = os.path.join(r, f)
            up[os.path.relpath(p, U_MOBILE).replace(os.sep, "/")] = h(open(p, "rb").read())
    z = zipfile.ZipFile(Z)
    lo = {i.filename[len("AVBox/"):]: h(z.read(i))
          for i in z.infolist() if not i.is_dir()}
    same = sorted(k for k in up if k in lo and up[k] == lo[k])
    mod = sorted(k for k in up if k in lo and up[k] != lo[k])
    add = sorted(k for k in lo if k not in up)
    rem = sorted(k for k in up if k not in lo)

    baseline = {
        "project": "QQbox",
        "generated": "2026-12-14",
        "upstreams": {
            "mobile": {
                "repo": "https://github.com/XiaochangXu/AVBox.git",
                "branch": "main",
                "baseline_commit": git(U_MOBILE, "rev-parse", "HEAD"),
                "baseline_date": git(U_MOBILE, "log", "-1", "--format=%ad", "--date=short"),
                "local_clone": "_upstream_avbox",
                "local_source": "mobile/AVBox (AVBox_1.3.0-secv2_source.zip)",
                "version": "1.3.0-secv2 (versionCode 39)",
                "notes": "用户指定的手机端上游；该仓库 main 为 first commit (2026-12-05)，1462 文件",
            },
            "tv": {
                "repo": "https://github.com/cx342662/CatTV.git",
                "branch": "main + tv-v66 / tv-source-preview / tv-arm32-preview-1 / tv-update-open-source",
                "baseline_commit": git(U_TV, "rev-parse", "HEAD"),
                "main_commit": "f856b7637dd2a21af3080ad5b90dbcfcf035406f",
                "baseline_date": git(U_TV, "log", "-1", "--format=%ad", "--date=short"),
                "local_clone": "_tvsrc_tv-v66, _tvsrc_tv-source-preview, _tvsrc_tv-arm32-preview-1",
                "local_artifact": "CatTV-TV-ARM32-v84.apk / 1.3.4-TV-v84",
                "note": "TV 端二开不落上游源码改动，全部以 APK 注入层实现",
            },
            "lineage": "手机版 README.md 声明的更上游血缘为 https://github.com/q215613905/TVBoxOS",
        },
        "diff_method": "逐文件 SHA256，比较前统一 CRLF→LF；上游 _upstream_avbox (XiaochangXu/AVBox main) 工作树排除 .git",
        "diff_stats": {
            "upstream_files": len(up), "local_files": len(lo),
            "same": len(same), "modified": len(mod),
            "added": len(add), "removed": len(rem),
        },
        "added_files": add, "modified_files": mod, "removed_files": rem,
        "tv_apk": {
            "bytes": os.path.getsize(os.path.join(D, "CatTV-TV-ARM32-v84-secv2.apk")),
            "signature_der_sha256": "4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded",
            "application": "tvsec.SecApplication",
            "injected_dex": "classes11.dex",
            "shard_carriers": ["assets/sec/a/n0.dat", "assets/fonts/n1.dat", "res/IT.dat",
                               "assets/lib/arm64-v8a/libn3.so", "assets/cache/n4.dex",
                               "classes10.dex"],
        },
    }
    with open(os.path.join(Q, "rules", "upstream_baseline.json"), "w", encoding="utf-8") as f:
        json.dump(baseline, f, ensure_ascii=False, indent=2)

    R = []
    def rule(rid, side, kind, paths, diff, why, action, replay, verify):
        R.append({"id": rid, "side": side, "kind": kind, "paths": paths,
                  "diff": diff, "docking_rule": why,
                  "on_upstream_change": action, "replay": replay, "verify": verify})

    rule("TV-001", "tv", "manifest", ["AndroidManifest.xml"],
         "application android:name 由 com.fongmi.android.tv.App 改为 tvsec.SecApplication",
         "注入层必须在 Application 最先阶段启动，才能在原生读取 Config 前完成绑定",
         "PORT", "tv/tools/axml_app.py + tv/tools/build_tv.py 重注入",
         "python tv/tools/verify_shards.py --apk <apk> --cert <release.cert.pem>")
    rule("TV-002", "tv", "dex-bytecode", ["classes*.dex"],
         "清除 com.fongmi.android.tv.App 的 onCreate/attachBaseContext ACC_FINAL 并回写 dex SHA1/adler32",
         "R8 把生命周期方法标为 final，子类覆盖会 LinkageError",
         "PORT", "tv/tools/dex_unfinal.py（build_tv.py 步骤 3a）",
         "python tv/tools/build_tv.py 输出 BUILD OK")
    rule("TV-003", "tv", "injected-dex", ["classes11.dex"],
         "新增 classes11.dex，包含 tvsec 下 14 个 Java 注入模块",
         "secv2 握手、分片重组、ini 取接口、Room 注入、代理、会员、设置页重组全部在此",
         "PORT", "javac → d8 → tv/tools/build_tv.py 步骤 1/2/3",
         "logcat 出现 SettingSections: rebuilt 5 sections / SecBootstrap: ready")
    rule("TV-004", "tv", "shard-carriers",
         ["assets/sec/a/n0.dat", "assets/fonts/n1.dat", "res/IT.dat",
          "assets/lib/arm64-v8a/libn3.so", "assets/cache/n4.dex", "classes10.dex"],
         "新增 6 个分片载体，EPOCH=1 N=6 ORDER=[3,0,5,2,4,1]",
         "对接信息不得在 APK 内落明文；shardKey=HMAC(SHA256(certDER),'SHARD'||epoch)",
         "PORT", "tv/tools/tv_patch.py + build_tv.py 步骤 3",
         "python tv/tools/verify_shards.py 解出 11 条对接信息")
    rule("TV-005", "tv", "signing", ["META-INF/RELEASE.RSA"],
         "重签为 release.key.pem / release.cert.pem，v1/v2/v3",
         "签名 DER SHA256 必须等于后台 sig_digest，否则 master_eff 派生失败",
         "PORT", "build_tv.py 步骤 5（key_prep.py 先转 PKCS#8）",
         "apksigner verify + cert_bind_check.py")
    rule("TV-006", "tv", "lifecycle", ["tv/src/tvsec/SecApplication.java",
                                      "tv/src/tvsec/SecBootstrap.java"],
         "attachBaseContext 启动 SecProxy 与 initEarly，onCreate 里 initAsync + SettingSections.install",
         "原生 App.onCreate 后约 160ms 把 Config 读进内存单例，绑定必须在此之前",
         "PORT", "改注入层后重跑 build_tv.py 全流程",
         "logcat 无 ECONNREFUSED / 配置取得失败")
    rule("TV-007", "tv", "backend-ini", ["tv/src/tvsec/BackendIni.java"],
         "运行时 secv2 act=ini 读取 app_json / app_jsonb / app_jsonc",
         "点播/直播接口与多仓地址全部由后台下发，APK 内不落域名明文",
         "PORT", "核对 act=ini 字段后重编译",
         "python tv/tools/test_domain.py --endpoint http://fixbox.tmde.top")
    rule("TV-008", "tv", "config-inject", ["tv/src/tvsec/SecConfigInject.java"],
         "写 Room 库 tv（无 .db 后缀）的 Config 表与 config_0/config_1 偏好；app_jsonc 展开为历史线路",
         "app_jsonc 不能直接写成 Config 记录，否则 VodConfig 展开会替换当前配置",
         "PORT", "核对 Room 表名与偏好键后重编译",
         "真机设置页两处显示 demo.json，多仓面板显示番茄线路")
    rule("TV-009", "tv", "runtime-ui", ["tv/src/tvsec/SettingSections.java"],
         "五板块（个人中心/订阅管理/播放设置/个性设置/关于软件）+ 左侧 36% 个人中心大卡 + 右侧 64% 2×2 入口卡 + 去自定义输入框",
         "只重组 View 树，不改 dex/AXML/PHP；名称与点击行为保持上游，标题不追加任何后缀；四个橙框内不显示参数条目",
         "PORT", "改注入层后重编译，跑 entry_verify.py",
         "logcat layout=card-entry, windows=4；UI 树无 EditText、无『后台下发』、CONTENT_LEAK_IN_CARDS 为空")
    rule("TV-013", "tv", "settings-window",
         ["tv/src/tvsec/SettingSections.java", "tv/src/tvsec/SecApplication.java"],
         "四卡只做入口，点击后由 SectionWindow 全屏 Dialog attach 该板块原有条目行；关闭时 detach 回暂存",
         "参数设定只在点开后的新窗口显示；复用原 View 对象保留监听/开关/焦点，Activity 销毁统一 dismiss",
         "PORT", "改注入层后重编译，跑 entry_verify.py 四窗口逐一开关",
         "logcat window opened/closed 四组、无 WindowLeaked；BACK 后设置页无条目泄露")
    rule("TV-010", "tv", "member", ["tv/src/tvsec/MemberCenter.java"],
         "个人中心走 user_logon / user_reg / get_vip / get_info，成功才同步 TvAuthFilter 权限态",
         "sl_out_v2 对非 200 只回 request rejected，按 lang_msg.php 的 code 表还原中文",
         "PORT", "核对后台 act 参数后重编译",
         "真机注册→登录→我的会员闭环")
    rule("TV-011", "tv", "proxy", ["tv/src/tvsec/SecProxy.java",
                                  "tv/src/tvsec/TvAuthFilter.java"],
         "127.0.0.1:9979 本地代理 /api.json /login /logout /status，tvAuth 三态过滤",
         "与后台会员态联动，匿名/zhangsan/lisi 线路可见性不同",
         "PORT", "改注入层后重编译",
         "test_domain.py 会员链路与错密码 403 判据")
    rule("TV-012", "tv", "secv2", ["tv/src/tvsec/SecureLinkV2.java",
                                  "tv/src/tvsec/SecCrypto.java", "tv/src/tvsec/SecureConfig.java",
                                  "tv/src/tvsec/ShardLoader.java", "tv/src/tvsec/ShardMeta.java"],
         "HMAC-SHA256-CTR → RC4 → Base64，REQ/RESP 双向签名，sid 自校验",
         "api.php 只接受 v=2；master_eff=HMAC(master,'BIND'||salt)，salt=SHA256(certDER)",
         "PORT", "算法改动必须三端同源重测",
         "python tv/tools/secv2_probe.py + test_domain.py")
    rule("MB-001", "mobile", "source-added", add,
         "相对上游 main 新增 %d 个文件（secv2/api/admin/ui 与分片载体）" % len(add),
         "新增文件是二开对接能力本体，上游更新不得覆盖或删除",
         "PORT", "上游有新版本时保留本清单全部文件并逐个比对接口签名",
         "python tools/check_rules.py --baseline rules/upstream_baseline.json")
    rule("MB-002", "mobile", "source-modified", mod,
         "相对上游 main 修改 %d 个文件（ApiConfig/AppBootstrap/MainActivity/播放器与 UI 等）" % len(mod),
         "这些文件含对接钩子；上游改同一文件时必须按三方 diff 手工移植，不能直接 merge",
         "REVIEW", "对每个上游变更文件生成三方 diff 工单，保留二开钩子后合入上游改动",
         "python tools/upstream_port.py --out docs/")
    rule("MB-003", "mobile", "source-removed", rem,
         "相对上游 main 移除 %d 个文件（多语言 README、cattv-release.yml、ic_launcher 等）" % len(rem),
         "移除属于二开品牌/构建裁剪，上游新增同类文件不应自动回填",
         "REVIEW", "上游新增这些路径时先判断是否与裁剪冲突",
         "python tools/check_rules.py")
    rule("MB-004", "mobile", "build-config",
         ["app/build.gradle.kts", "gradle.properties", "gradle/libs.versions.toml",
          "gradle/wrapper/gradle-wrapper.properties"],
         "versionName 1.3.0-secv2 / versionCode 39 / namespace 与 applicationId com.github.avbox.osc",
         "母版 APK 版本号与后台 apkgen 记录对应，不能随上游升级被覆盖",
         "REVIEW", "上游改构建脚本时逐项核对，不整文件替换",
         "python tools/check_rules.py")
    rule("MB-005", "mobile", "manifest", ["app/src/main/AndroidManifest.xml"],
         "Application/权限/组件声明按二开调整",
         "与分片载体位置、后台 apkgen 补丁位置绑定",
         "PORT", "上游改 Manifest 后按三方 diff 合并，再重出母版",
         "后台 apkgen 生成 APK 后证书校验通过")
    rule("MB-006", "mobile", "shard-carriers",
         ["app/src/main/assets/sec/a/n0.dat", "app/src/main/res/raw/sec_n2.dat"],
         "6 分片分散在 assets/res/伪装 dex/classes30.dex",
         "与 TV 端同一套密钥派生与乱序表，签名绑定 master_eff",
         "PORT", "重出母版后用后台 apkgen 重新出包",
         "python tv/tools/verify_shards.py 同源校验")
    rule("BE-001", "both", "backend-contract",
         ["extend/api/*.php", "include/secure_link.php", "api.php"],
         "后端 PHP 源码零改动",
         "手机端已完美对接，任何后端改动会破坏现有手机端",
         "PORT", "所有适配只在 TV APK 注入层与手机版源码侧完成",
         "git diff 后端目录为空；test_domain.py PASS")
    rule("BE-002", "both", "handshake", ["api.php", "include/secure_link.php"],
         "v=2，REQ=HMAC('REQ'||p||n||ts||bid, master_eff)，RESP=HMAC('RESP'||payload||t||n, verify)",
         "CTR 计数 pack('J', c) 大端 uint64；sid 自校验无数据库表",
         "PORT", "协议字段变动必须同时更新 TV 与手机版 secv2 实现",
         "python tv/tools/secv2_probe.py")
    rule("BE-003", "both", "ini-contract", ["extend/api/ini.php"],
         "act=ini 下发 app_json / app_jsonb / app_jsonc",
         "app_json 是点播/直播实际接口，app_jsonc 是多仓地址",
         "PORT", "后台字段变化后同步 BackendIni 与 SecConfigInject 的解析",
         "logcat BackendIni: ini app_json=... app_jsonc=...")
    rule("BE-004", "both", "member-contract",
         ["extend/api/user_logon.php", "extend/api/user_reg.php",
          "extend/api/get_vip.php", "extend/api/get_info.php"],
         "会员 act 参数 app / account / password / markcode",
         "markcode 用 certDigest；非 200 只回 request rejected，按 lang_msg.php 还原中文",
         "PORT", "后台会员参数变化时同步 MemberCenter / BackendUser",
         "真机个人中心注册登录闭环")
    rule("BE-005", "both", "cert-binding",
         ["extend/adm/app/apkgen/data/keystore/release.cert.pem",
          "extend/adm/app/apkgen/data/keystore/release.key.pem"],
         "重签证书 DER SHA256 = 4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded",
         "等于后台 sig_digest；换证书则分片解不出明文",
         "PORT", "证书不变；任何重签必须用同一对 PEM",
         "python tv/tools/cert_bind_check.py")

    with open(os.path.join(Q, "rules", "upstream_diff_rules.json"), "w", encoding="utf-8") as f:
        json.dump({"version": "1.1", "generated": "2026-12-14",
                   "actions": {
                       "SAFE": "上游改动不触碰二开点，可直接吸收进本地源码",
                       "REVIEW": "上游改动落在二开源码区，需三方 diff 后人工移植",
                       "PORT": "上游改动命中对接规则，必须重放规则并重编译/重验"},
                   "rules": R}, f, ensure_ascii=False, indent=2)

    # 人读规则文档
    tv_java = sorted(os.listdir(os.path.join(Q, "tv", "src", "tvsec")))
    lines = [
        "# 二开差异与修改规则（上游更新移植依据）", "",
        "生成日期 2026-12-14。差异基于逐文件 SHA256（比较前统一 CRLF→LF），上游工作树排除 `.git`。",
        "", "## 1 上游基线", "",
        "| 端 | 上游仓库 | 分支 | 基线 commit | 日期 | 本地产物 |",
        "|---|---|---|---|---|---|",
        "| 手机版 | `XiaochangXu/AVBox` | main | `%s` | %s | `AVBox 1.3.0-secv2` |" %
        (baseline["upstreams"]["mobile"]["baseline_commit"], baseline["upstreams"]["mobile"]["baseline_date"]),
        "| TV 版 | `cx342662/CatTV` | main + tv-* | `%s` | %s | `CatTV-TV-ARM32-v84.apk` / `1.3.4-TV-v84` |" %
        (baseline["upstreams"]["tv"]["baseline_commit"], baseline["upstreams"]["tv"]["baseline_date"]),
        "", "本地上游克隆：手机端 `_upstream_avbox`，TV 端 `_tvsrc_tv-v66` 等四个 TV 分支克隆。",
        "手机版二开源码 `README.md` 声明的更上游血缘为 `q215613905/TVBoxOS`。",
        "", "## 2 手机版真实差异统计", "",
        "**结论：差异过大，不能把上游直接 merge 进本仓库**。上游 %d 文件、二开 %d 文件，"
        "逐字节一致仅 %d 个，新增 %d、删除 %d、修改 %d。上游更新一律走第 5 节的规则驱动移植。" %
        (len(up), len(lo), len(same), len(add), len(rem), len(mod)), "",
        "| 状态 | 文件数 | 含义 |", "|---|---|---|",
        "| SAME | %d | 与上游 main 逐字节一致（归一化行尾后） |" % len(same),
        "| MODIFIED | %d | 含二开对接钩子，上游更新时需三方 diff |" % len(mod),
        "| ADDED | %d | 二开新增，对接能力本体 |" % len(add),
        "| REMOVED | %d | 二开裁剪（多语言 README / CI / 图标等） |" % len(rem),
        "", "合计上游 %d 文件、本地 %d 文件。完整四态清单在 `rules/upstream_baseline.json`。" %
        (len(up), len(lo)),
        "", "### 2.1 二开新增的关键文件（%d 个中的对接相关项）" % len(add), "",
    ]
    for k in add:
        if any(t in k for t in ["/api/", "/ui/", "/assets/sec", "/res/raw/sec"]):
            lines.append("- `%s`" % k)
    lines += ["", "### 2.2 修改幅度最大的对接钩子（%d 个修改文件）" % len(mod), ""]
    for k in mod:
        if any(t in k for t in ["/api/", "/ui/page/", "AndroidManifest", "build.gradle", "MainActivity", "gradle"]):
            lines.append("- `%s`" % k)
    lines += ["", "### 2.3 已裁剪文件（共 %d 个，上游新增同类路径需先判冲突）" % len(rem), "",
              "完整清单见 `rules/upstream_baseline.json` 的 `removed_files`，此处列出前 30 项：", ""]
    for k in rem[:30]:
        lines.append("- `%s`" % k)
    lines += [
        "", "## 3 TV 端差异：不改上游源码，改 APK 注入层", "",
        "TV 端二开与上游源码**不做源码级 merge**：所有改动落在最终 APK 上，由 `tv/tools/build_tv.py` 重放。",
        "", "| 改动点 | 规则 ID | 内容 |", "|---|---|---|",
        "| AndroidManifest | TV-001 | application `android:name` → `tvsec.SecApplication` |",
        "| 原 dex | TV-002 | 清 `App.onCreate/attachBaseContext` 的 ACC_FINAL，回写 SHA1/adler32 |",
        "| 新增 dex | TV-003 | `classes11.dex` = tvsec 14 个 Java |",
        "| 分片载体 | TV-004 | 6 个物理位置，EPOCH=1 N=6 ORDER=[3,0,5,2,4,1] |",
        "| 重签 | TV-005 | `release.key.pem`/`release.cert.pem`，v1/v2/v3 |",
        "", "### 3.1 tvsec 注入层（14 个 Java）", "",
    ]
    for j in tv_java:
        lines.append("- `tv/src/tvsec/%s`" % j)
    lines += [
        "", "### 3.2 设置界面改版（TV-009 / TV-013）", "",
        "- 五板块名称固定：个人中心 / 订阅管理 / 播放设置 / 个性设置 / 关于软件，名称不带序号。",
        "- 参考图布局：左侧个人中心大卡（36%）完整不动；右侧 2×2 四卡（64%）依次放订阅管理 / 播放设置 / 个性设置 / 关于软件。",
        "- 四个橙框内**只显示板块入口**（板块名 + 点击进入设置 + 标题条），不显示任何参数条目。",
        "- 点入口或标题条 → `SectionWindow` 全屏窗口显示该板块原有条目行；关闭时 detach 回暂存，可反复进入。",
        "- 只重组 View 树，不改 dex/AXML/PHP；名称与点击行为保持上游，标题不追加任何后缀。",
        "- `vodUrl`/`liveUrl`/`wallUrl` 隐藏，点播/直播/壁纸整行去点击与焦点，右侧历史/主页/刷新图标保留。",
        "- 真机日志：`rebuilt 5 sections, rows=18, input_disabled=3, member_rows=4, layout=card-entry, windows=4, parked_rows=18`。",
        "", "## 4 规则表", "",
        "`rules/upstream_diff_rules.json` 共 %d 条规则，字段：`id / side / kind / paths / diff / docking_rule / on_upstream_change / replay / verify`。" % len(R),
        "", "| ID | 端 | 命中路径 | 上游更新处置 |", "|---|---|---|---|",
    ]
    for r in R:
        p = r["paths"][0] if r["paths"] else "-"
        extra = " 等 %d 项" % len(r["paths"]) if len(r["paths"]) > 1 else ""
        lines.append("| %s | %s | `%s`%s | %s |" %
                     (r["id"], r["side"], p, extra, r["on_upstream_change"]))
    lines += [
        "", "## 5 上游更新时的执行顺序", "",
        "1. `python tools/upstream_port.py --tv-upstream <TV 克隆> --mobile-upstream <mobile 克隆> --out docs/ --fetch --apply-safe`",
        "   拉上游更新事项（commit + 变更文件），逐项匹配规则，生成 `上游更新移植报告.md` 与 `upstream_port_result.json`；",
        "   `--fetch` 快进双端克隆，`--apply-safe` 把 SAFE 项合入手机版源码并跳过全部对接钩子。",
        "2. 对 `REVIEW` 项按三方 diff 合入上游改动，**保留二开钩子**；对 `PORT` 项重放 replay 命令。",
        "3. TV 端：`python tv/tools/build_tv.py` → `test_domain.py` → `entry_verify.py` 真机抽验。",
        "4. 手机版：按 `MB-004/005/006` 重出母版，后台 apkgen 出包（后端 PHP 仍零改动）。",
        "5. `python tools/check_rules.py` 自检 → `python tools/sync_github.py` 同步到 QQbox。",
        "", "后端 PHP 源码始终零改动；所有适配在双端源码与 TV APK 注入层完成。", "",
    ]
    with open(os.path.join(Q, "rules", "二开差异与修改规则.md"), "w", encoding="utf-8") as f:
        f.write("\n".join(lines))

    print("rules", len(R), "diff", baseline["diff_stats"])
    print("baseline", baseline["upstreams"]["mobile"]["baseline_commit"],
          baseline["upstreams"]["tv"]["baseline_commit"])


if __name__ == "__main__":
    main()
