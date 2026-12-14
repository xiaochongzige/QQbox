#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""解析 binary AndroidManifest.xml 的字符串池，取 package / application / 入口 activity。"""
import json
import struct
import zipfile
from pathlib import Path

APK = r"E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk"
OUT = Path(r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02\交付\AVBox-CatTV对接梳理-v0.1\tv_manifest.json")

b = zipfile.ZipFile(APK).read("AndroidManifest.xml")
typ, hdr_sz = struct.unpack_from("<HH", b, 8)
strCount, styleCount, flags, strStart, styleStart = struct.unpack_from("<IIIII", b, 8 + 8)
utf8 = bool(flags & 0x100)
offs = [struct.unpack_from("<I", b, 8 + 28 + 4 * i)[0] for i in range(strCount)]


def rd(o):
    q = 8 + strStart + o
    if utf8:
        n = b[q]; q += 1
        if n & 0x80:
            n = ((n & 0x7F) << 8) | b[q]; q += 1
        m = b[q]; q += 1
        if m & 0x80:
            m = ((m & 0x7F) << 8) | b[q]; q += 1
        return b[q:q + m].decode("utf-8", "replace")
    n = struct.unpack_from("<H", b, q)[0]; q += 2
    if n & 0x8000:
        n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", b, q)[0]; q += 2
    return b[q:q + n * 2].decode("utf-16-le", "replace")


S = [rd(o) for o in offs]

# 逐 chunk 解析 XML 节点，拿到属性名/值对
pos = 8 + hdr_sz
nodes = []
cur = {}
NS = 0x0102
while pos + 8 <= len(b):
    ct, cs = struct.unpack_from("<HI", b, pos) if False else struct.unpack_from("<HH", b, pos)
    size = struct.unpack_from("<I", b, pos + 4)[0]
    if size < 8:
        break
    if ct == 0x0102:  # START_ELEMENT
        ns_off, name_off = struct.unpack_from("<II", b, pos + 16)
        attr_start = struct.unpack_from("<H", b, pos + 24)[0]
        attr_size = struct.unpack_from("<H", b, pos + 26)[0]
        attr_count = struct.unpack_from("<H", b, pos + 28)[0]
        tag = S[name_off] if name_off < len(S) else ""
        attrs = {}
        ap = pos + 16 + attr_start
        for i in range(attr_count):
            a_ns, a_name, a_raw, a_typ, a_data = struct.unpack_from("<IIIHI", b, ap + i * attr_size)
            key = S[a_name] if a_name < len(S) else f"#{a_name}"
            val = (S[a_raw] if a_raw < len(S) else "") if a_typ == 0x03 else a_data
            attrs[key] = val
        if tag in ("manifest", "application", "activity", "activity-alias", "provider", "meta-data", "uses-feature"):
            nodes.append({"tag": tag, "attrs": attrs})
    elif ct == 0x0103:
        pass
    pos += size

res = {"string_count": strCount, "utf8": utf8, "nodes": nodes}
text = json.dumps(res, ensure_ascii=False, indent=2)
OUT.write_text(text, encoding="utf-8")
print("string_count=", strCount, "utf8=", utf8, "nodes=", len(nodes))
for n in nodes:
    a = n["attrs"]
    keep = {k: v for k, v in a.items() if k in (
        "package", "versionCode", "versionName", "name", "label", "exported", "value",
        "android:name", "android:versionCode", "android:versionName", "android:label",
        "android:value", "android:required", "android:authorities")}
    print(n["tag"], json.dumps(keep, ensure_ascii=False)[:300])
