"""APK 深度取证 v2：修正签名块解析、提取 dex 字符串表、定位对接配置。"""
import hashlib
import json
import re
import struct
import sys
import zipfile
from pathlib import Path

TV = r"E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk"
PHONE = r"E:\AVbox\前后端\fixbox.tmde.top\extend\adm\app\apkgen\data\out\build_1.apk"

# 精确特征：只找与"对接"有关的，不找库里的通用常量
FOCUS = {
    "domain_tmde": rb"[a-z0-9\-]+\.tmde\.top",
    "neutral": rb"neutral\.invalid",
    "api_php": rb"api\.php",
    "hs_act": rb"\bs56506e\b",
    "sec_v2_class": rb"SecureLinkV2|SecureConfig|ShardMeta|ShardDex|sl_hello|SECURE_V2",
    "shard_carrier": rb"assets/sec/|assets/fonts/n|assets/cache/n|n0\.dat|n1\.dat|n4\.dex",
    "act_param": rb"[?&]act=|[?&]app=|[?&]v=2|\bbid\b|\bsid\b",
    "endpoint_kv": rb"ep_https|ep_http|api_path|appid|appkey|build_id|hs_act|sig_digest",
    "buildid_hex": rb"\b[0-9a-f]{24}\b",
    "auth_word": rb"handshake|Handshake|session|nonce|HMAC|RC4|shard_key",
}

# dex 字符串表提取（uleb128），比正则噪声小
def uleb(data, off):
    result = 0
    shift = 0
    while True:
        b = data[off]
        off += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            break
        shift += 7
    return result, off


def dex_strings(data: bytes):
    if len(data) < 112 or data[:4] != b"dex\n":
        return []
    string_ids_size = struct.unpack_from("<I", data, 56)[0]
    string_ids_off = struct.unpack_from("<I", data, 60)[0]
    out = []
    for i in range(min(string_ids_size, 60000)):
        try:
            off = struct.unpack_from("<I", data, string_ids_off + i * 4)[0]
            _n, p = uleb(data, off)
            end = data.find(b"\x00", p)
            if end < 0:
                continue
            s = data[p:end].decode("utf-8", "replace")
            if s:
                out.append(s)
        except Exception:
            break
    return out


def signing_block(path: Path):
    raw = path.read_bytes()
    eocd = raw.rfind(b"PK\x05\x06")
    if eocd < 0:
        return {"error": "no EOCD"}
    cd_off = struct.unpack_from("<I", raw, eocd + 16)[0]
    magic = raw[cd_off - 16: cd_off]
    if magic != b"APK Sig Block 42":
        return {"v2": False, "magic_tail": magic.hex()}
    tail_size = struct.unpack_from("<Q", raw, cd_off - 24)[0]
    blk_start = cd_off - (tail_size + 8)
    blk = raw[blk_start:cd_off]
    res = {"v2": True, "block_total": len(blk), "tail_size": tail_size}
    head_size = struct.unpack_from("<Q", blk, 0)[0]
    res["head_size"] = head_size
    pos = 8
    limit = len(blk) - 24
    while pos + 8 <= limit:
        pair_len = struct.unpack_from("<Q", blk, pos)[0]
        if pair_len < 4 or pos + 8 + pair_len > limit + 24:
            break
        pid = struct.unpack_from("<I", blk, pos + 8)[0]
        val = blk[pos + 12: pos + 8 + pair_len]
        if pid == 0x7109871A:
            try:
                # signer sequence: len, signed-data: digests..., certificates: len, certDER
                # 简化：直接在 val 里找 DER 序列 30 82 xx xx 30 82 ...
                m = re.search(rb"\x30\x82..\x30\x82", val)
                if m:
                    start = m.start()
                    # 证书长度从 certificate length 前缀取
                    clen = struct.unpack_from("<I", val, start - 4)[0] if start >= 4 else None
                    der = val[start: start + clen] if clen else val[start:]
                    res["cert_sha256"] = hashlib.sha256(der).hexdigest()
                    res["cert_len"] = len(der)
                else:
                    res["cert_note"] = "DER pattern not found; raw prefix=" + val[:32].hex()
            except Exception as exc:
                res["cert_error"] = str(exc)
        elif pid == 0xF05368C0:
            res["v3"] = True
        pos += 8 + pair_len
    # v1 签名是否存在
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        res["v1"] = [n for n in names if n.startswith("META-INF/") and
                     (n.endswith(".RSA") or n.endswith(".DSA") or n.endswith(".SF"))]
    return res


