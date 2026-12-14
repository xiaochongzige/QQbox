"""APK 取证：条目清单 / 明文域名扫描 / 分片载体识别 / v2 签名块。
只用标准库，不需要 java、apktool、jadx。
"""
import hashlib
import json
import re
import struct
import sys
import zipfile
from pathlib import Path

TARGETS = [
    r"E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk",
    r"E:\AVbox\前后端\fixbox.tmde.top\extend\adm\app\apkgen\data\out\build_1.apk",
    r"E:\AVbox\前后端\fixbox.tmde.top\extend\adm\app\apkgen\data\base\secv2_master_avbox.apk",
]

# 待查的明文特征：域名、端点、协议字段、分片容器常见命名
PATTERNS = {
    "fixbox_domain": rb"fixbox\.tmde\.top",
    "avbox_domain": rb"avbox\.tmde\.top",
    "neutral_domain": rb"neutral\.invalid",
    "http_url": rb"https?://[A-Za-z0-9\.\-_/:]{4,80}",
    "hs_act": rb"s56506e",
    "secure_v2": rb"SECURE_V2|SecureLinkV2|SecureConfig|ShardMeta|ShardDex",
    "build_id": rb"\b[0-9a-f]{24}\b",
    "appkey": rb"[0-9a-f]{32}",
    "shard": rb"shard|Shard|SHARD",
    "cfg_key": rb"appid|appkey|ep_https|ep_http|api_path|master|verify|hs_act|epoch|pin",
}

CARRIER_HINTS = ("assets/", "res/raw/", "classes")


def scan_bytes(data: bytes) -> dict:
    hits = {}
    for name, pat in PATTERNS.items():
        found = re.findall(pat, data)
        # 去重 + 截断，避免 dex 里大量噪声
        uniq = []
        seen = set()
        for f in found:
            s = f.decode("latin1") if isinstance(f, bytes) else str(f)
            if s in seen:
                continue
            seen.add(s)
            uniq.append(s)
            if len(uniq) >= 12:
                break
        if uniq:
            hits[name] = uniq
    return hits


def v2_signature_digest(path: Path) -> dict:
    """读 APK Signing Block v2，给出签名者证书的 SHA256（前端 shard_key 的 salt 来源）。"""
    raw = path.read_bytes()
    eocd = raw.rfind(b"PK\x05\x06")
    if eocd < 0:
        return {"error": "no EOCD"}
    cd_off = struct.unpack_from("<I", raw, eocd + 16)[0]
    if cd_off < 64:
        return {"error": "no signing block"}
    # 签名块结尾 magic 在 cd_off-24 处，块长写在 cd_off-24+8
    magic = raw[cd_off - 24: cd_off - 8]
    if magic != b"APK Sig Block 42":
        return {"v2": False}
    block_len = struct.unpack_from("<Q", raw, cd_off - 24)[0]
    blk = raw[cd_off - block_len - 8: cd_off]
    out = {"v2": True, "block_len": block_len}
    # 遍历 ID-value pairs
    pos = 8
    while pos + 8 <= len(blk) - 24:
        pair_len = struct.unpack_from("<Q", blk, pos)[0]
        if pair_len < 4 or pos + 8 + pair_len > len(blk):
            break
        pid = struct.unpack_from("<I", blk, pos + 8)[0]
        val = blk[pos + 12: pos + 8 + pair_len]
        if pid == 0x7109871A:
            # v2 signer: signed data 内第一组长度前缀即证书 DER
            try:
                dl = struct.unpack_from("<I", val, 0)[0]
                der = val[4: 4 + dl]
                out["cert_sha256"] = hashlib.sha256(der).hexdigest()
                out["cert_der_len"] = len(der)
            except Exception as exc:
                out["cert_parse_error"] = str(exc)
        pos += 8 + pair_len
    return out


def probe(path_str: str) -> dict:
    p = Path(path_str)
    if not p.exists():
        return {"path": path_str, "error": "not found"}
    info = {
        "path": path_str,
        "size": p.stat().st_size,
        "md5": hashlib.md5(p.read_bytes()).hexdigest(),
        "sha256": hashlib.sha256(p.read_bytes()).hexdigest(),
    }
    try:
        sig = v2_signature_digest(p)
        info["signing"] = sig
    except Exception as exc:
        info["signing"] = {"error": str(exc)}
    with zipfile.ZipFile(p) as z:
        names = z.namelist()
        info["entry_count"] = len(names)
        info["dex"] = [n for n in names if n.endswith(".dex")]
        info["assets_top"] = [n for n in names if n.startswith("assets/")][:40]
        info["res_raw"] = [n for n in names if n.startswith("res/raw/")][:40]
        info["lib"] = sorted({n.split("/")[1] for n in names if n.startswith("lib/")})
        info["has_manifest"] = "AndroidManifest.xml" in names
        # 全包明文扫描：所有 <2MB 的条目 + 每个 dex
        agg = {}
        for n in names:
            if n.endswith("/"):
                continue
            zi = z.getinfo(n)
            if zi.file_size > 3_000_000 and not n.endswith(".dex"):
                continue
            try:
                data = z.read(n)
            except Exception:
                continue
            h = scan_bytes(data)
            if h:
                for k, vals in h.items():
                    agg.setdefault(k, {})
                    for v in vals:
                        agg[k].setdefault(v, []).append(n)
        # 汇总成 值 -> [文件]，每类最多 10 个值、每值最多 6 个文件
        summary = {}
        for k, mapping in agg.items():
            summary[k] = [
                {"value": v, "files": files[:6], "file_count": len(files)}
                for v, files in list(mapping.items())[:10]
            ]
        info["plaintext_hits"] = summary
    return info


if __name__ == "__main__":
    results = [probe(t) for t in TARGETS]
    out = Path(sys.argv[1] if len(sys.argv) > 1 else "apk_probe.json")
    out.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
    for r in results:
        print(json.dumps({
            "path": r.get("path"),
            "size": r.get("size"),
            "md5": r.get("md5"),
            "entry_count": r.get("entry_count"),
            "dex": r.get("dex"),
            "signing": r.get("signing"),
            "error": r.get("error"),
            "hit_keys": list((r.get("plaintext_hits") or {}).keys()),
        }, ensure_ascii=False))
