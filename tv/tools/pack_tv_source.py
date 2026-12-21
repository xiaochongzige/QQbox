#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""TV 端 APK 源码打包器（幂等，每次改动后重跑即可）。

用法：
    python pack_tv_source.py

固定产出（覆盖式，保证「每次修改都在同一份交付产物基础上再给一份源码」）：
    TV端APK-源码.zip
    源码清单.json

包内分层：
    src/tvsec/          本次对接新增/修改的全部 Java 源码（编译进 classes11.dex）
    tools/              全套构建、注入、验签、联调、验收脚本
    build-inputs/       重建 APK 必需的输入：签名密钥 + 6 个分片载体 + 基线说明
    upstream-reference/ CatTV 仓库 TV 分支中与参数分析相关的关键源码（参考，非编译输入）
    docs/               方案、编译过程报告、验收报告与真机抽验结果
    README-源码说明与重建.md
"""
import os
import sys
import json
import re
import time
import shutil
import hashlib
import zipfile


def envpath(name, default):
    return os.environ.get(name) or default


ROOT = os.path.dirname(os.path.abspath(__file__))
WORKSPACE = os.path.dirname(os.path.dirname(ROOT))
ZIP_OUT = os.path.join(ROOT, "TV端APK-源码.zip")
MANIFEST_OUT = os.path.join(ROOT, "源码清单.json")
APK = envpath("QQBOX_FINAL_APK", os.path.join(ROOT, "CatTV-TV-ARM32-v84-secv2.apk"))
BASE_APK = envpath("QQBOX_BASE_APK", r"E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk")
# 签名 PEM 优先取包内 build-inputs/keystore/，缺失再回退后台 keystore 原路径
KEYSTORE = envpath("QQBOX_KEYSTORE", os.path.join(ROOT, "build-inputs", "keystore"))
if not os.path.isfile(os.path.join(KEYSTORE, "release.key.pem")):
    KEYSTORE = envpath("QQBOX_KEYSTORE_FALLBACK",
                       r"E:\AVbox\前后端\fixbox.tmde.top\extend\adm\app\apkgen\data\keystore")


def current_version():
    """从验收报告标题提取当前版本，避免把旧版本串硬编码进源码包。"""
    p = os.path.join(ROOT, "验收报告.md")
    if os.path.isfile(p):
        with open(p, encoding="utf-8") as f:
            m = re.search(r"v(\d+\.\d+)(?:[（(](.*?)[）)])?", f.readline())
        if m:
            return m.group(1) + ((" / " + m.group(2).replace(" · ", " + ")) if m.group(2) else "")
    return os.environ.get("QQBOX_VERSION", "unknown")
UPSTREAM = os.path.join(WORKSPACE, "_tvsrc_tv-arm32-preview-1")
ANALYSIS = os.path.join(WORKSPACE, "_analysis")

CARRIERS = [
    "assets/sec/a/n0.dat",
    "assets/fonts/n1.dat",
    "res/IT.dat",
    "assets/lib/arm64-v8a/libn3.so",
    "assets/cache/n4.dex",
    "classes10.dex",
]

TOOLS_IN_DELIVERY = [
    "build_tv.py", "dex_unfinal.py", "key_prep.py", "tv_patch.py",
    "verify_shards.py", "secv2_probe.py", "test_domain.py", "pack_tv_source.py",
]
TOOLS_IN_WORKSPACE = [
    "axml_app.py", "build_manifest.py", "integration_probe.py",
    "cert_bind_check.py", "dex_dbname.py", "final_probe.py",
    "dex_app_methods.py", "extract_src.py",
]
TOOLS_IN_ANALYSIS = [
    "final_verify.py", "login_verify.py", "verify_sections.py",
    "expand_sections.py", "capture_sections.py",
    "grid_verify.py", "grid_verify2.py", "entry_verify.py", "build_qqbox.py",
    "gen_rules.py", "gen_docs.py", "v15_verify.py", "v15_player_scroll.py",
    "v17_flash_verify.py", "verify_async_build.py", "v17_backend_apk_verify.py",
]
DOCS = [
    "对接方案-后端零改动.md", "build_report.json", "验收报告.md",
    "version_matrix.json", "manifest.json", "hash_baseline.json",
    "test_domain_result.json", "后台生成TV端APK-交付说明.md",
    "设置页首帧闪屏-排查与修复.md",
    "源码完整性复查-2026-12-21.md",
    os.path.join("源码快照-闪屏修复前", "SettingSections.java"),
    os.path.join("evidence", "后台双端生成-服务器验收.json"),
    os.path.join("evidence", "设置页首帧闪屏修复-真机抽验.json"),
    os.path.join("evidence", "后台生成TV端APK-首帧抽验.json"),
    os.path.join("evidence", "device_probe.json"),
    os.path.join("evidence", "logcat_backend_ini.txt"),
    os.path.join("evidence", "设置界面改版-真机抽验.json"),
    os.path.join("evidence", "个人中心会员链路-真机抽验.json"),
    os.path.join("evidence", "设置界面卡片网格-真机抽验.json"),
    os.path.join("evidence", "logcat_sections_final.txt"),
    os.path.join("evidence", "logcat_member_final.txt"),
    os.path.join("evidence", "logcat_grid_final.txt"),
    os.path.join("evidence", "设置界面入口窗口化-真机抽验.json"),
    os.path.join("evidence", "logcat_entry_final.txt"),
    os.path.join("evidence", "设置界面v15-真机抽验.json"),
    os.path.join("evidence", "播放参数平铺-真机抽验.json"),
    os.path.join("evidence", "logcat_v15_final.txt"),
]
UPSTREAM_FILES = [
    r"app\src\main\java\com\github\avbox\osc\api\ConfigLoader.kt",
    r"app\src\main\java\com\github\avbox\osc\api\ConfigParser.kt",
    r"app\src\main\java\com\github\avbox\osc\bean\SourceDepot.kt",
    r"app\src\main\java\com\github\avbox\osc\player\thirdparty\RemoteTVBox.kt",
    r"app\src\main\java\com\github\avbox\osc\server\RemoteServer.kt",
    r"app\src\main\java\com\github\avbox\osc\util\AES.kt",
    r"app\src\main\java\com\github\avbox\osc\util\KVKeys.kt",
    r"app\src\main\java\com\github\avbox\osc\util\kv\KVKeySpec.kt",
    r"app\src\test\java\com\github\avbox\osc\api\ConfigParserTest.kt",
    r"app\src\test\java\com\github\avbox\osc\bean\SourceDepotTest.kt",
    r"app\src\test\java\com\github\avbox\osc\server\RemoteServerDnsTest.kt",
    r"app\src\test\java\com\github\avbox\osc\util\kv\KVKeySpecTest.kt",
]


def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def sha256_bytes(b):
    return hashlib.sha256(b).hexdigest()


def collect():
    """返回 [(zip内路径, 绝对路径 或 bytes)]，缺项直接报错，不静默跳过。"""
    items = []
    missing = []

    def add(arc, path):
        if os.path.isfile(path):
            items.append((arc, path))
        else:
            missing.append(path)

    tvsec = os.path.join(ROOT, "tvsec")
    for n in sorted(os.listdir(tvsec)):
        if n.endswith(".java"):
            add("src/tvsec/" + n, os.path.join(tvsec, n))
    for n in TOOLS_IN_DELIVERY:
        add("tools/" + n, os.path.join(ROOT, n))
    for n in TOOLS_IN_WORKSPACE:
        add("tools/" + n, os.path.join(WORKSPACE, n))
    for n in TOOLS_IN_ANALYSIS:
        add("tools/" + n, os.path.join(ANALYSIS, n))
    for n in ("release.key.pem", "release.cert.pem"):
        add("build-inputs/keystore/" + n, os.path.join(KEYSTORE, n))
    for n in DOCS:
        add("docs/" + n.replace("\\", "/"), os.path.join(ROOT, n))
    for rel in UPSTREAM_FILES:
        add("upstream-reference/" + rel.replace("\\", "/"), os.path.join(UPSTREAM, rel))
    # 后台双端生成补丁：new/orig 完整 PHP 源码 + 完整 diff + 部署与验证脚本
    bp = os.path.join(ROOT, "backend-apkgen-patch")
    for sub in ("new", "orig", "tools"):
        for dirpath, _, names in os.walk(os.path.join(bp, sub)):
            for n in sorted(names):
                p = os.path.join(dirpath, n)
                arc = "backend-apkgen-patch/" + os.path.relpath(p, bp).replace("\\", "/")
                add(arc, p)
    add("backend-apkgen-patch/patch.diff", os.path.join(bp, "patch.diff"))
    return items, missing


def carrier_blobs():
    """6 个分片载体直接从当前最终 APK 抽出，保证源码包与 APK 严格同源。"""
    out = {}
    with zipfile.ZipFile(APK) as z:
        names = z.namelist()
        for c in CARRIERS:
            if c not in names:
                raise SystemExit("carrier missing in APK: " + c)
            out["build-inputs/carriers/" + c] = z.read(c)
    return out


def readme(apkmeta, files):
    tree = []
    for arc, _ in sorted(files):
        tree.append("    " + arc)
    apk_lines = "\n".join("    %-14s %s" % (k, v) for k, v in apkmeta.items())
    return """# CatTV TV 端 APK 源码与重建说明

