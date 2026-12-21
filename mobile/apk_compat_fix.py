# -*- coding: utf-8 -*-
"""手机端成品 APK 兼容性修复与门禁：resources.arsc 4 字节对齐 + 持久证书重签。

背景（2026-12-21 小米15 安装失败 -124）：
  后台 apkgen 用 multi-replaced 模式替换 6 个分片载体，长度变化把后续所有 ZIP 条目
  整体平移，但不重跑 zipalign。targetSdk=36 (R+) 要求 resources.arsc 必须 STORED
  且 4 字节对齐，Android 11+ 的 PackageParser 拒绝未对齐的包：
    -124: Failed parse during installPackageLI: Targeting R+ (version 30 and above)
          requires the resources.arsc of installed APKs to be stored uncompressed
          and aligned on a 4-byte boundary
  小米图形安装器把它泛化成「该安装包与您的系统不兼容」；雷电是 Android 9，不做
  R+ 检查，所以本地一直装得上、问题被掩盖。

修复顺序必须是 对齐 -> 签名（反过来会让 v2 摘要失效）：
  zipalign -f -p 4 -> apksigner sign(后台持久证书, v1+v2+v3) -> 门禁复核

用法：
  python mobile/apk_compat_fix.py --in <apk> --out <apk>
  python mobile/apk_compat_fix.py --check-only --in <apk>
  python mobile/apk_compat_fix.py --in <apk>            # 原地修复（先备份 .bak）

所有工具/证书路径可用参数或环境变量覆盖，不写死工程路径。
"""
import argparse
import hashlib
import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_BT = os.environ.get(
    "ANDROID_BUILD_TOOLS",
    "C:/Users/Administrator/.workbuddy/binaries/android-sdk/build-tools/36.0.0")
DEFAULT_KS = os.environ.get(
    "APKGEN_KEYSTORE_DIR",
    "E:/AVbox/前后端/fixbox.tmde.top/extend/adm/app/apkgen/data/keystore")
# 后台服务器持久证书指纹，重签必须保持一致，否则覆盖安装会签名冲突
EXPECTED_CERT_SHA256 = os.environ.get(
    "APKGEN_CERT_SHA256",
    "4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded")


def run(cmd, check=True, timeout=900):
    p = subprocess.run(cmd, capture_output=True, text=True,
                       encoding="utf-8", errors="replace", timeout=timeout)
    out = ((p.stdout or "") + (p.stderr or "")).strip()
    if check and p.returncode:
        raise RuntimeError("命令失败 rc=%d: %s\n%s" % (p.returncode, " ".join(cmd), out[:2000]))
    return p.returncode, out


def tool(bt, name):
    # apksigner 在 Windows 是 .bat，zipalign 是 .exe
    for ext in (".bat", ".exe", ""):
        p = os.path.join(bt, name + ext)
        if os.path.isfile(p):
            return p
    raise SystemExit("找不到 %s，在 %s 下" % (name, bt))


def arsc_info(path):
    """返回 resources.arsc 的压缩方式、数据起始偏移、4 字节余数。"""
    with open(path, "rb") as f:
        b = f.read()
    with zipfile.ZipFile(path) as z:
        i = z.getinfo("resources.arsc")
        # local file header: 30B 固定 + name + extra
        name_len, extra_len = struct.unpack_from("<HH", b, i.header_offset + 26)
        data_off = i.header_offset + 30 + name_len + extra_len
        return {
            "compress_type": i.compress_type,
            "offset": data_off,
            "mod4": data_off % 4,
            "size": i.file_size,
            "entries": len(z.infolist()),
        }


def cert_sha256(path, bt):
    _, out = run([tool(bt, "apksigner"), "verify", "--print-certs", path], check=False)
    for line in out.splitlines():
        if "certificate SHA-256 digest:" in line:
            return line.split(":", 1)[1].strip()
    return ""


def check(path, bt):
    """门禁：arsc STORED + 4 字节对齐，zipalign -c -p 4 通过，v2 签名有效。"""
    rep = {"apk": path}
    info = arsc_info(path)
    rep["arsc"] = info
    rep["arsc_ok"] = (info["compress_type"] == 0 and info["mod4"] == 0)
    rc, out = run([tool(bt, "zipalign"), "-c", "-p", "4", path], check=False)
    rep["zipalign_rc"] = rc
    rc2, out2 = run([tool(bt, "apksigner"), "verify", "--verbose", "--print-certs", path],
                    check=False)
    rep["apksigner_rc"] = rc2
    rep["v1"] = "Verified using v1 scheme (JAR signing): true" in out2
    rep["v2"] = "Verified using v2 scheme (APK Signature Scheme v2): true" in out2
    rep["v3"] = "Verified using v3 scheme (APK Signature Scheme v3): true" in out2
    rep["cert_sha256"] = cert_sha256(path, bt)
    rep["cert_ok"] = (not EXPECTED_CERT_SHA256 or
                      rep["cert_sha256"].lower() == EXPECTED_CERT_SHA256.lower())
    rep["pass"] = bool(rep["arsc_ok"] and rc == 0 and rc2 == 0 and rep["v2"] and rep["cert_ok"])
    return rep


