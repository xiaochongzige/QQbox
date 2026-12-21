# -*- coding: utf-8 -*-
"""从 mobile/assets-binary/part-XX.b64 分卷还原手机版二进制资产。

manifest.json 记录 29 个二进制文件的分卷编号、卷内偏移、长度与 SHA256。
18 个 .b64 卷为纯 Base64（无换行），每卷解码后 1 MiB，最后一卷 755886 B。

    python mobile/restore_assets.py --verify-only   # 只校验，不写文件
    python mobile/restore_assets.py                 # 还原到仓库内 mobile/AVBox/
    python mobile/restore_assets.py --out DIR      # 还原到隔离目录（不动仓库）

路径一律相对仓库根或由参数/环境变量给出，不含本机绝对路径。
"""
import argparse
import base64
import hashlib
import json
import os
import sys

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(REPO, "mobile", "assets-binary")
MANIFEST = os.path.join(ASSETS, "manifest.json")


def load_volumes(assets):
    """按 part-XX.b64 顺序解码，返回 {卷号: bytes}。"""
    out = {}
    names = sorted(n for n in os.listdir(assets) if n.startswith("part-") and n.endswith(".b64"))
    if not names:
        raise SystemExit("no part-*.b64 found in " + assets)
    mf = json.load(open(os.path.join(assets, "manifest.json"), encoding="utf-8"))
    vol = mf.get("volume_bytes", 1048576)
    last = int(names[-1][len("part-"):-len(".b64")])
    for n in names:
        idx = int(n[len("part-"):-len(".b64")])
        with open(os.path.join(assets, n), "rb") as f:
            raw = base64.b64decode(f.read(), validate=True)
        if idx < last and len(raw) != vol:
            raise SystemExit("volume %s decoded %d bytes, expected %d" % (n, len(raw), vol))
        out[idx] = raw
    return out, mf


def assemble(entry, volumes):
    buf = []
    for q in entry["parts"]:
        v = volumes.get(q["part"])
        if v is None:
            raise SystemExit("part %s missing for %s" % (q["part"], entry["path"]))
        chunk = v[q["offset"]:q["offset"] + q["length"]]
        if len(chunk) != q["length"]:
            raise SystemExit("short chunk for %s part %s" % (entry["path"], q["part"]))
        buf.append(chunk)
    return b"".join(buf)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--assets", default=ASSETS, help="分卷目录（含 manifest.json）")
    ap.add_argument("--out", default=REPO, help="输出根；manifest 内 path 相对该根")
    ap.add_argument("--verify-only", action="store_true", help="只做 SHA256/长度校验，不落盘")
    a = ap.parse_args()

    volumes, mf = load_volumes(a.assets)
    total = sum(len(v) for v in volumes.values())
    print("[VOLUMES] %d 卷, 解码合计 %d B, volume_bytes=%s"
          % (len(volumes), total, mf.get("volume_bytes")))

    ok, bad = 0, []
    written = 0
    for e in mf["files"]:
        data = assemble(e, volumes)
        h = hashlib.sha256(data).hexdigest()
        if len(data) != e["size"] or h != e["sha256"]:
            bad.append((e["path"], len(data), e["size"], h[:12], e["sha256"][:12]))
            continue
        ok += 1
        if not a.verify_only:
            dst = os.path.join(a.out, e["path"].replace("/", os.sep))
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            with open(dst, "wb") as f:
                f.write(data)
            written += 1
        print("[OK] %-90s %9d B" % (e["path"], len(data)))

    print("[SUMMARY] files=%d ok=%d bad=%d written=%d total=%d B"
          % (len(mf["files"]), ok, len(bad), written, sum(e["size"] for e in mf["files"])))
    for b in bad:
        print("[BAD]", b)
    return 0 if not bad and ok == len(mf["files"]) else 1


if __name__ == "__main__":
    sys.exit(main())