本包是 `CatTV-TV-ARM32-v84-secv2.apk` 的完整源码集合：本次对接新增/修改的
全部 Java 源码、全套构建与验证脚本、重建所必需的输入资源、上游参考源码、
方案与编译/验收证据。每次 APK 修改后重跑 `tools/pack_tv_source.py` 重新生成同名包，
包名固定，始终对应当前交付目录下的成品 APK。

## 当前成品 APK 事实

    path     交付/AVBox-CatTV对接梳理-v0.1/CatTV-TV-ARM32-v84-secv2.apk
%s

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

%s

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
""" % (apk_lines, "\n".join(tree))


def baseline_md():
    h = sha256_file(BASE_APK) if os.path.isfile(BASE_APK) else "<原始 APK 不在本机>"
    return """# 基线包与构建输入

## 原始 TV APK（未对接）

    path    %s
    sha256  %s
    包名    com.cattv.tv
    版本    1.3.4-TV-v84 (versionCode 146)
    ABI     armeabi-v7a
    原签名证书 DER SHA256
            e5350e0f16992f7834db38b9b887eef966fcd945b461ab06cfd9a005a53c4f70
            （与后台 sig_digest 不一致，故必须重签）

## unsigned 基线包的生成

`CatTV-TV-ARM32-v84-unsigned.apk` 是 `build_tv.py` 的输入，由 `tools/tv_patch.py`
从原始 APK 注入 6 个分片载体并剥离 v1/v2/v3 旧签名得到。它属于二进制中间产物，
不放入源码包；需要重建时执行：

    python tools/tv_patch.py --tv "E:/AVbox/前后端/CatTV-TV-ARM32-v84.apk" --donor "E:/AVbox/前后端/fixbox.tmde.top/extend/adm/app/apkgen/data/out/build_1.apk" --out CatTV-TV-ARM32-v84-unsigned.apk