def prepare_keystore(tmp, ks_dir):
    """apksigner 只吃 PKCS#8 DER 私钥；后台 keystore 是 PKCS#1 PEM，先转换。"""
    cert_src = os.path.join(ks_dir, "release.cert.pem")
    key_src = os.path.join(ks_dir, "release.key.pem")
    for p in (cert_src, key_src):
        if not os.path.isfile(p):
            raise SystemExit("缺少后台持久证书文件: %s" % p)
    cert = os.path.join(tmp, "release.cert.pem")
    key8 = os.path.join(tmp, "release.pk8")
    shutil.copyfile(cert_src, cert)
    # 中文路径交给 openssl 可以，但 Windows 命令行编码不稳，先复制到 ASCII 临时目录
    key_tmp = os.path.join(tmp, "release.key.pem")
    shutil.copyfile(key_src, key_tmp)
    # PKCS#1 (BEGIN RSA PRIVATE KEY) 和 PKCS#8 (BEGIN PRIVATE KEY) 都能直接转 DER
    _, _ = run(["openssl", "pkcs8", "-topk8", "-inform", "PEM", "-outform", "DER",
                "-nocrypt", "-in", key_tmp, "-out", key8])
    return cert, key8


def fix(src, out, bt, ks_dir):
    """对齐 + 重签 + 门禁复核，全部通过才落到 out。"""
    if not os.path.isfile(src):
        raise SystemExit("输入 APK 不存在: %s" % src)
    tmp = tempfile.mkdtemp(prefix="apkcompat_")
    try:
        # 所有 Windows 工具都走 ASCII 路径，避免中文路径 Illegal byte sequence
        work = os.path.join(tmp, "in.apk")
        aligned = os.path.join(tmp, "aligned.apk")
        signed = os.path.join(tmp, "signed.apk")
        shutil.copyfile(src, work)

        print("[BEFORE] " + json.dumps(check(work, bt), ensure_ascii=False))
        _, _ = run([tool(bt, "zipalign"), "-f", "-p", "4", work, aligned])
        cert, key8 = prepare_keystore(tmp, ks_dir)
        _, _ = run([tool(bt, "apksigner"), "sign",
                    "--key", key8, "--cert", cert,
                    "--v1-signing-enabled", "true",
                    "--v2-signing-enabled", "true",
                    "--v3-signing-enabled", "true",
                    "--min-sdk-version", "21",
                    "--out", signed, aligned])

        rep = check(signed, bt)
        print("[AFTER ] " + json.dumps(rep, ensure_ascii=False))
        if not rep["pass"]:
            raise SystemExit("兼容性门禁未通过，不输出成品: %s" % json.dumps(rep, ensure_ascii=False))

        outdir = os.path.dirname(os.path.abspath(out))
        if outdir:
            os.makedirs(outdir, exist_ok=True)
        shutil.copyfile(signed, out)
        h = hashlib.sha256(open(out, "rb").read()).hexdigest()
        print("[FIXED ] %s %dB sha256=%s" % (out, os.path.getsize(out), h))
        print("[VERIFY] PASS  arsc mod4=0, zipalign -c -p 4 rc=0, v1/v2/v3=%s/%s/%s, cert=%s" % (
            rep["v1"], rep["v2"], rep["v3"], rep["cert_sha256"][:16]))
        return rep
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def main():
    ap = argparse.ArgumentParser(description="成品 APK resources.arsc 对齐修复 + 持久证书重签")
    ap.add_argument("--in", dest="src", required=True, help="输入 APK")
    ap.add_argument("--out", help="输出 APK；省略则原地修复（先写 .bak 备份）")
    ap.add_argument("--check-only", action="store_true", help="只做门禁检查，不改文件")
    ap.add_argument("--build-tools", default=DEFAULT_BT, help="Android build-tools 目录")
    ap.add_argument("--keystore-dir", default=DEFAULT_KS, help="后台持久证书目录")
    a = ap.parse_args()

    if a.check_only:
        # apksigner / zipalign 在 Windows 对中文路径会报编解码错，统一走 ASCII 临时副本
        tmp = tempfile.mkdtemp(prefix="apkcheck_")
        try:
            work = os.path.join(tmp, "check.apk")
            shutil.copyfile(a.src, work)
            rep = check(work, a.build_tools)
            rep["apk"] = a.src
            print(json.dumps(rep, ensure_ascii=False, indent=2))
            print("[VERIFY] " + ("PASS" if rep["pass"] else "FAIL"))
            sys.exit(0 if rep["pass"] else 1)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)

    out = a.out
    if not out:
        bak = a.src + ".bak"
        if not os.path.isfile(bak):
            shutil.copyfile(a.src, bak)
            print("[BACKUP] " + bak)
        out = a.src
    fix(a.src, out, a.build_tools, a.keystore_dir)


if __name__ == "__main__":
    main()
