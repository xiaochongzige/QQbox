# -*- coding: utf-8 -*-
"""组装 QQbox 仓库本地目录：TV 端 + 手机版源码 + 差异规则 + 移植/同步工具。"""
import os, zipfile, shutil, hashlib, json, base64, glob

W = r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02"
D = os.path.join(W, "交付", "AVBox-CatTV对接梳理-v0.1")
Q = os.path.join(W, "_QQbox")
MOBILE_ZIP = r"E:\AVbox\最新一套\AVBox_full_bundle_20261207_v4\frontend\AVBox_1.3.0-secv2_source.zip"
TV_SRC_ZIP = os.path.join(D, "TV端APK-源码.zip")
TEXT_EXT = {".kt", ".java", ".xml", ".kts", ".gradle", ".md", ".json", ".pro",
            ".yml", ".yaml", ".txt", ".properties", ".gitignore", ".glsl",
            ".js", ".html", ".css", ".sh", ".bat", ".svg", ".sql", ".ini",
            ".cfg", ".toml", ".py", ".r2bak"}


def sha(b):
    return hashlib.sha256(b).hexdigest()


def put(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)


def main():
    os.makedirs(Q, exist_ok=True)
    # 只重建 tv/ 与 mobile/；tools/、rules/、docs/ 由仓库自身脚本维护，避免被覆盖
    for sub in ("tv", "mobile"):
        p = os.path.join(Q, sub)
        if os.path.isdir(p):
            shutil.rmtree(p)
    stats = {}

    # ---- 1 TV 端：以固定源码包为骨架，再覆盖最新注入层与工具 ----
    with zipfile.ZipFile(TV_SRC_ZIP) as z:
        for n in z.namelist():
            if n.endswith("/"):
                continue
            put(os.path.join(Q, "tv", n.replace("/", os.sep)), z.read(n))
    ntv = len(glob.glob(os.path.join(Q, "tv", "**", "*"), recursive=True))
    for n in os.listdir(os.path.join(D, "tvsec")):
        put(os.path.join(Q, "tv", "src", "tvsec", n),
            open(os.path.join(D, "tvsec", n), "rb").read())
    # 工具：交付目录 + 工作区根目录 + 本轮新增抽验脚本
    tools = {}
    for base in [D, W, os.path.join(W, "_analysis")]:
        for p in glob.glob(os.path.join(base, "*.py")):
            n = os.path.basename(p)
            if n in ("build_qqbox.py", "sync_github.py"):
                continue
            if n not in tools:
                tools[n] = open(p, "rb").read()
    for n, b in tools.items():
        put(os.path.join(Q, "tv", "tools", n), b)
    # 最新编译报告 / 验收报告 / 方案 / 真机抽验 JSON
    for n in ["build_report.json", "验收报告.md", "对接方案-后端零改动.md",
              "manifest.json", "version_matrix.json", "hash_baseline.json"]:
        p = os.path.join(D, n)
        if os.path.isfile(p):
            put(os.path.join(Q, "tv", "docs", n), open(p, "rb").read())
    for n in os.listdir(os.path.join(D, "evidence")):
        if n.endswith(".json") or n.startswith("logcat_"):
            put(os.path.join(Q, "tv", "docs", "evidence", n),
                open(os.path.join(D, "evidence", n), "rb").read())
    for n in ["tv_grid_01_setting.png", "tv_grid_02_no_input.png",
              "tv_grid_03_bottom.png", "tv_sections_10_my_vip.png"]:
        p = os.path.join(D, "evidence", n)
        if os.path.isfile(p):
            put(os.path.join(Q, "tv", "docs", "evidence", n), open(p, "rb").read())
    stats["tv_skeleton_entries"] = ntv
    stats["tv_java"] = len(os.listdir(os.path.join(Q, "tv", "src", "tvsec")))
    stats["tv_tools"] = len(tools)

    # ---- 2 手机版：988 个文本源码 + 48 个二进制分卷 + 逐文件清单 ----
    z = zipfile.ZipFile(MOBILE_ZIP)
    infos = [i for i in z.infolist() if not i.is_dir()]
    text_items, bin_items = [], []
    for i in infos:
        ext = os.path.splitext(i.filename)[1].lower()
        (text_items if ext in TEXT_EXT or ext == "" else bin_items).append(i)
    for i in text_items:
        b = z.read(i)
        rel = i.filename[len("AVBox/"):] if i.filename.startswith("AVBox/") else i.filename
        put(os.path.join(Q, "mobile", "AVBox", rel.replace("/", os.sep)), b)

    # 二进制按 1 MiB 原始字节切卷，base64 文本入库，附 manifest 供还原
    VOL = 1024 * 1024
    parts, cur, cur_len, part_no = [], bytearray(), 0, 1
    manifest = []
    for i in bin_items:
        b = z.read(i)
        rel = i.filename[len("AVBox/"):] if i.filename.startswith("AVBox/") else i.filename
        rec = {"path": "mobile/AVBox/" + rel.replace(os.sep, "/"),
               "size": len(b), "sha256": sha(b), "parts": []}
        off = 0
        while off < len(b):
            take = min(VOL - cur_len, len(b) - off)
            cur.extend(b[off:off + take])
            cur_len += take
            rec["parts"].append({"part": part_no, "offset": len(cur) - take, "length": take})
            off += take
            if cur_len == VOL:
                parts.append(("assets-binary/part-%02d.b64" % part_no,
                              base64.b64encode(bytes(cur)).decode("ascii")))
                part_no += 1
                cur, cur_len = bytearray(), 0
        manifest.append(rec)
    if cur_len:
        parts.append(("assets-binary/part-%02d.b64" % part_no,
                      base64.b64encode(bytes(cur)).decode("ascii")))
    for rel, s in parts:
        put(os.path.join(Q, "mobile", rel.replace("/", os.sep)), s.encode("ascii"))
    put(os.path.join(Q, "mobile", "assets-binary", "manifest.json"),
        json.dumps({"source_zip": os.path.basename(MOBILE_ZIP),
                    "volume_bytes": VOL, "files": manifest},
                   ensure_ascii=False, indent=2).encode("utf-8"))

    listing = [{"path": i.filename, "size": i.file_size, "sha256": sha(z.read(i))}
               for i in infos]
    put(os.path.join(Q, "mobile", "源码包清单.json"),
        json.dumps({"source_zip": os.path.basename(MOBILE_ZIP),
                    "zip_sha256": sha(open(MOBILE_ZIP, "rb").read()),
                    "entries": len(infos), "text": len(text_items),
                    "binary": len(bin_items), "files": listing},
                   ensure_ascii=False, indent=2).encode("utf-8"))
    stats["mobile_text"] = len(text_items)
    stats["mobile_binary"] = len(bin_items)
    stats["mobile_volumes"] = len(parts)

    print(json.dumps(stats, ensure_ascii=False, indent=2))
    total = sum(len(open(os.path.join(r, f), "rb").read())
                for r, ds, fs in os.walk(Q) for f in fs)
    print("QQbox files", sum(len(fs) for r, ds, fs in os.walk(Q)), "bytes", total)


if __name__ == "__main__":
    main()