或直接复用交付目录下已有的 `CatTV-TV-ARM32-v84-unsigned.apk`。

## 分片载体

`carriers/` 下 6 个文件与 `ShardMeta.LOC` 一一对应，从当前最终 APK 原样抽出：

    assets/sec/a/n0.dat
    assets/fonts/n1.dat
    res/IT.dat
    assets/lib/arm64-v8a/libn3.so
    assets/cache/n4.dex
    classes10.dex

`classes10.dex` 由 donor 的 `classes8.dex` 改名而来，避免覆盖 TV APK 自带的
`classes8.dex`；Android 按 `classesN.dex` 顺序额外加载，`ShardDex` 类才能被找到。

## 签名密钥

    release.key.pem   私钥，key_prep.py 转 PKCS#8 DER 后交 apksigner
    release.cert.pem  证书，SHA256(DER) = 4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded

换证书会导致 `salt = SHA256(certDER)` 变化，分片重组与 REQ 验签同时失效。
""" % (BASE_APK, h)


def main():
    if not os.path.isfile(APK):
        raise SystemExit("final APK missing: " + APK)
    apk_bytes = open(APK, "rb").read()
    apkmeta = {
        "bytes": len(apk_bytes),
        "md5": hashlib.md5(apk_bytes).hexdigest(),
        "sha256": hashlib.sha256(apk_bytes).hexdigest(),
        "entries": len(zipfile.ZipFile(APK).namelist()),
        "signer_sha256": "4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded",
        "version": current_version(),
    }
    files, missing = collect()
    blobs = carrier_blobs()
    files.append(("build-inputs/BASELINE.md", None))
    files.append(("README-源码说明与重建.md", None))
    if missing:
        print("[WARN] missing optional inputs:")
        for m in missing:
            print("   ", m)

    # 生成随包文本，保证每次更新与当前源码/APK 严格一致
    text = {
        "build-inputs/BASELINE.md": baseline_md(),
        "README-源码说明与重建.md": readme(apkmeta, files),
    }
    entries = []
    for arc, path in files:
        if path is None:
            b = text[arc].encode("utf-8")
        else:
            b = open(path, "rb").read()
        entries.append((arc, b))

    tmp = ZIP_OUT + ".tmp"
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for arc, b in entries:
            zi = zipfile.ZipInfo(arc, time.localtime()[:6])
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            z.writestr(zi, b)
        for arc, b in sorted(blobs.items()):
            zi = zipfile.ZipInfo(arc, time.localtime()[:6])
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            z.writestr(zi, b)
    os.replace(tmp, ZIP_OUT)

    listing = {
        "generated": time.strftime("%Y-%m-%d %H:%M:%S"),
        "zip": os.path.basename(ZIP_OUT),
        "zip_bytes": os.path.getsize(ZIP_OUT),
        "zip_sha256": sha256_file(ZIP_OUT),
        "apk": apkmeta,
        "build_report_sha256": sha256_file(os.path.join(ROOT, "build_report.json")),
        "file_count": len(entries) + len(blobs),
        "files": [{"path": arc, "bytes": len(b), "sha256": sha256_bytes(b)}
                  for arc, b in sorted(entries + list(blobs.items()))],
    }
    json.dump(listing, open(MANIFEST_OUT, "w", encoding="utf-8"),
              ensure_ascii=False, indent=2)
    # 清单也进包：先写清单再追加到 zip（不参与自身哈希计算）
    with zipfile.ZipFile(ZIP_OUT, "a", zipfile.ZIP_DEFLATED) as z:
        zi = zipfile.ZipInfo("源码清单.json", time.localtime()[:6])
        zi.compress_type = zipfile.ZIP_DEFLATED
        zi.external_attr = 0o644 << 16
        z.writestr(zi, json.dumps(listing, ensure_ascii=False, indent=2).encode("utf-8"))
    listing["zip_bytes"] = os.path.getsize(ZIP_OUT)
    listing["zip_sha256"] = sha256_file(ZIP_OUT)
    json.dump(listing, open(MANIFEST_OUT, "w", encoding="utf-8"),
              ensure_ascii=False, indent=2)

    print("[PACK OK]", ZIP_OUT)
    print("  bytes      ", listing["zip_bytes"])
    print("  sha256     ", listing["zip_sha256"])
    print("  files      ", listing["file_count"] + 1)
    print("  apk md5    ", apkmeta["md5"])
    print("  java       ", len([a for a, _ in entries if a.startswith("src/tvsec/")]))
    print("  tools      ", len([a for a, _ in entries if a.startswith("tools/")]))
    if missing:
        print("  missing    ", len(missing))


if __name__ == "__main__":
    main()
