# -*- coding: utf-8 -*-
"""Install isolated JDK17 + Android build-tools / platform / platform-tools.
No global install, no PATH mutation: everything lands under binaries/.
"""
import os, sys, ssl, shutil, time, zipfile, urllib.request

BASE = r"C:\Users\Administrator\.workbuddy\binaries"
CACHE = os.path.join(BASE, "downloads")
JDK = os.path.join(BASE, "jdk", "jdk-17")
SDK = os.path.join(BASE, "android-sdk")
os.makedirs(CACHE, exist_ok=True)

G = "https://dl.google.com/android/repository/"
ITEMS = [
    ("jdk17.zip", "https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jdk/hotspot/normal/eclipse", JDK, "jdk"),
    ("build-tools_r35_windows.zip", G + "build-tools_r35_windows.zip", os.path.join(SDK, "build-tools", "35.0.0"), "build-tools"),
    ("platform-35_r02.zip", G + "platform-35_r02.zip", os.path.join(SDK, "platforms", "android-35"), "platform"),
    ("platform-tools_r37.0.4-win.zip", G + "platform-tools_r37.0.4-win.zip", os.path.join(SDK, "platform-tools"), "platform-tools"),
]

ctx = ssl._create_unverified_context()

def fetch(name, url):
    dst = os.path.join(CACHE, name)
    if os.path.isfile(dst) and os.path.getsize(dst) > 1024 * 100:
        print("[CACHE] %s %d" % (name, os.path.getsize(dst)), flush=True)
        return dst
    print("[GET] %s" % url, flush=True)
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    t0 = time.time()
    with urllib.request.urlopen(req, timeout=90, context=ctx) as r, open(dst, "wb") as f:
        total = int(r.headers.get("Content-Length") or 0)
        got = 0
        while True:
            b = r.read(1 << 20)
            if not b:
                break
            f.write(b); got += len(b)
            if got % (10 << 20) < (1 << 20):
                print("   %d/%d MB" % (got >> 20, total >> 20), flush=True)
    print("[OK] %s %d bytes %.1fs" % (name, os.path.getsize(dst), time.time() - t0), flush=True)
    return dst

def unzip(path, dest, kind):
    if os.path.isfile(os.path.join(dest, "bin", "javac.exe")) and kind == "jdk":
        print("[SKIP] jdk already extracted", flush=True); return
    os.makedirs(dest, exist_ok=True)
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        top = os.path.commonprefix([n for n in names if not n.endswith("/")]).split("/")[0]
        print("[UNZIP] %s -> %s (top=%s, %d entries)" % (os.path.basename(path), dest, top, len(names)), flush=True)
        tmp = dest + ".tmp"
        if os.path.isdir(tmp): shutil.rmtree(tmp)
        z.extractall(tmp)
        src = os.path.join(tmp, top) if os.path.isdir(os.path.join(tmp, top)) else tmp
        for x in os.listdir(src):
            s, d = os.path.join(src, x), os.path.join(dest, x)
            if os.path.isdir(d): shutil.rmtree(d)
            elif os.path.isfile(d): os.remove(d)
            shutil.move(s, d)
        shutil.rmtree(tmp, ignore_errors=True)
    print("[DONE] %s" % dest, flush=True)

for name, url, dest, kind in ITEMS:
    try:
        p = fetch(name, url)
        unzip(p, dest, kind)
    except Exception as e:
        print("[FAIL] %s : %s %s" % (name, type(e).__name__, str(e)[:200]), flush=True)

print("\n==== RESULT", flush=True)
for name, _, dest, kind in ITEMS:
    mark = {
        "jdk": "bin/javac.exe",
        "build-tools": "lib/d8.jar",
        "platform": "android.jar",
        "platform-tools": "adb.exe",
    }[kind]
    p = os.path.join(dest, mark.replace("/", os.sep))
    print("  %-10s %s  %s" % (kind, "OK " if os.path.isfile(p) else "MISS", p), flush=True)
