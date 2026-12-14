"""列出关键 zip 包内与 secv2 / TV 对接相关的条目。"""
import json
import re
import zipfile
from pathlib import Path

ZIPS = [
    r"E:\AVbox\fixbox.tmde.top_BxTkG.zip",
    r"E:\AVbox\AVBox_full_bundle_20261207_v4.zip",
    r"E:\AVbox\最新一套\AVBox_full_bundle_20261207_v4\frontend\AVBox_1.3.0-secv2_source.zip",
    r"E:\AVbox\AVBox_1.3.0-fix12_release\AVBox_1.3.0-fix12_release\AVBox_1.3.0-fix12_source.zip",
    r"E:\AVbox\最新一套\AVBox_full_bundle_20261207_v4（前后端源码）.zip",
]

KEY = re.compile(r"(?i)(secv2|secure|shard|finalize|apkgen|CatTV|TV-|tv_|api\.php|"
                 r"secure_link|config|\.md$|\.json$|\.kt$|\.py$|\.apk$)")

out = []
for z in ZIPS:
    p = Path(z)
    item = {"zip": z, "size": p.stat().st_size if p.exists() else None}
    if not p.exists():
        item["error"] = "not found"
        out.append(item)
        continue
    with zipfile.ZipFile(p) as f:
        names = f.namelist()
        item["count"] = len(names)
        item["top"] = sorted({n.split("/")[0] for n in names})[:25]
        hits = [n for n in names if KEY.search(n)]
        item["key_hits"] = hits[:120]
        item["key_hit_count"] = len(hits)
        # 找 secv2 客户端源码文件名
        item["sec_sources"] = [n for n in names if re.search(
            r"(?i)(SecureConfig|SecureLinkV2|ShardMeta|ShardDex|ShardVault|"
            r"secure_link_gen|finalize_apk|secv2_verify|apkgen)", n)][:60]
    out.append(item)

Path("zip_probe.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
for i in out:
    print("=" * 70)
    print(i["zip"], "size=", i.get("size"), "count=", i.get("count"), "err=", i.get("error"))
    print("top:", i.get("top"))
    print("key_hit_count:", i.get("key_hit_count"))
    print("sec_sources:", json.dumps(i.get("sec_sources", [])[:25], ensure_ascii=False))
