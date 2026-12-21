# -*- coding: utf-8 -*-
"""CatTV TV 端 secv2 对接一键构建。

流水线：
  0 环境自检
  1 javac 编译 tvsec/*.java（+ 原 Application 编译期 stub）
  2 d8 生成 dex
  3 注入 classes11.dex + 改 AndroidManifest application name
  4 zipalign
  5 apksigner v1+v2+v3 重签（release.key.pem / release.cert.pem）
  6 apksigner verify / zipalign -c / 分片解密实证
每一步的命令、耗时、输出都进 build_report.json，可直接作为编译过程证据。
"""
import os, sys, json, time, shutil, zipfile, subprocess, argparse

def envpath(name, default):
    """一律优先环境变量，默认相对脚本/用户目录，不硬编码本机绝对路径。"""
    return os.environ.get(name) or default


def first_existing(cands):
    for p in cands:
        if p and os.path.isdir(p):
            return p
    return cands[0]


ROOT = os.path.dirname(os.path.abspath(__file__))
TOOLS = ROOT                      # 配套 py 脚本与本脚本同目录
WORK = os.path.join(ROOT, "build")
# 注入层源码：兼容「交付目录/tvsec/」与「QQbox 仓库 tv/src/tvsec/」两种布局
TVSEC = envpath("QQBOX_TVSEC", first_existing([
    os.path.join(ROOT, "tvsec"),
    os.path.join(os.path.dirname(ROOT), "src", "tvsec"),
]))
BIN = envpath("QQBOX_BIN", os.path.join(os.path.expanduser("~"), ".workbuddy", "binaries"))
JDK = os.path.join(BIN, "jdk", "jdk-17")
BT = os.path.join(BIN, "android-sdk", "build-tools", "35.0.0")
ANDROID_JAR = os.path.join(BIN, "android-sdk", "platforms", "android-35", "android.jar")
JAVA = os.path.join(JDK, "bin", "java.exe")
JAVAC = os.path.join(JDK, "bin", "javac.exe")
D8 = os.path.join(BT, "lib", "d8.jar")
APKSIGNER = os.path.join(BT, "lib", "apksigner.jar")
ZIPALIGN = os.path.join(BT, "zipalign.exe")
# 签名 PEM：环境变量 > 包内 build-inputs/keystore > 仓库 tv/build-inputs/keystore > 后台 keystore
KEYDIR = envpath("QQBOX_KEYSTORE", "")
if not KEYDIR:
    KEYDIR = first_existing([
        os.path.join(ROOT, "build-inputs", "keystore"),
        os.path.join(os.path.dirname(ROOT), "build-inputs", "keystore"),
        r"E:\AVbox\前后端\fixbox.tmde.top\extend\adm\app\apkgen\data\keystore",
    ])
KEY = os.path.join(KEYDIR, "release.key.pem")
CERT = os.path.join(KEYDIR, "release.cert.pem")

UNSIGNED = envpath("QQBOX_UNSIGNED", os.path.join(ROOT, "CatTV-TV-ARM32-v84-unsigned.apk"))
DEX_NAME = "classes11.dex"
APP_CLASS = "tvsec.SecApplication"
FINAL = envpath("QQBOX_OUT", os.path.join(ROOT, "CatTV-TV-ARM32-v84-secv2.apk"))
PY = envpath("QQBOX_PY", sys.executable)
# key_prep.py 需要 cryptography：优先隔离 venv 的 python，缺失时退回当前解释器
_VENV_PY = os.path.join(BIN, "python", "envs", "default", "Scripts", "python.exe")
PY_CRYPTO = envpath("QQBOX_PY_CRYPTO", _VENV_PY if os.path.isfile(_VENV_PY) else PY)

report = {"steps": [], "started": time.strftime("%Y-%m-%d %H:%M:%S")}


