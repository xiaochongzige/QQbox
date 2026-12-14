"""TV APK 精确取证：包名、配置链路类、订阅地址、secv2 痕迹、明文域名。
仅用标准库，直接解析 dex 字符串表 + zip 条目，不依赖 jadx。
"""
import json
import re
import struct
import zipfile
from pathlib import Path

TV = Path(r"E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk")
OUT = Path(r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02\_analysis\tv_dex_scan.json")


def uleb128(buf, off):
    result = 0
    shift = 0
    while True:
        b = buf[off]
        off += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            break
        shift += 7
    return result, off


def dex_strings(data):
    """返回 dex 中所有 string_data 项（MUTF-8，按 \x00 截断）。"""
    if data[:4] != b"dex\n":
        return []
    string_ids_size = struct.unpack_from("<I", data, 56)[0]
    string_ids_off = struct.unpack_from("<I", data, 60)[0]
    out = []
    for i in range(string_ids_size):
        sdo = struct.unpack_from("<I", data, string_ids_off + i * 4)[0]
        p = sdo
        _, p = uleb128(data, p)          # utf16_size
        end = data.find(b"\x00", p)
        if end < 0:
            continue
        try:
            out.append(data[p:end].decode("utf-8", "replace"))
        except Exception:
            pass
    return out


def main():
    z = zipfile.ZipFile(TV)
    names = z.namelist()
    dex_names = [n for n in names if n.endswith(".dex")]
    all_strings = set()
    per_dex = {}
    for n in dex_names:
        ss = dex_strings(z.read(n))
        per_dex[n] = len(ss)
        all_strings.update(ss)

    def find(pattern, limit=40):
        rx = re.compile(pattern)
        return sorted({s for s in all_strings if rx.search(s)})[:limit]

    # 1. 包名线索（类描述符 Lxxx/yyy/;）
    pkg = sorted({m.group(1) for s in all_strings
                  for m in [re.match(r"^L((?:[a-z0-9_]+/){2,4})[A-Za-z0-9_$]+;$", s)]
                  if m})
    # 2. 配置链路类是否存在（按仓库源码包名）
    key_classes = [
        "ApiConfig", "ConfigLoader", "ConfigParser", "AppBootstrap",
        "KVKeys", "KV", "RemoteServer", "ControlManager", "HttpClients",
        "SecureConfig", "SecureLinkV2", "ShardMeta", "AES", "FindResult",
        "SourceBean", "ParseBean", "HomeActivity", "MainActivity",
    ]
    class_hits = {}
    for k in key_classes:
        class_hits[k] = sorted({s for s in all_strings if k in s and s.startswith("L")})[:8]

    # 3. 订阅地址 / KV key / 本地代理 / 配置字段
    cfg = {
        "api_url_literal": find(r"^api_url$|^live_api_url$|^api_history$|^subscribe"),
        "localhost": find(r"127\.0\.0\.1|localhost", 30),
        "proxy_port": find(r":9978|:18927|/proxy\?", 20),
        "config_fields": find(r"^(sites|lives|spider|parses|flags|wallpaper|jarCache|tvAuth|users|locked|allow)$"),
        "fixbox": find(r"fixbox\.tmde\.top|neutral\.invalid|s56506e|api\.php", 30),
        "secv2_words": find(r"secv2|SECURE_V2|REQ|RESP|sig_digest|build_id|SHARD|BIND", 30),
        "pk_marker": find(r";pk;|2423|2324|\*\*", 20),
        "urls": sorted({s for s in all_strings
                        if s.startswith("http") and len(s) < 160
                        and not any(x in s for x in ("apache.org", "w3.org", "schemas", "xml", "slf4j", "json-schema"))})[:60],
    }

    # 4. assets / lib / 签名块
    assets = [n for n in names if n.startswith("assets/")][:60]
    libs = sorted({n.split("/")[1] for n in names if n.startswith("lib/") and "/" in n[4:]})
    sig = [n for n in names if n.startswith("META-INF/") and n.endswith((".RSA", ".SF", ".DSA", ".EC"))]

    result = {
        "apk": str(TV),
        "size": TV.stat().st_size,
        "dex_count": len(dex_names),
        "dex_string_counts": per_dex,
        "unique_strings": len(all_strings),
        "package_prefixes": pkg[:40],
        "class_hits": class_hits,
        "config_probe": cfg,
        "assets": assets,
        "abi": libs,
        "signature_files": sig,
    }
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")

    print("dex_count=", len(dex_names), "unique_strings=", len(all_strings))
    print("ABI=", libs, "sig=", sig)
    print("\n--- package prefixes ---")
    for p in pkg[:25]:
        print("  ", p)
    print("\n--- class hits ---")
    for k, v in class_hits.items():
        print(f"  {k:<16} {len(v)}  {v[:3]}")
    print("\n--- config probe ---")
    for k, v in cfg.items():
        print(f"  {k}: {v[:20]}")


if __name__ == "__main__":
    main()
