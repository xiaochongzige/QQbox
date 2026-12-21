# -*- coding: utf-8 -*-
"""把 secv2 分片骨架（res 原始载体 + ShardDex 模板 dex）从已注入母版移植到
源码新编译的母包，使其满足 apkgen.inspectBase 的「1.3.0-secv2 母版」契约。

原因：源码编译产物含 UI 改动，但 AAPT2 不会把 res/raw/*.dat 原样保留，
也不会自动生成 ShardDex 占位 dex；这两样只有母版里有。移植后即可交后台注入。

用法：
  python transplant_shard_skeleton.py --src NEW_BASE.apk --master MASTER.apk --out READY_BASE.apk
"""
import argparse
import hashlib
import os
import re
import shutil
import zipfile

MAGIC = b"\xa7\x5c"
SHARD_MARK = b"com/github/avbox/osc/sec/ShardDex"


def find_res_carrier(z):
    for n in z.namelist():
        if n.startswith("res/") and z.read(n)[:2] == MAGIC:
            return n
    return None


def find_shard_dex(z):
    for n in z.namelist():
        if n.startswith("classes") and n.endswith(".dex"):
            d = z.read(n)
            if len(d) < 65536 and SHARD_MARK in d:
                return n
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True, help="源码新编译母包")
    ap.add_argument("--master", required=True, help="已注入的 secv2 母版 APK")
    ap.add_argument("--out", required=True, help="输出合格母包")
    a = ap.parse_args()

    with zipfile.ZipFile(a.master) as zm:
        m_res = find_res_carrier(zm)
        m_dex = find_shard_dex(zm)
        if not m_res or not m_dex:
            raise SystemExit("母版缺骨架载体: res=%s dex=%s" % (m_res, m_dex))
        res_data = zm.read(m_res)
        dex_data = zm.read(m_dex)
        print("[MASTER] res载体=%s(%dB) ShardDex=%s(%dB)" %
              (m_res, len(res_data), m_dex, len(dex_data)))

    with zipfile.ZipFile(a.src) as zs:
        src_res = find_res_carrier(zs)
        src_dex = find_shard_dex(zs)
        names = set(zs.namelist())
        # res 载体：源码 keep.xml 生效时自带，注入时用包内已有的即可；
        # 未自带才从母版移植（文件名用 AAPT2 短名 IT.dat）。
        out_res = src_res
        if out_res is None:
            out_res = "res/IT.dat"
            if out_res not in names:
                pass  # 稍后写入
        # ShardDex dex：源码不生成，总是移植。
        # 关键：ART 只加载连续编号的 dex（classes.dex -> classes2 -> ...），
        # 一旦编号跳跃（如 classes90.dex）就不会被加载，反射 ShardDex 必失败。
        # 因此必须取当前最大编号的下一个紧邻编号。
        idxs = []
        for n in names:
            m = re.fullmatch(r"classes(\d*)\.dex", n)
            if m:
                idxs.append(int(m.group(1)) if m.group(1) else 1)
        n = max(idxs) + 1 if idxs else 2
        out_dex = "classes%d.dex" % n
        tmp = a.out + ".tmp"
        with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zo:
            for info in zs.infolist():
                zo.writestr(info, zs.read(info.filename))
            if src_res is None:
                zo.writestr(out_res, res_data)
                out_res = "res/IT.dat"
            zo.writestr(out_dex, dex_data)
        shutil.move(tmp, a.out)

    with zipfile.ZipFile(a.out) as zo:
        assert find_res_carrier(zo), "res 载体移植失败"
        assert find_shard_dex(zo) == out_dex, "ShardDex 移植失败"
        final_res = find_res_carrier(zo)
    print("[OK] %s  %dB  sha256=%s" %
          (a.out, os.path.getsize(a.out), hashlib.sha256(open(a.out, "rb").read()).hexdigest()))
    print("[READY] 可交后台 apkgen 注入: res=%s dex=%s" % (final_res, out_dex))


if __name__ == "__main__":
    main()
