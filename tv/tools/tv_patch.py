#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
tv_patch.py — CatTV TV APK 分片载体注入 + 旧签名剥离（后端零改动方案的 S1）

只做两件事：
  1. 从手机端线上包 donor 中取出 6 个 secv2 分片载体，原样写入 TV APK；
  2. 剥离 TV APK 的 v1 签名文件与 APK Signing Block，产出待重签的 unsigned APK。

不动任何 PHP 文件。重签（v1+v2+v3）由 apksigner 完成，见 对接方案-后端零改动.md §5。

为什么第 5 个 dex 载体要改名：donor 里叫 classes8.dex，TV APK 自己也有
classes8.dex(15620B)，直接覆盖会破坏 TV 端原有类。改成 classes10.dex 后
Android 会按 classesN.dex 顺序额外加载，ShardDex 类可正常被找到。
"""
import argparse
import hashlib
import json
import os
import struct
import sys
import zipfile

# 手机端线上包实测的 6 个物理载体；顺序对应 ShardMeta.LOC 的排列顺序
DONOR_CARRIERS = [
    "assets/sec/a/n0.dat",
    "assets/fonts/n1.dat",
    "res/IT.dat",
    "assets/lib/arm64-v8a/libn3.so",
    "assets/cache/n4.dex",
    "classes8.dex",
]

# 注入到 TV APK 后的路径：仅 dex 载体改名
TARGET_CARRIERS = [
    "assets/sec/a/n0.dat",
    "assets/fonts/n1.dat",
    "res/IT.dat",
    "assets/lib/arm64-v8a/libn3.so",
    "assets/cache/n4.dex",
    "classes10.dex",
]

# v1 签名产物，重签时由 apksigner 重新生成
V1_SIG_FILES = ("META-INF/MANIFEST.MF", "META-INF/ANDROIDD.SF", "META-INF/ANDROIDD.RSA")

SIG_BLOCK_MAGIC = b"APK Sig Block 42"
V2_BLOCK_ID = 0x7109871A
V3_BLOCK_ID = 0xF05368C0

CERT_SHA256_EXPECTED = "4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded"


def sha256(b):
    return hashlib.sha256(b).hexdigest()


def cert_der_from_pem(path):
    s = open(path, encoding="utf-8").read()
    body = "".join(x for x in s.splitlines() if "CERTIFICATE" not in x)
    import base64
    return base64.b64decode(body)


def describe_signing_block(apk_path):
    """只读解析 APK Signing Block，返回块内 ID 列表；没有则返回空。"""
    with open(apk_path, "rb") as f:
        f.seek(-128, 2)
        tail = f.read(128)
    i = tail.find(b"PK\x05\x06")
    if i < 0:
        return {"present": False, "reason": "EOCD not found in last 128 bytes"}
    cd_off = struct.unpack_from("<I", tail, i + 16)[0]
    with open(apk_path, "rb") as f:
        f.seek(cd_off - 24)
        footer = f.read(24)
    if footer[8:24] != SIG_BLOCK_MAGIC:
        return {"present": False, "reason": "no APK Sig Block 42 magic"}
    size = struct.unpack_from("<Q", footer, 0)[0]
    start = cd_off - (size + 8)
    with open(apk_path, "rb") as f:
        f.seek(start)
        f.read(8)
        body = f.read(size)
    ids = []
    o = 0
    while o + 8 <= len(body):
        ln = struct.unpack_from("<Q", body, o)[0]
        if ln < 4 or o + 8 + ln > len(body):
            break
        ids.append({"id": hex(struct.unpack_from("<I", body, o + 8)[0]), "len": ln})
        o += 8 + ln
    return {"present": True, "block_start": start, "block_size": size, "pairs": ids}


def collect_carriers(donor):
    z = zipfile.ZipFile(donor)
    out = {}
    for p in DONOR_CARRIERS:
        if p not in z.namelist():
            raise SystemExit("[FATAL] donor 缺少分片载体: " + p)
        data = z.read(p)
        out[p] = data
    z.close()
    return out


def build_unsigned(tv, donor, out_path):
    carriers = collect_carriers(donor)
    src = zipfile.ZipFile(tv, "r")
    names = src.namelist()

    # 已存在的注入目标名做冲突检查（除了第 5 个 dex 载体，其余路径在 TV APK 中原本没有）
    inject = {}
    for i, target in enumerate(TARGET_CARRIERS):
        data = carriers[DONOR_CARRIERS[i]]
        if target in names:
            raise SystemExit("[FATAL] 目标路径已存在，拒绝覆盖: " + target)
        inject[target] = data

    tmp = out_path + ".tmp"
    skipped = []
    written = []
    with zipfile.ZipFile(tmp, "w", allowZip64=True) as dst:
        for info in src.infolist():
            n = info.filename
            if n in V1_SIG_FILES or (
                n.startswith("META-INF/") and n.upper().endswith((".SF", ".RSA", ".DSA", ".EC"))
            ):
                skipped.append(n)
                continue
            # 保留原压缩方式；APK 条目对齐由后续 zipalign 处理
            ni = zipfile.ZipInfo(n, date_time=info.date_time)
            ni.compress_type = info.compress_type
            ni.external_attr = info.external_attr
            ni.internal_attr = info.internal_attr
            ni.create_system = info.create_system
            ni.comment = info.comment
            ni.extra = b""  # 清掉可能带对齐填充的 extra，交给 zipalign 重建
            dst.writestr(ni, src.read(n))
            written.append(n)
        for n, data in inject.items():
            ni = zipfile.ZipInfo(n, date_time=(2026, 12, 14, 0, 0, 0))
            # dex 载体与 .dat/.so 一律 STORED，避免 apksigner 摘要与解压方式不一致
            ni.compress_type = zipfile.ZIP_STORED
            ni.external_attr = 0o644 << 16
            dst.writestr(ni, data)
            written.append(n)
    src.close()
    os.replace(tmp, out_path)
    return carriers, skipped, written


def main():
    ap = argparse.ArgumentParser(description="CatTV TV APK 分片注入 + 旧签名剥离")
    ap.add_argument("--tv", required=True, help="原 TV APK 路径")
    ap.add_argument("--donor", required=True, help="手机端线上包（分片来源）")
    ap.add_argument("--out", required=True, help="输出的 unsigned APK")
    ap.add_argument("--report", default="", help="输出 JSON 报告")
    ap.add_argument("--cert", default="", help="release.cert.pem，用于核验绑定值")
    a = ap.parse_args()

    for p in (a.tv, a.donor):
        if not os.path.isfile(p):
            raise SystemExit("[FATAL] 文件不存在: " + p)
    os.makedirs(os.path.dirname(os.path.abspath(a.out)), exist_ok=True)

    before = describe_signing_block(a.tv)
    carriers, skipped, written = build_unsigned(a.tv, a.donor, a.out)
    after = describe_signing_block(a.out)

    z = zipfile.ZipFile(a.out)
    injected = []
    for i, target in enumerate(TARGET_CARRIERS):
        d = z.read(target)
        injected.append({
            "src": DONOR_CARRIERS[i],
            "dst": target,
            "size": len(d),
            "sha256": sha256(d),
            "match_donor": d == carriers[DONOR_CARRIERS[i]],
        })
    z.close()

    cert_info = {"checked": False}
    if a.cert and os.path.isfile(a.cert):
        der = cert_der_from_pem(a.cert)
        h = sha256(der)
        cert_info = {
            "checked": True,
            "path": a.cert,
            "der_size": len(der),
            "sha256": h,
            "expected_sig_digest": CERT_SHA256_EXPECTED,
            "match_backend": h == CERT_SHA256_EXPECTED,
        }

    rep = {
        "source_tv": a.tv,
        "source_donor": a.donor,
        "output": a.out,
        "output_size": os.path.getsize(a.out),
        "entry_count": len(written),
        "signing_block_before": before,
        "signing_block_after": after,
        "v1_signature_files_removed": skipped,
        "injected_carriers": injected,
        "carrier_count": len(injected),
        "all_carriers_intact": all(x["match_donor"] for x in injected),
        "resign_certificate": cert_info,
        "backend_php_modified": False,
        "next_step": "zipalign -> apksigner sign (v1+v2+v3) -> apksigner verify --print-certs",
    }

    print("==== tv_patch 结果")
    print("  输出:", a.out, rep["output_size"], "bytes")
    print("  条目:", rep["entry_count"])
    print("  剥离 v1 签名文件:", skipped)
    print("  注入载体:", len(injected), "/ 6  全部一致:", rep["all_carriers_intact"])
    for x in injected:
        print("    ", x["dst"], x["size"], x["sha256"][:20], "match=" + str(x["match_donor"]))
    print("  Signing Block 注入前:", before.get("pairs"))
    print("  Signing Block 注入后:", after.get("present"), after.get("reason", ""))
    if cert_info["checked"]:
        print("  重签证书 SHA256:", cert_info["sha256"])
        print("  与后台 sig_digest 一致:", cert_info["match_backend"])
    print("  后端 PHP 改动: 无")

    if a.report:
        with open(a.report, "w", encoding="utf-8") as f:
            json.dump(rep, f, ensure_ascii=False, indent=2)
        print("  报告:", a.report)

    if not rep["all_carriers_intact"]:
        sys.exit("[FATAL] 分片字节不一致，注入失败")
    if after.get("present"):
        sys.exit("[FATAL] 旧 Signing Block 未剥离")


if __name__ == "__main__":
    main()
