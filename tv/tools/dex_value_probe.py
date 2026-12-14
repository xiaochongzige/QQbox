#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""解析 ShardDex.value() 的 dex 字节码，确认它返回的是常量哪个子串。"""
import base64, struct, zipfile

APK = r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02\交付\AVBox-CatTV对接梳理-v0.1\CatTV-TV-ARM32-v84-unsigned.apk"
d = zipfile.ZipFile(APK).read("classes10.dex")


def uleb(b, o):
    r = s = 0
    while True:
        x = b[o]; o += 1; r |= (x & 127) << s
        if not x & 128: return r, o
        s += 7


def u32(off): return struct.unpack_from("<I", d, off)[0]

string_cnt = u32(56)
string_off = u32(60)
type_off = u32(68)      # 0x44
proto_off = u32(76)     # 0x4c
method_off = u32(92)    # 0x5c
class_cnt = u32(96)     # 0x60
class_off = u32(100)    # 0x64


def string_at(i):
    p = u32(string_off + i * 4)
    _, p = uleb(d, p)
    e = d.find(b"\x00", p)
    return d[p:e].decode("utf-8", "replace")


strings = [string_at(i) for i in range(string_cnt)]
const = [s for s in strings if s.startswith("~p1w")][0]
print("const len", len(const), "prefix", repr(const[:8]))
for cut in (0, 4):
    s = const[cut:]
    s2 = s + "=" * ((4 - len(s) % 4) % 4)
    try:
        raw = base64.b64decode(s2, validate=False)
        print("  cut=%d b64len=%d raw=%d head=%s magic_ok=%s"
              % (cut, len(s), len(raw), raw[:6].hex(), raw[:2] == b"\xa7\x5c"))
    except Exception as e:
        print("  cut=%d b64len=%d ERROR %s" % (cut, len(s), e))

print()
print("==== ShardDex class_def / methods")
for i in range(class_cnt):
    o = class_off + i * 32
    class_idx, access, super_idx, iface_off, src_idx, ann_off, class_data, static_val = struct.unpack_from("<IIIIIIII", d, o)
    sidx = u32(type_off + class_idx * 4)
    desc = string_at(sidx)
    if "ShardDex" not in desc: continue
    print("  class", desc, "class_data_off", hex(class_data))
    q = class_data
    sf, q = uleb(d, q); inf, q = uleb(d, q); dm, q = uleb(d, q); vm, q = uleb(d, q)
    print("  static_fields", sf, "instance_fields", inf, "direct_methods", dm, "virtual_methods", vm)
    for k in range(sf + inf):
        _, q = uleb(d, q); _, q = uleb(d, q)
    midx = 0
    for k in range(dm + vm):
        diff, q = uleb(d, q); acc, q = uleb(d, q); code, q = uleb(d, q)
        midx += diff
        mo = method_off + midx * 8
        class_u16, proto_u16, name_idx = struct.unpack_from("<HHI", d, mo)
        name = string_at(name_idx)
        if not code:
            print("   method", name, "(abstract/no code)")
            continue
        regs, ins, outs, tries, dbg, isize = struct.unpack_from("<HHHHII", d, code)
        insns = struct.unpack_from("<" + "H" * isize, d, code + 16)
        print("   method", name, "code", hex(code), "regs", regs, "insns_size", isize)
        print("     units:", " ".join("%04x" % x for x in insns))
