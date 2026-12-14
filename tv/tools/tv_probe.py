"""TV APK 专项取证：包名/版本/AXML、assets 配置、后台对接痕迹、宿主结构。"""
import json
import re
import struct
import zipfile
from pathlib import Path

APK = Path(r"E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk")
OUT = Path("tv_probe.json")


def uleb(d, o):
    r = 0; s = 0
    while True:
        b = d[o]; o += 1
        r |= (b & 0x7F) << s
        if not b & 0x80: break
        s += 7
    return r, o


def dex_strings(d):
    if len(d) < 112 or d[:4] != b"dex\n": return []
    n = struct.unpack_from("<I", d, 56)[0]
    off = struct.unpack_from("<I", d, 60)[0]
    out = []
    for i in range(min(n, 80000)):
        try:
            p = struct.unpack_from("<I", d, off + i * 4)[0]
            _, q = uleb(d, p)
            e = d.find(b"\x00", q)
            if e > q: out.append(d[q:e].decode("utf-8", "replace"))
        except Exception:
            break
    return out


def axml_strings(d):
    """从二进制 AXML 的字符串池里抽出 UTF-8/UTF-16 字符串。"""
    out = []
    if len(d) < 8: return out
    try:
        # ResChunk_header: type(2) headerSize(2) size(4)
        str_count = struct.unpack_from("<I", d, 8)[0]
        str_start = struct.unpack_from("<I", d, 20)[0]
        offs = [struct.unpack_from("<I", d, 28 + 4 * i)[0] for i in range(min(str_count, 2000))]
        for o in offs:
            p = str_start + o
            if p + 2 > len(d): continue
            ln, q = uleb(d, p)
            # UTF-16 第二长度
            if d[p + 1] & 0x100:  # 不精确，用下面通用法
                pass
            try:
                # 判断 UTF-8 flag：字符串池 header 的 flags 在 offset 16
                flags = struct.unpack_from("<I", d, 16)[0]
                if flags & 0x100:
                    s = d[q:q + ln * 2].decode("utf-16le", "replace")
                else:
                    s = d[q:q + ln].decode("utf-8", "replace")
                out.append(s)
            except Exception:
                pass
    except Exception:
        pass
    return out


res = {"apk": str(APK), "size": APK.stat().st_size}
with zipfile.ZipFile(APK) as z:
    names = z.namelist()
    res["entries"] = len(names)
    man = z.read("AndroidManifest.xml")
    res["manifest_strings"] = [s for s in axml_strings(man) if s and len(s) < 120][:160]
    res["assets_files"] = [n for n in names if n.startswith("assets/") and
                           (n.endswith((".json", ".properties", ".js", ".cfg", ".txt", ".xml", ".dat")))][:80]
    res["res_raw"] = [n for n in names if n.startswith("res/raw/")]
    res["libs"] = sorted({n.split("/")[1] for n in names if n.startswith("lib/")})
    res["meta_inf"] = [n for n in names if n.startswith("META-INF/")][:30]
    # dex 字符串：找业务后台痕迹
    hits = {}
    PATS = {
        "api_php": re.compile(r"(?i)api\.php|/api/|eruyi|kami|卡密|激活码"),
        "backend_cfg": re.compile(r"(?i)appid|appkey|api_path|hs_act|ep_https|ep_http|build_id|sig_digest|secure_link"),
        "endpoint": re.compile(r"(?i)^https?://[^\s]{4,120}$"),
        "config_url": re.compile(r"(?i)(default_config|admin_defaults|cfg\d+|config\.json|api\.json|\.json)"),
        "login": re.compile(r"(?i)(logon|login|user|vip|token|session|auth)"),
    }
    for n in names:
        if not n.endswith(".dex"): continue
        for s in dex_strings(z.read(n)):
            if len(s) > 200: continue
            for k, p in PATS.items():
                if p.search(s):
                    hits.setdefault(k, {}).setdefault(s, set()).add(n)
    res["dex_business_hits"] = {
        k: [{"v": v, "files": sorted(f)[:3]} for v, f in list(m.items())[:40]]
        for k, m in hits.items()
    }
    # 精确找域名类字符串（排除库自带）
    domains = set()
    for n in names:
        if n.endswith(".dex") or n.startswith("assets/") and n.endswith((".json", ".js")):
            try:
                d = z.read(n)
            except Exception:
                continue
            if len(d) > 6_000_000: continue
            for m in re.findall(rb"https?://[A-Za-z0-9\.\-]{3,60}\.[A-Za-z]{2,6}", d):
                s = m.decode("ascii", "ignore")
                if not re.search(r"(?i)(android|google|w3\.org|apache|github|jetbrains|youtrack|"
                                 r"kotlin|squareup|bumptech|exoplayer|schemas|purl|dashif|"
                                 r"adobe|apple|microsoft|gradle|oracle|ietf|rfc|example|localhost|"
                                 r"bilibili|youku|iqiyi|qq\.com|tmdb|tmdb\.org|assrt|360kan|mgtv|sohu|"
                                 r"letv|pptv|1905|huawei|xiaomi|oppo|vivo|samsung)", s):
                    domains.add(s)
    res["non_library_domains"] = sorted(domains)[:60]

OUT.write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
print(json.dumps({
    "entries": res["entries"],
    "manifest_strings": res["manifest_strings"][:60],
    "assets_files": res["assets_files"][:40],
    "res_raw": res["res_raw"],
    "libs": res["libs"],
    "meta_inf": res["meta_inf"],
    "non_library_domains": res["non_library_domains"],
    "dex_hit_keys": {k: len(v) for k, v in res["dex_business_hits"].items()},
}, ensure_ascii=False, indent=2))
