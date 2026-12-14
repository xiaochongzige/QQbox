# -*- coding: utf-8 -*-
"""Read / patch the <application android:name="..."> of a binary AndroidManifest.xml.

AXML chunk layout is offset-free except inside the string pool: every chunk after
the pool references strings by index, so appending a string and growing the pool
chunk is safe — later chunks are copied verbatim.
"""
import struct, sys, argparse, zipfile, os, shutil

T_STRING_POOL = 0x0001
T_START_ELEMENT = 0x0102
ANDROID_NS = "http://schemas.android.com/apk/res/android"


class Axml(object):
    def __init__(self, b):
        self.b = bytearray(b)
        b = self.b
        typ, hs, total = struct.unpack_from("<HHI", b, 0)
        assert typ == 0x0003, "not an XML chunk: %04x" % typ
        self.chunks = []
        o = hs
        while o + 8 <= len(b):
            t, h, s = struct.unpack_from("<HHI", b, o)
            if s < 8 or o + s > len(b):
                raise ValueError("bad chunk at %d: type=%04x size=%d" % (o, t, s))
            self.chunks.append({"off": o, "type": t, "hs": h, "size": s, "data": bytes(b[o:o + s])})
            o += s
        self.tail = bytes(b[o:])
        self._parse_pool()

    def _parse_pool(self):
        c = next(c for c in self.chunks if c["type"] == T_STRING_POOL)
        d = c["data"]
        self.pool_chunk = c
        (self.str_count, self.style_count, self.flags,
         self.str_start, self.style_start) = struct.unpack_from("<IIIII", d, 8)
        self.utf8 = bool(self.flags & 0x100)
        self.offsets = [struct.unpack_from("<I", d, 28 + 4 * i)[0] for i in range(self.str_count)]
        self.strings = [self._read(d, self.str_start + o) for o in self.offsets]

    def _read(self, d, q):
        if self.utf8:
            n = d[q]; q += 1
            if n & 0x80: n = ((n & 0x7f) << 8) | d[q]; q += 1
            m = d[q]; q += 1
            if m & 0x80: m = ((m & 0x7f) << 8) | d[q]; q += 1
            return d[q:q + m].decode("utf-8", "replace")
        n = struct.unpack_from("<H", d, q)[0]; q += 2
        if n & 0x8000:
            n = ((n & 0x7fff) << 16) | struct.unpack_from("<H", d, q)[0]; q += 2
        return d[q:q + n * 2].decode("utf-16-le", "replace")

    def _encode(self, s):
        if self.utf8:
            raw = s.encode("utf-8")
            # single-byte length prefixes are enough for class names
            return bytes([len(s), len(raw)]) + raw + b"\x00"
        raw = s.encode("utf-16-le")
        return struct.pack("<H", len(s)) + raw + b"\x00\x00"

    def add_string(self, s):
        if s in self.strings:
            return self.strings.index(s)
        d = self.pool_chunk["data"]
        # string data lives from str_start to style_start (or chunk end)
        data_end = self.style_start if self.style_start else self.pool_chunk["size"]
        body = bytes(d[self.str_start:data_end])
        new_off = data_end - self.str_start
        enc = self._encode(s)
        new_hs = 28
        new_count = self.str_count + 1
        new_str_start = new_hs + 4 * (new_count + self.style_count)
        # rebuild offsets array (relative to str_start)
        offs = self.offsets + [new_off]
        head = struct.pack("<HHI", T_STRING_POOL, new_hs, 0)
        meta = struct.pack("<IIIII", new_count, self.style_count, self.flags,
                           new_str_start, self.style_start)
        arr = b"".join(struct.pack("<I", x) for x in offs)
        if self.style_count:
            # style offsets sit between string offsets and string data
            style_arr = bytes(d[28 + 4 * self.str_count:28 + 4 * (self.str_count + self.style_count)])
            arr += style_arr
        padding = b"\x00" * (new_str_start - (len(head) + len(meta) + len(arr)))
        data = head + meta + arr + padding + body + enc
        data += b"\x00" * ((4 - len(data) % 4) % 4)
        data = bytearray(data)
        struct.pack_into("<I", data, 4, len(data))
        self.pool_chunk["data"] = bytes(data)
        self.pool_chunk["size"] = len(data)
        self.offsets = offs
        self.str_count = new_count
        self.str_start = new_str_start
        self.strings.append(s)
        return new_count - 1

    def build(self):
        out = bytearray(self.b[:self.chunks[0]["off"]])
        for c in self.chunks:
            out += c["data"]
        out += self.tail
        struct.pack_into("<I", out, 4, len(out))
        return bytes(out)

    def start_elements(self):
        for c in self.chunks:
            if c["type"] != T_START_ELEMENT:
                continue
            d = bytearray(c["data"])
            ns, name = struct.unpack_from("<II", d, 16)
            attr_start, attr_size, attr_count, id_i, class_i, style_i = struct.unpack_from("<HHHHHH", d, 24)
            attrs = []
            for i in range(attr_count):
                # attributeStart is relative to ResXMLTree_attrExt (chunk offset 16)
                q = 16 + attr_start + i * attr_size
                a_ns, a_name, raw, sz, res0, dtype, data = struct.unpack_from("<IIIHBBI", d, q)
                attrs.append({"q": q, "ns": a_ns, "name": a_name, "raw": raw,
                              "dtype": dtype, "data": data,
                              "ns_s": self.strings[a_ns] if a_ns != 0xffffffff else "",
                              "name_s": self.strings[a_name] if a_name != 0xffffffff else "",
                              "raw_s": self.strings[raw] if raw != 0xffffffff else "",
                              "val_s": self.strings[data] if dtype == 0x03 and data != 0xffffffff else ""})
            yield c, (self.strings[name] if name != 0xffffffff else ""), attrs

    def app_name(self):
        for c, elem, attrs in self.start_elements():
            if elem == "application":
                for a in attrs:
                    if a["name_s"] == "name" and a["ns_s"] == ANDROID_NS:
                        return c, a, a["val_s"] or a["raw_s"]
        return None, None, None

    def set_app_name(self, cls):
        c, a, old = self.app_name()
        if c is None:
            raise RuntimeError("no <application> element")
        if a is None:
            raise RuntimeError("<application> has no android:name (cannot extend)")
        idx = self.add_string(cls)
        d = bytearray(c["data"])
        struct.pack_into("<I", d, a["q"] + 8, idx)          # rawValue
        struct.pack_into("<I", d, a["q"] + 16, idx)         # typedValue.data
        c["data"] = bytes(d)
        return old, cls, idx


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apk", required=True)
    ap.add_argument("--set-app", default="")
    ap.add_argument("--out-apk", default="")
    ap.add_argument("--dump", default="")
    args = ap.parse_args()

    with zipfile.ZipFile(args.apk) as z:
        b = z.read("AndroidManifest.xml")
    ax = Axml(b)
    print("chunks:", len(ax.chunks), "strings:", ax.str_count, "utf8:", ax.utf8,
          "pool size:", ax.pool_chunk["size"])
    c, a, name = ax.app_name()
    print("application android:name =", repr(name))
    if a: print("  attribute:", {k: a[k] for k in ("name_s", "ns_s", "raw_s", "val_s", "dtype", "data")})

    if args.dump:
        with open(args.dump, "w", encoding="utf-8") as f:
            for c2, elem, attrs in ax.start_elements():
                f.write("<%s>\n" % elem)
                for x in attrs:
                    f.write("   %s:%s = %s (dtype=%02x data=%08x)\n" %
                            (x["ns_s"].rsplit("/", 1)[-1], x["name_s"], x["val_s"] or x["raw_s"],
                             x["dtype"], x["data"]))
        print("dump ->", args.dump)

    if args.set_app:
        old, new, idx = ax.set_app_name(args.set_app)
        print("SET %s -> %s (string idx %d)" % (old, new, idx))
        out = ax.build()
        # verify round-trip in memory
        ax2 = Axml(out)
        print("roundtrip name =", repr(ax2.app_name()[2]), "strings =", ax2.str_count)
        if not args.out_apk:
            raise SystemExit("--out-apk required with --set-app")
        tmp = args.out_apk + ".tmp"
        shutil.copyfile(args.apk, tmp)
        # replace the manifest entry in the zip by rebuilding it (atomic)
        with zipfile.ZipFile(tmp) as zin:
            items = [(i, zin.read(i.filename)) for i in zin.infolist()]
        with zipfile.ZipFile(args.out_apk, "w") as zout:
            for i, data in items:
                if i.filename == "AndroidManifest.xml":
                    data = out
                zi = zipfile.ZipInfo(i.filename, i.date_time)
                zi.compress_type = i.compress_type
                zi.external_attr = i.external_attr
                zi.internal_attr = i.internal_attr
                zi.create_system = i.create_system
                zout.writestr(zi, data)
        os.remove(tmp)
        print("wrote", args.out_apk, os.path.getsize(args.out_apk))


if __name__ == "__main__":
    main()
