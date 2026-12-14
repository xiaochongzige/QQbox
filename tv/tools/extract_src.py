"""把关键源码/配置从 zip 与目录抽到 _extract 便于逐行阅读。"""
import json
import re
import zipfile
from pathlib import Path

BASE = Path(r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02\_extract")
BASE.mkdir(exist_ok=True)

SRC_ZIP = Path(r"E:\AVbox\最新一套\AVBox_full_bundle_20261207_v4\frontend\AVBox_1.3.0-secv2_source.zip")
WANT = [
    "AVBox/app/src/main/java/com/github/avbox/osc/api/SecureConfig.kt",
    "AVBox/app/src/main/java/com/github/avbox/osc/api/SecureLinkV2.kt",
    "AVBox/app/src/main/java/com/github/avbox/osc/api/ShardMeta.kt",
]
log = []
with zipfile.ZipFile(SRC_ZIP) as z:
    for n in WANT:
        if n in z.namelist():
            dst = BASE / ("src_" + Path(n).name)
            dst.write_bytes(z.read(n))
            log.append("OK " + n + " -> " + str(dst))
        else:
            log.append("MISS " + n)
    # 找所有 api 目录下相关源码
    api_files = [n for n in z.namelist() if "/api/" in n and n.endswith((".kt", ".java"))]
    log.append("api_files=" + json.dumps(api_files[:60], ensure_ascii=False))
    # 找所有含 Shard / Secure 的文件名
    sec_files = [n for n in z.namelist() if re.search(r"(?i)(Shard|Secure|Vault|Dex)", n)]
    log.append("sec_files=" + json.dumps(sec_files[:60], ensure_ascii=False))

# 后端直接拷
BE = Path(r"E:\AVbox\前后端\fixbox.tmde.top")
FILES = [
    "extend/adm/app/apkgen/sec/crypto.php",
    "extend/adm/app/apkgen/sec/SecVault.php",
    "extend/adm/app/apkgen/sec/SecDex.php",
    "extend/adm/app/apkgen/sec/shard_dex_meta.json",
    "extend/adm/app/apkgen/defaults.php",
    "extend/adm/app/apkgen/ApkGen.php",
    "extend/adm/app/apkgen/data/records.json",
    "extend/api/s56506e.php",
    "extend/api/app.php",
    "app/api.json",
    "app/static/cfg999999.json",
]
for rel in FILES:
    p = BE / rel
    if p.exists():
        dst = BASE / ("be_" + p.name)
        dst.write_bytes(p.read_bytes())
        log.append("OK " + rel + " -> " + str(dst))
    else:
        log.append("MISS " + rel)

(BASENOTE := BASE / "index.txt").write_text("\n".join(log), encoding="utf-8")
print("\n".join(log))
