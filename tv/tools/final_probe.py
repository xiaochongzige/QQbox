"""收尾取证：AXML 解析拿包名/版本；zip 与目录的密钥三件套比对；真实后台只读探测。"""
import hashlib
import json
import re
import struct
import urllib.request
import zipfile
from pathlib import Path

WORK = Path(r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02\_analysis")
WORK.mkdir(exist_ok=True)
TV = Path(r"E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk")
BE_DIR = Path(r"E:\AVbox\前后端\fixbox.tmde.top")
BE_ZIP = Path(r"E:\AVbox\fixbox.tmde.top_BxTkG.zip")


def uleb(d, o):
    r = 0; s = 0
    while True:
        b = d[o]; o += 1
        r |= (b & 0x7F) << s
        if not b & 0x80: break
        s += 7
    return r, o


def axml_pool(d):
    """正确解析 RES_STRING_POOL_TYPE：UTF8_FLAG=0x100 时双 uleb，否则 UTF-16LE。"""
    if struct.unpack_from("<H", d, 0)[0] != 0x0003:
        return []
    header_size = struct.unpack_from("<H", d, 2)[0]
    count = struct.unpack_from("<I", d, 8)[0]
    flags = struct.unpack_from("<I", d, 16)[0]
    strings_start = struct.unpack_from("<I", d, 20)[0]
    utf8 = bool(flags & 0x100)
    out = []
    for i in range(min(count, 5000)):
        o = struct.unpack_from("<I", d, header_size + 4 * i)[0] + strings_start
        try:
            if utf8:
                _, p = uleb(d, o)          # 字符数，忽略
                n, p = uleb(d, p)          # 字节数
                s = d[p:p + n].decode("utf-8", "replace")
            else:
                n, p = uleb(d, o)          # UTF-16 单元数
                s = d[p:p + n * 2].decode("utf-16le", "replace")
            out.append(s)
        except Exception:
            out.append("")
    return out


def sha(b): return hashlib.sha256(b).hexdigest()


res = {}

# ---- 1) TV APK manifest ----
with zipfile.ZipFile(TV) as z:
    pool = axml_pool(z.read("AndroidManifest.xml"))
    clean = [s for s in pool if s and re.fullmatch(r"[A-Za-z0-9_.\-/ :]{2,120}", s)]
    res["tv_manifest"] = {
        "pool_count": len(pool),
        "packages": sorted({s for s in clean if re.match(r"^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){2,}$", s)
                            and ("com." in s or "cat" in s.lower() or "tv" in s.lower())}),
        "versions": [s for s in clean if re.search(r"1\.3|v84|^\d{1,3}$", s)][:20],
        "app_label": [s for s in clean if "CatTV" in s or "猫咪" in s][:10],
        "all_clean_sample": clean[:40],
    }

# ---- 2) zip vs 目录：密钥三件套 + 出包记录 ----
CMP = [
    "include/secure_link.config.php",
    "include/secure_link.builds.php",
    "extend/adm/app/apkgen/data/records.json",
    "extend/adm/app/apkgen/data/keystore/release.cert.pem",
    "extend/adm/app/apkgen/data/keystore/release.key.pem",
    "api.php",
    "extend/api/s56506e.php",
]
cmp_rows = []
with zipfile.ZipFile(BE_ZIP) as z:
    znames = set(z.namelist())
    zprefix = "fixbox.tmde.top/"
    for rel in CMP:
        row = {"file": rel}
        zd = None
        for cand in (zprefix + rel, rel):
            if cand in znames:
                zd = z.read(cand); break
        p = BE_DIR / rel
        row["in_zip"] = zd is not None
        row["in_dir"] = p.exists()
        if zd is not None: row["zip_sha256"] = sha(zd); row["zip_size"] = len(zd)
        if p.exists():
            dd = p.read_bytes()
            row["dir_sha256"] = sha(dd); row["dir_size"] = len(dd)
        if zd is not None and p.exists():
            row["identical"] = sha(zd) == sha(p.read_bytes())
        cmp_rows.append(row)
    res["zip_vs_dir"] = cmp_rows
    res["zip_builds_php"] = z.read(zprefix + "include/secure_link.builds.php").decode("utf-8", "replace")[:1500] \
        if zprefix + "include/secure_link.builds.php" in znames else None
    res["zip_records"] = z.read(zprefix + "extend/adm/app/apkgen/data/records.json").decode("utf-8", "replace")[:1500] \
        if zprefix + "extend/adm/app/apkgen/data/records.json" in znames else None
    res["zip_entry_count"] = len(znames)

# 目录里的 builds / records 全文
for rel, key in (("include/secure_link.builds.php", "dir_builds_php"),
                 ("extend/adm/app/apkgen/data/records.json", "dir_records")):
    p = BE_DIR / rel
    res[key] = p.read_text(encoding="utf-8", errors="replace")[:1500] if p.exists() else None

# ---- 3) 真实后台只读探测 ----
probes = []
for url in ("https://fixbox.tmde.top/api.php?act=test", "http://fixbox.tmde.top/api.php?act=test"):
    row = {"url": url}
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "AVBox/SecureV2-Probe"})
        with urllib.request.urlopen(req, timeout=8) as r:
            row["http_code"] = r.status
            row["body"] = r.read(400).decode("utf-8", "replace")
            row["server"] = r.headers.get("Server")
    except Exception as exc:
        row["error"] = type(exc).__name__ + ": " + str(exc)[:180]
    probes.append(row)
res["backend_probe"] = probes

(WORK / "evidence.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
print(json.dumps({
    "tv_manifest": res["tv_manifest"],
    "zip_vs_dir": cmp_rows,
    "backend_probe": probes,
}, ensure_ascii=False, indent=2))
