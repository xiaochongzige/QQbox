# -*- coding: utf-8 -*-
"""手机端源码改动后同步 mobile/源码包清单.json（SHA256 对账表）。

清单口径：path 相对 mobile/，值为工作区文件的原始字节（与 zip 内一致）。
每次改完源码跑一次，保证清单 + 分卷二进制还原 = 完整源码。
"""
import hashlib
import json
import os

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOBILE = os.path.join(REPO, "mobile")
MF = os.path.join(MOBILE, "源码包清单.json")


def sha(b):
    return hashlib.sha256(b).hexdigest()


def main():
    d = json.load(open(MF, encoding="utf-8"))
    files = d["files"]
    by_path = {f["path"]: f for f in files}

    # 1) 重算已入库文本文件的实际哈希（覆盖本次与历次源码改动）
    changed = []
    for f in files:
        p = os.path.join(MOBILE, f["path"])
        if not os.path.isfile(p):
            continue
        b = open(p, "rb").read()
        if len(b) != f["size"] or sha(b) != f["sha256"]:
            changed.append((f["path"], f["size"], len(b)))
            f["size"] = len(b)
            f["sha256"] = sha(b)
    print("[UPDATED] %d 个已入库文件内容变化" % len(changed))
    for c in changed:
        print("   %s  %d -> %d B" % c)

    # 2) 新增 keep.xml（shrinkResources 保留分片载体的关键修复）
    keep_rel = "AVBox/app/src/main/res/raw/keep.xml"
    keep_abs = os.path.join(MOBILE, keep_rel)
    if os.path.isfile(keep_abs) and keep_rel not in by_path:
        b = open(keep_abs, "rb").read()
        # 追加到末尾，保持原有 zip 顺序，避免整份清单重排产生噪音 diff
        files.append({"path": keep_rel, "size": len(b), "sha256": sha(b)})
        print("[ADDED]", keep_rel, len(b), "B")

    # 3) 计数：binary 为分卷还原文件数，text 为其余文本文件数
    bin_paths = set()
    mfv = os.path.join(MOBILE, "assets-binary", "manifest.json")
    if os.path.isfile(mfv):
        for e in json.load(open(mfv, encoding="utf-8"))["files"]:
            bin_paths.add(e["path"].replace("mobile/", ""))
    d["entries"] = len(files)
    d["binary"] = len([f for f in files if f["path"] in bin_paths])
    d["text"] = d["entries"] - d["binary"]
    with open(MF, "w", encoding="utf-8") as f:
        json.dump(d, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print("[SUMMARY] entries=%d text=%d binary=%d" % (d["entries"], d["text"], d["binary"]))

    # 4) 全量对账：清单里每个文件都能在 mobile/ 找到且哈希一致
    bad = []
    for f in files:
        p = os.path.join(MOBILE, f["path"])
        if not os.path.isfile(p):
            bad.append((f["path"], "missing"))
        else:
            b = open(p, "rb").read()
            if len(b) != f["size"] or sha(b) != f["sha256"]:
                bad.append((f["path"], "hash"))
    print("[VERIFY] %d/%d 匹配, bad=%d" % (len(files) - len(bad), len(files), len(bad)))
    for x in bad[:10]:
        print("   [BAD]", x)
    return 0 if not bad else 1


if __name__ == "__main__":
    raise SystemExit(main())