def run(name, cmd, check=True):
    t0 = time.time()
    print("\n[%s] %s" % (name, " ".join(str(x) for x in cmd)[:400]), flush=True)
    p = subprocess.run([str(x) for x in cmd], capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    dt = round(time.time() - t0, 2)
    out = (p.stdout or "") + (p.stderr or "")
    print("  rc=%d %.2fs" % (p.returncode, dt), flush=True)
    for line in out.strip().splitlines()[:25]:
        print("   ", line[:220], flush=True)
    report["steps"].append({"name": name, "cmd": [str(x) for x in cmd],
                            "rc": p.returncode, "seconds": dt, "output": out[:8000]})
    if check and p.returncode != 0:
        raise SystemExit("BUILD FAILED at " + name)
    return p


def step0():
    need = [JAVA, JAVAC, D8, APKSIGNER, ZIPALIGN, ANDROID_JAR, KEY, CERT, UNSIGNED]
    miss = [x for x in need if not os.path.isfile(x)]
    print("==== 0 环境自检")
    for x in need:
        print("   ", "OK " if os.path.isfile(x) else "MISS", x)
    if miss:
        raise SystemExit("missing: " + ", ".join(miss))
    shutil.rmtree(WORK, ignore_errors=True)
    for d in ["classes", "stub", "dex"]:
        os.makedirs(os.path.join(WORK, d))
    report["environment"] = {"jdk": JDK, "build_tools": BT, "android_jar": ANDROID_JAR,
                             "dex_entry": DEX_NAME, "app_class": APP_CLASS}


def step1():
    # 原 Application 只作编译期符号；打成 stub.jar 供 d8 --lib，绝不进最终 dex
    stub = os.path.join(WORK, "stub", "com", "fongmi", "android", "tv")
    os.makedirs(stub)
    with open(os.path.join(stub, "App.java"), "w", encoding="utf-8") as f:
        f.write("package com.fongmi.android.tv;\n"
                "public class App extends android.app.Application {}\n")
    srcs = [os.path.join(TVSEC, x) for x in sorted(os.listdir(TVSEC))
            if x.endswith(".java")]
    srcs.append(os.path.join(stub, "App.java"))
    run("1 javac", [JAVAC, "-source", "8", "-target", "8", "-encoding", "UTF-8",
                    "-bootclasspath", ANDROID_JAR, "-cp", ANDROID_JAR,
                    "-d", os.path.join(WORK, "classes")] + srcs)
    classes = []
    for cur, ds, fs in os.walk(os.path.join(WORK, "classes")):
        for f in fs:
            if f.endswith(".class"):
                classes.append(os.path.relpath(os.path.join(cur, f), os.path.join(WORK, "classes")))
    report["compiled_classes"] = classes
    # stub.class 只进 stub.jar
    stubdir = os.path.join(WORK, "stubjar", "com", "fongmi", "android", "tv")
    os.makedirs(stubdir)
    sc = os.path.join(WORK, "classes", "com", "fongmi", "android", "tv", "App.class")
    shutil.copyfile(sc, os.path.join(stubdir, "App.class"))
    os.remove(sc)
    stubjar = os.path.join(WORK, "stub.jar")
    with zipfile.ZipFile(stubjar, "w") as z:
        z.write(os.path.join(stubdir, "App.class"), "com/fongmi/android/tv/App.class")
    return stubjar


def step2(stubjar):
    dexout = os.path.join(WORK, "dex")
    run("2 d8", [JAVA, "-cp", D8, "com.android.tools.r8.D8", "--release",
                 "--lib", ANDROID_JAR, "--lib", stubjar,
                 "--min-api", "21", "--output", dexout]
        + [os.path.join(WORK, "classes", "tvsec", x)
           for x in sorted(os.listdir(os.path.join(WORK, "classes", "tvsec")))
           if x.endswith(".class")])
    dex = os.path.join(dexout, "classes.dex")
    print("   dex bytes =", os.path.getsize(dex))
    report["dex_bytes"] = os.path.getsize(dex)
    return dex


def step3(dex):
    """注入 classes11.dex，并把 <application android:name> 改成 tvsec.SecApplication。"""
    sys.path.insert(0, TOOLS)
    sys.path.insert(0, os.path.dirname(ROOT))
    sys.path.insert(0, os.path.dirname(os.path.dirname(ROOT)))
    import axml_app
    patched = os.path.join(WORK, "patched.apk")
    with zipfile.ZipFile(UNSIGNED) as zin:
        infos = zin.infolist()
        data = {i.filename: zin.read(i.filename) for i in infos}
    ax = axml_app.Axml(data["AndroidManifest.xml"])
    old, new, idx = ax.set_app_name(APP_CLASS)
    print("   manifest: %s -> %s (string idx %d)" % (old, new, idx))
    assert axml_app.Axml(ax.build()).app_name()[2] == APP_CLASS
    data["AndroidManifest.xml"] = ax.build()

    # 原 App.onCreate 被 R8 标成 final，清掉 ACC_FINAL 才能让 SecApplication 覆盖它。
    # 只改 class_data 里的一个 uleb 字节，并重算 dex signature/checksum。
    orig = os.path.join(WORK, "classes_orig.dex")
    unf = os.path.join(WORK, "classes_unfinal.dex")
    open(orig, "wb").write(data["classes.dex"])
    run("3a dex_unfinal", [PY, os.path.join(TOOLS, "dex_unfinal.py"), orig, unf,
                           "--report", os.path.join(WORK, "dex_unfinal_report.json")])
    data["classes.dex"] = open(unf, "rb").read()
    data[DEX_NAME] = open(dex, "rb").read()
    with zipfile.ZipFile(patched, "w") as zout:
        for i in infos:
            zi = zipfile.ZipInfo(i.filename, i.date_time)
            zi.compress_type = i.compress_type
            zi.external_attr = i.external_attr
            zi.internal_attr = i.internal_attr
            zi.create_system = i.create_system
            zout.writestr(zi, data[i.filename])
        zi = zipfile.ZipInfo(DEX_NAME)
        zi.compress_type = zipfile.ZIP_DEFLATED
        zout.writestr(zi, data[DEX_NAME])
    print("   patched.apk", os.path.getsize(patched), "entries", len(infos) + 1)
    report["manifest_patch"] = {"old": old, "new": new, "string_idx": idx,
                                "dex_entry": DEX_NAME, "size": os.path.getsize(patched)}
    report["steps"].append({"name": "3 inject dex + manifest",
                            "cmd": ["axml_app.Axml.set_app_name", APP_CLASS],
                            "rc": 0, "seconds": 0, "output": "patched=%s" % patched})
    return patched


def step4(patched):
    aligned = os.path.join(WORK, "aligned.apk")
    run("4 zipalign", [ZIPALIGN, "-p", "-f", "4", patched, aligned])
    return aligned


def step5(aligned):
    pk8 = os.path.join(WORK, "release.pk8")
    certder = os.path.join(WORK, "release.x509.der")
    run("5a key prep", [PY_CRYPTO,
                        os.path.join(TOOLS, "key_prep.py"), KEY, CERT, pk8, certder])
    if os.path.isfile(FINAL):
        os.remove(FINAL)
    run("5 apksigner sign", [JAVA, "-cp", APKSIGNER, "com.android.apksigner.ApkSignerTool",
                             "sign", "--key", pk8, "--cert", certder,
                             "--v1-signing-enabled", "true",
                             "--v2-signing-enabled", "true",
                             "--v3-signing-enabled", "true",
                             "--min-sdk-version", "21",
                             "--out", FINAL, aligned])
    print("   FINAL", FINAL, os.path.getsize(FINAL))
    return FINAL


def step6(final):
    run("6a apksigner verify", [JAVA, "-cp", APKSIGNER, "com.android.apksigner.ApkSignerTool",
                                "verify", "--verbose", "--print-certs", final])
    run("6b zipalign -c", [ZIPALIGN, "-c", "-v", "4", final])
    out = os.path.join(ROOT, "verify_final_shards.json")
    run("6c verify_shards", [PY, os.path.join(TOOLS, "verify_shards.py"),
                             "--apk", final, "--cert", CERT, "--out", out])
    import hashlib
    h = hashlib.md5(open(final, "rb").read()).hexdigest()
    report["final"] = {"path": FINAL, "bytes": os.path.getsize(final), "md5": h}
    with zipfile.ZipFile(final) as z:
        report["final"]["entries"] = len(z.namelist())
        report["final"]["dex"] = [n for n in z.namelist()
                                  if n.startswith("classes") and n.endswith(".dex")]
        report["final"]["signature_files"] = [n for n in z.namelist() if n.startswith("META-INF/")
                                              and n.endswith((".SF", ".RSA", ".DSA", ".MF"))]
    print("   MD5", h)


def main():
    step0()
    stubjar = step1()
    dex = step2(stubjar)
    patched = step3(dex)
    aligned = step4(patched)
    final = step5(aligned)
    step6(final)
    report["finished"] = time.strftime("%Y-%m-%d %H:%M:%S")
    rp = os.path.join(ROOT, "build_report.json")
    json.dump(report, open(rp, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    print("\n[BUILD OK]", FINAL)
    print("[REPORT]", rp)


if __name__ == "__main__":
    main()
