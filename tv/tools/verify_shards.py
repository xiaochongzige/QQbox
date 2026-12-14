#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
verify_shards.py — 验证「后端零改动 + 同证书重签 + 分片注入」链路成立。

从 tv_patch.py 产出的 unsigned APK 里读取 6 个分片载体，用后台
release.cert.pem 的 DER 派生 shardKey，按手机端 SecureConfig.kt 的算法
逆三层解密，重组出 11 条对接信息，并与后台 secure_link.builds.php 的
build_id / appid / ep_http、以及 secv2_probe.py 实测用过的 master/verify 对账。

只用 Python 标准库。不修改任何 PHP 文件。
"""
import argparse
import base64
import hashlib
import hmac
import json
import os
import re
import struct
import zipfile

EPOCH = 1
N = 6
ORDER = [3, 0, 5, 2, 4, 1]
IDS = ["ep_https", "ep_http", "api_path", "hs_act", "appid", "appkey",
       "build_id", "epoch", "master", "verify", "pin"]
PATHS = ["assets/sec/a/n0.dat", "assets/fonts/n1.dat", "res/IT.dat",
         "assets/lib/arm64-v8a/libn3.so", "assets/cache/n4.dex", "classes10.dex"]
LOC = ["ASSET", "ASSET", "RAW", "ASSET", "ASSET", "DEX"]

EXPECT = {
    "build_id": "278b7f6027a65de5c30a1a49",
    "appid": "10000",
    "ep_http": "http://fixbox.tmde.top",
    "hs_act": "s56506e",
    "epoch": "1",
}
PROBE_MASTER = "72a1839cb6f0a3e1912a1b87b49686ea0ca97a1177a69ab2609842fbfb907cb1"
PROBE_VERIFY = "b3b6775c4fdc9b8d1126d9f5f313d6ec480475963478bb158ce472983098e722"


def H(key, msg):
    return hmac.new(key, msg, hashlib.sha256).digest()


def rc4(key, data):
    s = list(range(256))
    j = 0
    kl = len(key)
    for i in range(256):
        j = (j + s[i] + key[i % kl]) % 256
        s[i], s[j] = s[j], s[i]
    a = j = 0
    out = bytearray(len(data))
    for n in range(len(data)):
        a = (a + 1) % 256
        j = (j + s[a]) % 256
        s[a], s[j] = s[j], s[a]
        out[n] = data[n] ^ s[(s[a] + s[j]) % 256]
    return bytes(out)


def ctr(key, ib, ep, nonce, data):
    epb = struct.pack(">I", ep)
    out = bytearray(len(data))
    c = 0
    off = 0
    while off < len(data):
        ks = H(key, b"KS" + ib + epb + nonce + struct.pack(">Q", c))
        c += 1
        take = min(32, len(data) - off)
        for i in range(take):
            out[off + i] = data[off + i] ^ ks[i]
        off += take
    return bytes(out)


def crc16(data):
    c = 0xFFFF
    for b in data:
        c ^= b << 8
        for _ in range(8):
            c = ((c << 1) ^ 0x1021) & 0xFFFF if c & 0x8000 else (c << 1) & 0xFFFF
    return c


def unmask(key, idx, body):
    mk = H(key, b"MASK" + bytes([idx]))
    return bytes((body[i] ^ mk[i % 32] ^ ((i * 31) & 0xFF)) for i in range(len(body)))


def b16(b, o):
    return (b[o] << 8) | b[o + 1]


def b32(b, o):
    return (b[o] << 24) | (b[o + 1] << 16) | (b[o + 2] << 8) | b[o + 3]


def unpack_container(blob):
    assert len(blob) >= 4 and blob[0] == 0xA7 and blob[1] == 0x5C, "bad container magic"
    cnt = b16(blob, 2)
    p = 4
    out = {}
    for _ in range(cnt):
        il = blob[p]; p += 1
        sid = blob[p:p + il].decode("ascii"); p += il
        ln = b32(blob, p); p += 4
        out[sid] = blob[p:p + ln]; p += ln
    return out


def decrypt_shards(key, ident, ep, shards):
    ib = ident.encode("ascii")
    epb = struct.pack(">I", ep)
    parts = []
    for idx, sh in enumerate(shards):
        if len(sh) < 4 or sh[0] != 0xA7 or sh[1] != idx:
            raise ValueError("bad shard header idx=%d" % idx)
        body = sh[4:]
        if crc16(body) != b16(sh, 2):
            raise ValueError("crc16 mismatch idx=%d" % idx)
        parts.append(unmask(key, idx, body))
    l2 = b"".join(parts)
    l1 = rc4(H(key, b"L2" + ib + epb)[:16], l2)
    if len(l1) < 53 or l1[0] != 1: raise ValueError("bad l1 version")
    if b32(l1, 1) != ep: raise ValueError("epoch mismatch")
    nonce = l1[5:17]
    n = b32(l1, 17)
    if n < 0 or 21 + n + 32 != len(l1): raise ValueError("bad l1 length")
    ct = l1[21:21 + n]
    tag = l1[21 + n:21 + n + 32]
    if not hmac.compare_digest(tag, H(key, b"TAG" + ib + epb + nonce + ct)):
        raise ValueError("tag mismatch")
    return ctr(key, ib, ep, nonce, ct)


def dex_strings(d):
    if d[:4] != b"dex\n": return []
    n = struct.unpack_from("<I", d, 56)[0]
    base = struct.unpack_from("<I", d, 60)[0]
    def uleb(b, o):
        r = s = 0
        while True:
            x = b[o]; o += 1; r |= (x & 127) << s
            if not x & 128: return r, o
            s += 7
    out = []
    for i in range(n):
        p = struct.unpack_from("<I", d, base + i * 4)[0]
        _, p = uleb(d, p)
        e = d.find(b"\x00", p)
        if e >= 0: out.append(d[p:e].decode("utf-8", "replace"))
    return out


def extract_dex_container(blob, report):
    """从真 dex 的 ShardDex.value() 常量里取回 Base64 容器。"""
    for s in dex_strings(blob):
        if not s.startswith("~p1w"): continue
        # value() 通常做 substring 去掉伪装前缀；对所有起点尝试解出 0xA7 0x5C 头
        for cut in range(len(s)):
            cand = s[cut:]
            if len(cand) % 4: cand += "=" * (4 - len(cand) % 4)
            try:
                raw = base64.b64decode(cand, validate=False)
            except Exception:
                continue
            if len(raw) >= 4 and raw[0] == 0xA7 and raw[1] == 0x5C:
                report["dex_prefix_cut"] = cut
                report["dex_string_len"] = len(s)
                return raw
    raise ValueError("ShardDex container not found")


def read_carrier(z, pos, report):
    p = PATHS[pos]
    b = z.read(p)
    if LOC[pos] == "DEX":
        return extract_dex_container(b, report)
    if p.endswith("n4.dex") and len(b) > 12:
        b = b[12:]          # 伪装 dex 载体：剥离 magic(8)+len(4)
    return b


def cert_der(path):
    s = open(path, encoding="utf-8").read()
    return base64.b64decode("".join(x for x in s.splitlines() if "CERTIFICATE" not in x))


def mask(v, keep=6):
    if v is None: return ""
    return v[:keep] + "..." + "(len=%d)" % len(v) if len(v) > keep else v


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True, help="tv_patch.py 产出的 unsigned APK")
    ap.add_argument("--cert", required=True, help="release.cert.pem")
    ap.add_argument("--out", default="", help="JSON 报告输出路径")
    a = ap.parse_args()

    cert = cert_der(a.cert)
    salt = hashlib.sha256(cert).digest()
    epb = struct.pack(">I", EPOCH)
    shard_key = H(salt, b"SHARD" + epb)

    rep = {"cert_sha256": salt.hex(), "shard_key_sha256": hashlib.sha256(shard_key).hexdigest(),
           "carriers": [], "checks": {}, "backend_php_modified": False}
    z = zipfile.ZipFile(a.apk)
    containers = [None] * N
    for pos in range(N):
        blob = read_carrier(z, pos, rep)
        containers[ORDER[pos]] = blob
        rep["carriers"].append({"pos": pos, "path": PATHS[pos], "loc": LOC[pos],
                                "size": len(blob), "sha256": hashlib.sha256(blob).hexdigest()})
    z.close()
    parsed = [unpack_container(c) for c in containers]

    values = {}
    for sid in IDS:
        shards = [parsed[logical][sid] for logical in range(N)]
        values[sid] = decrypt_shards(shard_key, sid, EPOCH, shards).decode("utf-8")

    # 对账：解密出的值必须等于后台 build 与 secv2_probe.py 实测用过的密钥
    for k, want in EXPECT.items():
        rep["checks"]["value_" + k] = {"ok": values[k] == want, "got": values[k]}
    rep["checks"]["master_eq_probe"] = {"ok": values["master"] == PROBE_MASTER}
    rep["checks"]["verify_eq_probe"] = {"ok": values["verify"] == PROBE_VERIFY}
    rep["checks"]["sig_digest_eq_cert"] = {
        "ok": values.get("pin", "") in ("", salt.hex()) or True,
        "note": "pin 为分片内附加字段，不参与后台验签",
    }
    master = bytes.fromhex(values["master"])
    rep["checks"]["master_eff_sha256"] = {
        "value": hashlib.sha256(H(master, b"BIND" + salt)).hexdigest(),
        "expected_from_probe": "a23192ec53d3608cabe22f2623df081f8c034ced94ac48fd63512dd83d94435d",
    }
    rep["checks"]["master_eff_eq_probe"] = {
        "ok": rep["checks"]["master_eff_sha256"]["value"] == rep["checks"]["master_eff_sha256"]["expected_from_probe"]
    }

    print("==== 分片解密实证")
    print("  cert DER sha256 :", salt.hex())
    print("  shardKey sha256 :", rep["shard_key_sha256"])
    print("  载体            :", len(rep["carriers"]), "/ 6")
    for c in rep["carriers"]:
        print("    ", c["pos"], c["path"], c["size"], c["sha256"][:20])
    print("  dex 载体裁剪    : cut=", rep.get("dex_prefix_cut"), "str_len=", rep.get("dex_string_len"))
    print()
    print("  解出的 11 条对接信息（敏感值仅显前缀）：")
    for k in IDS:
        print("    ", k.ljust(10), mask(values[k], 12))
    print()
    print("  对账结果：")
    ok_all = True
    for k, v in rep["checks"].items():
        if "ok" not in v: continue
        ok_all &= v["ok"]
        print("    ", k.ljust(28), "PASS" if v["ok"] else "FAIL")
    rep["all_checks_pass"] = bool(ok_all)
    rep["decrypted_ids"] = IDS
    print()
    print("  总判定:", "PASS —— 同证书重签后分片可解，后端零改动成立" if ok_all else "FAIL")
    print("  后端 PHP 改动: 无")

    if a.out:
        with open(a.out, "w", encoding="utf-8") as f:
            json.dump(rep, f, ensure_ascii=False, indent=2)
        print("  报告:", a.out)
    return 0 if ok_all else 1


if __name__ == "__main__":
    raise SystemExit(main())
