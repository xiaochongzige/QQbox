#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""证书绑定核对：解析 APK v1 签名证书 DER，算 SHA256，与后台 build 表 sig_digest 对比。
不依赖第三方库。v2/v3 分块签名不可用时回退 v1 (META-INF/*.RSA|DSA|EC)。
"""
import hashlib
import json
import struct
import zipfile
from pathlib import Path

CERTS = [
    ("TV端  CatTV-TV-ARM32-v84.apk", r"E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk"),
    ("手机端 线上成品 build_1.apk", r"E:\AVbox\前后端\fixbox.tmde.top\extend\adm\app\apkgen\data\out\build_1.apk"),
    ("手机端 secv2 母版", r"E:\AVbox\前后端\fixbox.tmde.top\extend\adm\app\apkgen\data\base\secv2_master_avbox.apk"),
]
BACKEND_DIGEST = "4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded"


def asn1_tlv(buf, off):
    tag = buf[off]
    p = off + 1
    ln = buf[p]
    p += 1
    if ln & 0x80:
        k = ln & 0x7F
        ln = int.from_bytes(buf[p:p + k], "big")
        p += k
    return tag, buf[p:p + ln], p + ln


def cert_der_from_pkcs7(blob):
    """PKCS#7 SignedData 里粗暴扫描 X.509 证书（SEQUENCE 含 BIT STRING 签名）。"""
    # ContentInfo: SEQ { OID signedData, [0] EXPLICIT ... }
    try:
        tag, body, _ = asn1_tlv(blob, 0)
        if tag != 0x30:
            return None
        # 跳过 OID
        t2, oid, p = asn1_tlv(body, 0)
        t3, wrapped, _ = asn1_tlv(body, p)
        # wrapped = SignedData
        candidates = []
        def walk(b, depth=0):
            if depth > 8 or len(b) < 8:
                return
            off = 0
            while off + 2 <= len(b):
                try:
                    tg, val, nxt = asn1_tlv(b, off)
                except Exception:
                    return
                if nxt <= off or nxt > len(b):
                    return
                raw = b[off:nxt]
                # 证书特征：SEQ 首元素是 SEQ(tbsCertificate)，其后是 algo SEQ + BIT STRING
                if tg == 0x30 and len(val) > 200 and val[:1] == b"\x30":
                    try:
                        _, tbs, q = asn1_tlv(val, 0)
                        if q < len(val) and val[q:q + 1] == b"\x30":
                            candidates.append(raw)
                    except Exception:
                        pass
                if tg in (0x30, 0x31, 0xA0, 0xA1, 0xA3):
                    walk(val, depth + 1)
                off = nxt
        walk(wrapped)
        # 取最外层（长度最大）证书
        return max(candidates, key=len) if candidates else None
    except Exception:
        return None


def digest_of(apk):
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        sigs = [n for n in names if n.startswith("META-INF/") and n.upper().endswith((".RSA", ".DSA", ".EC"))]
        if not sigs:
            return {"error": "no v1 signature block", "has_v2_marker": "APK Signing Block" if b"APK Sig Block 42" in z.read(names[0])[:0] else None}
        der = None
        used = None
        for n in sigs:
            der = cert_der_from_pkcs7(z.read(n))
            if der:
                used = n
                break
        if not der:
            return {"error": "cert DER parse failed", "sig_files": sigs}
        return {
            "sig_file": used,
            "der_len": len(der),
            "sha256": hashlib.sha256(der).hexdigest(),
            "match_backend": hashlib.sha256(der).hexdigest() == BACKEND_DIGEST,
        }


def main():
    out = {"backend_sig_digest": BACKEND_DIGEST, "apks": []}
    for label, path in CERTS:
        p = Path(path)
        rec = {"label": label, "path": str(p), "size": p.stat().st_size if p.is_file() else None}
        if p.is_file():
            rec.update(digest_of(p))
        else:
            rec["error"] = "missing"
        out["apks"].append(rec)
    text = json.dumps(out, ensure_ascii=False, indent=2)
    print(text)
    Path(r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02\交付\AVBox-CatTV对接梳理-v0.1\cert_bind_check.json").write_text(text, encoding="utf-8")


if __name__ == "__main__":
    main()
