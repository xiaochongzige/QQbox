# -*- coding: utf-8 -*-
"""清掉 com.fongmi.android.tv.App 的 onCreate / attachBaseContext 的 ACC_FINAL。

R8 把原 App 的生命周期方法都标成 final，导致子类无法覆盖；
清掉 0x10 位后，tvsec.SecApplication extends App 才能覆盖 onCreate。
改动仅是 class_data 里几个 uleb128 字节，随后重算 dex SHA1 signature 与 adler32
checksum（ART 校验这两项），不动任何字节码、不动其它类。

用法: python dex_unfinal.py <in.dex> <out.dex> [--report <json>]
"""
import sys, os, json, struct, hashlib, zlib

ACC_FINAL = 0x10
TARGET_CLASS = "Lcom/fongmi/android/tv/App;"
TARGET_NAMES = {"onCreate", "attachBaseContext"}


def uleb(b, o):
    r = s = 0
    start = o
    while True:
        x = b[o]; o += 1
        r |= (x & 127) << s
        if not x & 128:
            return r, o, o - start
        s += 7


def put_uleb(b, o, v, nbytes):
    """把 v 写成恰好 nbytes 字节的 uleb128（高位补 0x80 链），长度不变才能原地改。"""
    out = bytearray()
    x = v
    while True:
        out.append(x & 0x7f)
        x >>= 7
        if x == 0:
            break
    while len(out) < nbytes:
        out[-1] |= 0x80
        out.append(0)
    if len(out) != nbytes:
        raise ValueError("uleb length changed: %d -> %d" % (nbytes, len(out)))
    b[o:o + nbytes] = bytes(out)


def parse(d):
    u32 = lambda o: struct.unpack_from("<I", d, o)[0]
    s_n, s_o = u32(56), u32(60)
    t_n, t_o = u32(64), u32(68)
    m_n, m_o = u32(88), u32(92)
    c_n, c_o = u32(96), u32(100)

    def sstr(i):
        q = u32(s_o + i * 4); _, q, _ = uleb(d, q)
        e = d.find(b"\x00", q)
        return d[q:e].decode("utf-8", "replace")

    def tstr(i):
        return sstr(u32(t_o + i * 4))

    # method_ids -> (class, name)
    methods = {}
    targets = set()
    for i in range(m_n):
        off = m_o + i * 8
        ci = struct.unpack_from("<H", d, off)[0]
        ni = u32(off + 4)
        cls, name = tstr(ci), sstr(ni)
        methods[i] = (cls, name)
        if cls == TARGET_CLASS and name in TARGET_NAMES:
            targets.add(i)

    # 全量遍历 class_data，定位每个 method 的 access_flags uleb 位置
    found = []
    scanned = 0
    for c in range(c_n):
        ci, acc, sup, iface, src, ann, cdata, sv = struct.unpack_from("<IIIIIIII", d, c_o + c * 32)
        if not cdata:
            continue
        q = cdata
        sf, q, _ = uleb(d, q)
        inf, q, _ = uleb(d, q)
        dm, q, _ = uleb(d, q)
        vm, q, _ = uleb(d, q)
        for _ in range(sf + inf):
            _, q, _ = uleb(d, q)
            _, q, _ = uleb(d, q)
        idx = 0
        for k in range(dm + vm):
            # dex 规范：direct_methods 与 virtual_methods 是两个独立数组，
            # 各自的 method_idx_diff 都从 0 开始累加；延续累加会串到别的类去。
            if k == dm:
                idx = 0
            diff, q, _ = uleb(d, q)
            flags_at = q
            af, q, nb = uleb(d, q)
            _, q, _ = uleb(d, q)
            idx += diff
            scanned += 1
            if idx in targets:
                cls, name = methods[idx]
                found.append({"method_idx": idx, "class": cls, "name": name,
                              "flags_off": flags_at, "flags": af, "nbytes": nb,
                              "final": bool(af & ACC_FINAL)})
    return targets, found, scanned, len(methods)


def main():
    inp, outp = sys.argv[1], sys.argv[2]
    rep = sys.argv[4] if len(sys.argv) > 4 and sys.argv[3] == "--report" else None
    b = bytearray(open(inp, "rb").read())
    targets, found, scanned, mcount = parse(b)
    print("method_ids", mcount, "encoded_methods scanned", scanned)
    print("target method_idx", sorted(targets))
    for f in found:
        print("  %-20s flags=%s final=%s off=%s nbytes=%d" %
              (f["name"], hex(f["flags"]), f["final"], hex(f["flags_off"]), f["nbytes"]))

    patched = []
    for f in found:
        if not f["final"]:
            continue
        new = f["flags"] & ~ACC_FINAL
        put_uleb(b, f["flags_off"], new, f["nbytes"])
        patched.append({"name": f["name"], "off": f["flags_off"],
                        "old": hex(f["flags"]), "new": hex(new)})
    if not patched:
        raise SystemExit("no final target found -- nothing patched")

    sig_before = bytes(b[12:32])
    # dex signature = SHA1(bytes[32:]); checksum = adler32(bytes[12:])
    b[12:32] = hashlib.sha1(bytes(b[32:])).digest()
    b[8:12] = struct.pack("<I", zlib.adler32(bytes(b[12:])) & 0xffffffff)
    open(outp, "wb").write(bytes(b))

    chk = parse(bytes(b))
    still_final = [x for x in chk[1] if x["final"]]
    print("patched", patched)
    print("signature", sig_before.hex(), "->", bytes(b[12:32]).hex())
    print("remaining final targets", len(still_final))
    print("wrote", outp, len(b))
    if rep:
        json.dump({"patched": patched, "target_method_idx": sorted(targets),
                   "encoded_methods_scanned": scanned,
                   "dex_sha1": bytes(b[12:32]).hex(),
                   "size": len(b), "remaining_final": still_final},
                  open(rep, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    if still_final:
        raise SystemExit("unfinal failed")


if __name__ == "__main__":
    main()
