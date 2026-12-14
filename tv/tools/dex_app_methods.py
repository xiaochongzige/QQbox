# -*- coding: utf-8 -*-
"""Dump methods of com.fongmi.android.tv.App from a dex (access flags + names)."""
import zipfile, struct, sys

APK = sys.argv[1] if len(sys.argv) > 1 else r"E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk"
d = zipfile.ZipFile(APK).read("classes.dex")
u32 = lambda o: struct.unpack_from("<I", d, o)[0]


def uleb(o):
    r = s = 0
    while True:
        x = d[o]; o += 1; r |= (x & 127) << s
        if not x & 128: return r, o
        s += 7


s_n, s_o = u32(56), u32(60)
t_n, t_o = u32(64), u32(68)
p_n, p_o = u32(72), u32(76)
m_n, m_o = u32(88), u32(92)
c_n, c_o = u32(96), u32(100)


def sstr(i):
    q = u32(s_o + i * 4); _, q = uleb(q)
    e = d.find(b"\x00", q)
    return d[q:e].decode("utf-8", "replace")


def tstr(i): return sstr(u32(t_o + i * 4))


def proto_str(i):
    off = p_o + i * 12
    ret = tstr(u32(off + 4))
    params_off = u32(off + 8)
    # params_off == 0 表示该原型无参数，没有 type_list
    cnt = u32(params_off) if params_off else 0
    # type_list = uint size + ushort type_idx[]，每项 2 字节
    ps = [tstr(struct.unpack_from("<H", d, params_off + 4 + 2 * k)[0]) for k in range(cnt)]
    return "(" + "".join(ps) + ")" + ret


def method_str(i):
    off = m_o + i * 8
    cls = tstr(struct.unpack_from("<H", d, off)[0])
    pro = proto_str(struct.unpack_from("<H", d, off + 2)[0])
    name = sstr(u32(off + 4))
    return cls, name, pro


print("class_defs", c_n, "methods", m_n)
for i in range(c_n):
    ci, acc, sup, iface, src, ann, cdata, sv = struct.unpack_from("<IIIIIIII", d, c_o + i * 32)
    desc = tstr(ci)
    if desc != "Lcom/fongmi/android/tv/App;":
        continue
    print("class", desc, "access", hex(acc), "super", tstr(sup))
    q = cdata
    sf, q = uleb(q); inf, q = uleb(q); dm, q = uleb(q); vm, q = uleb(q)
    print("  static_fields", sf, "instance_fields", inf, "direct_methods", dm, "virtual_methods", vm)
    # class_data_item 顺序：static_fields / instance_fields / direct_methods / virtual_methods
    # 每个 encoded_field 是 2 个 uleb，必须先跳过，否则会把字段数据当成方法读
    for _ in range(sf + inf):
        _, q = uleb(q)
        _, q = uleb(q)
    idx = 0
    rows = []
    for k in range(dm + vm):
        flags_at = q
        diff, q = uleb(q); aflags, q = uleb(q); code, q = uleb(q)
        idx += diff
        cls, name, pro = method_str(idx)
        rows.append((("D" if k < dm else "V"), hex(aflags), bool(aflags & 0x10),
                     name, pro, hex(code), hex(flags_at)))
    for r in rows:
        print("   %s flags=%-8s final=%-5s %-24s %-40s code=%s flags_off=%s" % r)
