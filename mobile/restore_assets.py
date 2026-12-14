# -*- coding: utf-8 -*-
"""把 assets-binary/*.b64 分卷还原成手机版二进制资产，并逐个校验 SHA256。

  python mobile/restore_assets.py
"""
import base64, hashlib, json, os, sys

ROOT = os.path.dirname(os.path.abspath(__file__))
QROOT = os.path.dirname(ROOT)
BDIR = os.path.join(ROOT, "assets-binary")


def main():
    m = json.load(open(os.path.join(BDIR, "manifest.json"), encoding="utf-8"))
    vols = {}
    for name in sorted(os.listdir(BDIR)):
        if name.endswith(".b64"):
            with open(os.path.join(BDIR, name), "r", encoding="ascii") as f:
                vols[name] = base64.b64decode(f.read())
    ok = bad = 0
    for rec in m["files"]:
        buf = bytearray()
        for p in rec["parts"]:
            name = "part-%02d.b64" % p["part"]
            buf.extend(vols[name][p["offset"]:p["offset"] + p["length"]])
        b = bytes(buf)
        if len(b) != rec["size"] or hashlib.sha256(b).hexdigest() != rec["sha256"]:
            print("[FAIL]", rec["path"])
            bad += 1
            continue
        out = os.path.join(QROOT, rec["path"].replace("/", os.sep))
        os.makedirs(os.path.dirname(out), exist_ok=True)
        with open(out, "wb") as f:
            f.write(b)
        ok += 1
    print("[RESTORE] ok=%d bad=%d volumes=%d" % (ok, bad, len(vols)))
    return 0 if bad == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