def find_der_sha256(raw: bytes):
    """兜底：全包搜 X.509 DER 起始，取第一个长度合理的证书算 SHA256。"""
    return None


def probe(path_str):
    p = Path(path_str)
    r = {"path": path_str, "size": p.stat().st_size,
         "md5": hashlib.md5(p.read_bytes()).hexdigest()}
    r["signing"] = signing_block(p)
    focus = {}
    all_dex_strings = []
    with zipfile.ZipFile(p) as z:
        names = z.namelist()
        r["entries"] = len(names)
        r["carrier_files"] = [n for n in names if re.search(
            r"assets/(sec|fonts|cache)/|n[0-9]+\.(dat|dex)", n)]
        r["config_assets"] = [n for n in names if n.startswith("assets/") and
                              (n.endswith(".json") or n.endswith(".dat") or n.endswith(".properties"))][:40]
        r["manifest_raw_size"] = z.getinfo("AndroidManifest.xml").file_size if "AndroidManifest.xml" in names else None
        for n in names:
            if n.endswith("/"):
                continue
            zi = z.getinfo(n)
            if zi.file_size > 4_000_000 and not n.endswith(".dex"):
                continue
            try:
                data = z.read(n)
            except Exception:
                continue
            for k, pat in FOCUS.items():
                for m in re.findall(pat, data):
                    s = m.decode("latin1") if isinstance(m, bytes) else str(m)
                    focus.setdefault(k, {}).setdefault(s, set()).add(n)
            if n.endswith(".dex"):
                ss = dex_strings(data)
                all_dex_strings.append((n, ss))
        # 从 dex 字符串里挑出可疑对接串
        suspicious = {}
        for n, ss in all_dex_strings:
            for s in ss:
                if (re.search(r"(?i)(tmde\.top|neutral\.invalid|api\.php|s56506e|/api/|"
                              r"^https?://[^ ]*\.[a-z]{2,}|appkey|appid|ep_https|ep_http|"
                              r"build_id|hs_act|sig_digest|shard|secure)", s)
                        and len(s) < 160 and "android" not in s.lower()
                        and "kotlin" not in s.lower() and "jetbrains" not in s.lower()
                        and "w3.org" not in s.lower() and "schema" not in s.lower()):
                    suspicious.setdefault(s, set()).add(n)
        r["dex_suspicious"] = {k: sorted(v)[:4] for k, v in list(suspicious.items())[:60]}
    r["focus"] = {k: [{"v": s, "files": sorted(f)[:4]} for s, f in list(v.items())[:20]]
                  for k, v in focus.items()}
    return r


if __name__ == "__main__":
    out = [probe(TV), probe(PHONE)]
    dest = Path(sys.argv[1] if len(sys.argv) > 1 else "apk_deep.json")
    dest.write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    for r in out:
        print("=" * 70)
        print(r["path"], r["size"], r["md5"])
        print("signing:", json.dumps(r["signing"], ensure_ascii=False))
        print("carrier_files:", r["carrier_files"][:20])
        print("config_assets:", r["config_assets"][:20])
        print("focus keys:", list(r["focus"].keys()))
        print("dex_suspicious:", json.dumps(r["dex_suspicious"], ensure_ascii=False)[:3000])
