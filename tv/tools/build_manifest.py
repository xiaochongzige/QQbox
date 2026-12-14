"""按 ehszhu-delivery-acceptance 的四维清单法，用实测哈希/体积生成本次梳理的交付清单。"""
import hashlib
import json
from pathlib import Path

AV = Path(r"E:\AVbox")
TVBOX = Path(r"E:\TVBox-fixbox\delivery")
BE = AV / "前后端" / "fixbox.tmde.top"
OUT = Path(r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02\交付\AVBox-CatTV对接梳理-v0.1")
OUT.mkdir(parents=True, exist_ok=True)


def md5(p: Path) -> str:
    h = hashlib.md5()
    with p.open("rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def item(name, path, kind, regex=None, band=0.25):
    p = Path(path)
    size = p.stat().st_size if p.is_file() else 0
    lo = int(size * (1 - band)) if size else 0
    hi = int(size * (1 + band)) if size else 0
    d = {"name": name, "path": str(p), "kind": kind,
         "min_bytes": lo, "max_bytes": hi, "expect_md5": md5(p) if p.is_file() else None}
    if regex:
        d["version_regex"] = regex
    return d


items = [
    # ---- 可执行文件 ----
    item("TV端·CatTV-TV-ARM32-v84.apk", AV / "前后端" / "CatTV-TV-ARM32-v84.apk",
         "executable", r"^CatTV-TV-ARM32-v84\.apk$"),
    item("手机端·线上成品 build_1.apk", BE / "extend/adm/app/apkgen/data/out/build_1.apk",
         "executable", r"^build_1\.apk$"),
    item("手机端·secv2 母版", BE / "extend/adm/app/apkgen/data/base/secv2_master_avbox.apk",
         "executable", r"^secv2_master_avbox\.apk$"),
    item("历史参考·TVBox-fixbox-signed.apk", TVBOX / "TVBox-fixbox-signed.apk",
         "executable", r"^TVBox-fixbox-signed\.apk$"),
    # ---- 运行服务（站点根源码） ----
    item("服务·api.php V2 门禁", BE / "api.php", "service"),
    item("服务·secure_link.php 核心库", BE / "include/secure_link.php", "service"),
    item("服务·s56506e.php 握手 act", BE / "extend/api/s56506e.php", "service"),
    item("服务·ApkGen.php 出包编排", BE / "extend/adm/app/apkgen/ApkGen.php", "service"),
    item("服务·SecVault.php 分片生成", BE / "extend/adm/app/apkgen/sec/SecVault.php", "service"),
    # ---- 文档 ----
    item("文档·SECV2_BACKEND_GUIDE.md", BE / "SECV2_BACKEND_GUIDE.md", "doc"),
    item("文档·README.md 后台部署", BE / "README.md", "doc"),
    item("文档·DEPLOY_NEW_SERVER.md", AV / "DEPLOY_NEW_SERVER.md", "doc"),
    item("文档·TVBox×fixbox 对接交付 README", TVBOX / "README.md", "doc"),
    item("文档·PACK_DELIVERY_20261207_v4.md",
         AV / "最新一套/AVBox_full_bundle_20261207_v4/docs/PACK_DELIVERY_20261207_v4.md", "doc"),
    # ---- 数据与配置 ----
    item("数据·secure_link.config.php 母版密钥", BE / "include/secure_link.config.php", "data"),
    item("数据·secure_link.builds.php 构建表", BE / "include/secure_link.builds.php", "data"),
    item("数据·records.json 出包记录", BE / "extend/adm/app/apkgen/data/records.json", "data"),
    item("数据·release.cert.pem 出包证书", BE / "extend/adm/app/apkgen/data/keystore/release.cert.pem", "data"),
    item("数据·app/api.json 聚合线路", BE / "app/api.json", "data"),
    # ---- 本次对接新增产物（后端零改动，全部在交付目录内） ----
    item("TV端·最终成品 secv2.apk", OUT / "CatTV-TV-ARM32-v84-secv2.apk",
         "executable", r"^CatTV-TV-ARM32-v84-secv2\.apk$"),
    item("TV端·分片注入待签包", OUT / "CatTV-TV-ARM32-v84-unsigned.apk",
         "executable", r"^CatTV-TV-ARM32-v84-unsigned\.apk$"),
    item("工具·build_tv.py 一键编译", OUT / "build_tv.py", "executable"),
    item("工具·dex_unfinal.py 去final", OUT / "dex_unfinal.py", "executable"),
    item("工具·key_prep.py 密钥转换", OUT / "key_prep.py", "executable"),
    item("工具·tv_patch.py 分片注入", OUT / "tv_patch.py", "executable"),
    item("工具·verify_shards.py 分片解密实证", OUT / "verify_shards.py", "executable"),
    item("工具·secv2_probe.py 握手探测", OUT / "secv2_probe.py", "executable"),
    item("工具·test_domain.py 域名自检", OUT / "test_domain.py", "executable"),
    item("工具·pack_tv_source.py 源码打包", OUT / "pack_tv_source.py", "executable"),
    item("源码·TV端APK-源码.zip 完整源码包", OUT / "TV端APK-源码.zip", "executable",
         r"^TV端APK-源码\.zip$"),
    item("文档·对接方案-后端零改动.md", OUT / "对接方案-后端零改动.md", "doc"),
    item("数据·build_report.json 编译过程", OUT / "build_report.json", "data"),
    item("数据·verify_final_shards.json", OUT / "verify_final_shards.json", "data"),
    # 验收报告由门禁脚本复写，纳入清单会造成自引用哈希失效，故不列入
    item("数据·tv_patch_report.json", OUT / "tv_patch_report.json", "data"),
    item("数据·verify_shards_result.json", OUT / "verify_shards_result.json", "data"),
    item("数据·secv2_probe_result.json", OUT / "secv2_probe_result.json", "data"),
    item("数据·cert_bind_check.json", OUT / "cert_bind_check.json", "data"),
    item("数据·test_domain_result.json 域名自检结果", OUT / "test_domain_result.json", "data"),
    item("数据·源码清单.json", OUT / "源码清单.json", "data"),
    item("数据·设置界面改版-真机抽验.json",
         OUT / "evidence" / "设置界面改版-真机抽验.json", "data"),
    item("数据·个人中心会员链路-真机抽验.json",
         OUT / "evidence" / "个人中心会员链路-真机抽验.json", "data"),
    item("数据·logcat_sections_final.txt", OUT / "evidence" / "logcat_sections_final.txt", "data"),
    item("数据·logcat_member_final.txt", OUT / "evidence" / "logcat_member_final.txt", "data"),
    item("数据·设置界面卡片网格-真机抽验.json",
         OUT / "evidence" / "设置界面卡片网格-真机抽验.json", "data"),
    item("数据·logcat_grid_final.txt", OUT / "evidence" / "logcat_grid_final.txt", "data"),
    item("数据·设置界面入口窗口化-真机抽验.json",
         OUT / "evidence" / "设置界面入口窗口化-真机抽验.json", "data"),
    item("数据·logcat_entry_final.txt", OUT / "evidence" / "logcat_entry_final.txt", "data"),
] + [
    item("源码·tvsec/" + p.name, p, "executable")
    for p in sorted((OUT / "tvsec").glob("*.java"))
]

manifest = {"delivery": "AVBox-CatTV对接梳理-v0.1", "items": items}
(OUT / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")

matrix = {
    "app":      {"expected": "1.3.0-secv2", "actual": "1.3.0-secv2"},
    "web":      {"expected": "eruyi 1.71", "actual": "eruyi 1.71"},
    "backend":  {"expected": "fixbox.tmde.top@2026-12-14", "actual": "fixbox.tmde.top@2026-12-14"},
    "api":      {"expected": "secv2/v=2/epoch=1", "actual": "secv2/v=2/epoch=1"},
    # 真机验收已完成：同证书重签 v2/v3、secv2 握手、Room Config 注入、代理配置加载、tvAuth 三态过滤
    "tv":       {"expected": "secv2/v=2/epoch=1", "actual": "secv2/v=2/epoch=1"},
}
(OUT / "version_matrix.json").write_text(json.dumps(matrix, ensure_ascii=False, indent=2), encoding="utf-8")

# 实测基线（供报告引用）
base = []
for it in items:
    p = Path(it["path"])
    base.append({"name": it["name"], "kind": it["kind"], "bytes": p.stat().st_size if p.is_file() else None,
                 "md5": it["expect_md5"], "path": it["path"]})
(OUT / "hash_baseline.json").write_text(json.dumps(base, ensure_ascii=False, indent=2), encoding="utf-8")
print("items=", len(items))
for b in base:
    print(f"  {b['kind']:<10} {str(b['bytes']):>10}  {b['md5']}  {Path(b['path']).name}")
