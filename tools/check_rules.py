# -*- coding: utf-8 -*-
"""规则自检：规则表完整性、基线四态、二开文件入仓覆盖率、注入层与证书绑定。

  python tools/check_rules.py [--root .] [--json docs/规则自检.json]
"""
import argparse, json, os, sys

REQUIRED = {"id", "side", "kind", "paths", "diff", "docking_rule",
            "on_upstream_change", "replay", "verify"}
ACTIONS = {"SAFE", "REVIEW", "PORT"}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=".")
    ap.add_argument("--rules", default="rules/upstream_diff_rules.json")
    ap.add_argument("--baseline", default="rules/upstream_baseline.json")
    ap.add_argument("--json", default="")
    a = ap.parse_args()
    R = json.load(open(os.path.join(a.root, a.rules), encoding="utf-8"))
    B = json.load(open(os.path.join(a.root, a.baseline), encoding="utf-8"))
    rules = R["rules"]
    checks = []

    def ck(name, ok, detail=""):
        checks.append({"check": name, "ok": bool(ok), "detail": detail})

    ids = [r["id"] for r in rules]
    ck("规则 ID 唯一", len(ids) == len(set(ids)), "%d 条规则" % len(ids))
    ck("规则字段齐全", all(REQUIRED.issubset(r) for r in rules),
       "缺字段: %s" % [r["id"] for r in rules if not REQUIRED.issubset(r)])
    ck("处置口径合法", all(r["on_upstream_change"] in ACTIONS for r in rules),
       str(sorted({r["on_upstream_change"] for r in rules})))
    ck("每条规则有路径", all(r["paths"] for r in rules))
    ck("双端与后端规则齐备", {"tv", "mobile", "both"}.issubset({r["side"] for r in rules}),
       str(sorted({r["side"] for r in rules})))
    st = B["diff_stats"]
    ck("差异四态自洽",
       st["same"] + st["modified"] + st["added"] + st["removed"] ==
       st["upstream_files"] + st["added"], json.dumps(st, ensure_ascii=False))
    ck("上游基线已固定",
       all(B["upstreams"][s]["baseline_commit"] for s in ("tv", "mobile")),
       "mobile=%s tv=%s" % (B["upstreams"]["mobile"]["baseline_commit"][:12],
                            B["upstreams"]["tv"]["baseline_commit"][:12]))
    ck("上游地址为用户指定",
       B["upstreams"]["mobile"]["repo"].endswith("XiaochangXu/AVBox.git") and
       B["upstreams"]["tv"]["repo"].endswith("cx342662/CatTV.git"),
       "%s / %s" % (B["upstreams"]["mobile"]["repo"], B["upstreams"]["tv"]["repo"]))

    # 二进制资产以 assets-binary/*.b64 分卷入库，restore_assets.py 可还原，等同于已入仓
    mf = os.path.join(a.root, "mobile", "assets-binary", "manifest.json")
    restore = os.path.join(a.root, "mobile", "restore_assets.py")
    ck("二进制资产还原脚本已入仓", os.path.isfile(restore),
       "manifest=%s restore=%s" % (os.path.isfile(mf), os.path.isfile(restore)))
    bpaths = set()
    if os.path.isfile(mf):
        bpaths = {r["path"][len("mobile/AVBox/"):]
                  for r in json.load(open(mf, encoding="utf-8"))["files"]}

    def exist(p):
        return (os.path.isfile(os.path.join(a.root, "mobile", "AVBox", p.replace("/", os.sep)))
                or p in bpaths)
    add, mod = B["added_files"], B["modified_files"]
    hit_add, hit_mod = sum(1 for p in add if exist(p)), sum(1 for p in mod if exist(p))
    ck("二开新增文件已入仓", hit_add == len(add),
       "%d/%d（分卷入库二进制 %d）" % (hit_add, len(add), len(bpaths)))
    ck("二开修改文件已入仓", hit_mod == len(mod), "%d/%d" % (hit_mod, len(mod)))
    tvj = os.path.join(a.root, "tv", "src", "tvsec")
    n = len([x for x in os.listdir(tvj) if x.endswith(".java")])
    ck("TV 注入层 14 个 Java", n == 14, str(n))
    ck("证书绑定值", B["tv_apk"]["signature_der_sha256"] ==
       "4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded")

    out = {"checks": checks, "pass": sum(1 for c in checks if c["ok"]),
           "fail": sum(1 for c in checks if not c["ok"]),
           "rules": len(rules), "diff_stats": st}
    if a.json:
        os.makedirs(os.path.dirname(a.json), exist_ok=True)
        with open(a.json, "w", encoding="utf-8") as f:
            json.dump(out, f, ensure_ascii=False, indent=2)
    for c in checks:
        print("[%s] %s %s" % ("PASS" if c["ok"] else "FAIL", c["check"], c["detail"]))
    print("[SUMMARY] PASS %d / FAIL %d" % (out["pass"], out["fail"]))
    return 0 if out["fail"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
