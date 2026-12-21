# -*- coding: utf-8 -*-
"""QQbox 手机端标准出包工具：源码 -> 母版 -> 后台注入 -> 成品 -> 清理旧母版。

固定流程，后续出包直接调用本脚本，不再写一次性脚本。
  python mobile/release_mobile.py --name secv2_master_avbox_livefix1.apk \
      --out ../交付/双端APK-2026-12-21/AVBox_xxx.apk \
      --master <已注入的 secv2 母版 APK> --clean-old

阶段：
  1) （可选 --build）Gradle assembleRelease
  2) （可选 --master）transplant_shard_skeleton.py 移植 res/IT.dat + 连续编号 ShardDex
  3) apkgen upload -> async -> status 轮询 -> download
  3.5) apk_compat_fix.py 对齐 resources.arsc + 持久证书重签（小米15 -124 门禁）
  4) （可选 --clean-old）调用 clean_bases.py 删除旧母版

所有参数可用命令行或环境变量覆盖；默认对接 http://fixbox.tmde.top。
本机 HTTP_PROXY 对 fixbox.tmde.top 解析失败会返回 502，后台请求强制直连。
"""
import argparse
import hashlib
import http.cookiejar
import json
import os
import subprocess
import sys
import time
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
AVBOX = os.path.join(HERE, "AVBox")
JDK21 = os.environ.get("JAVA_HOME", "C:/Program Files/Eclipse Adoptium/jdk-21.0.13.10002-hotspot")


def env(name, default):
    return os.environ.get(name, default)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def admin_opener(admin_url, user, pwd):
    cj = http.cookiejar.CookieJar()
    # 绕过本机 HTTP_PROXY：fixbox.tmde.top 在代理侧 DNS 解析失败会返回 502。
    op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj), urllib.request.ProxyHandler({}))
    op.open(urllib.request.Request(
        admin_url + "index.php?action=login",
        data=urllib.parse.urlencode({"user": user, "pwd": pwd}).encode(),
        headers={"User-Agent": "Mozilla/5.0"}), timeout=60)
    print("[LOGIN] ok")
    return op


def call(op, admin_url, act, data=None, timeout=180):
    url = admin_url + "ajax.php?act=app_apkgen_" + act
    req = urllib.request.Request(url) if data is None else urllib.request.Request(
        url, data=urllib.parse.urlencode(data).encode())
    with op.open(req, timeout=timeout) as f:
        return json.loads(f.read().decode("utf-8", "replace"))


def build_source():
    """源码编译 release 母包；checkReleaseAarMetadata 因依赖要求 compileSdk 37 与实际运行无关。"""
    envp = dict(os.environ)
    envp["JAVA_HOME"] = JDK21
    # Windows 下 Python CreateProcess 找不到无扩展名的 ./gradlew（WinError 2），
    # 走 cmd /c gradlew.bat；POSIX 下仍用 ./gradlew。
    if os.name == "nt":
        gradle = ["cmd", "/c", "gradlew.bat"]
    else:
        gradle = ["./gradlew"]
    cmd = gradle + [":app:assembleRelease", "-x", ":app:checkReleaseAarMetadata", "--no-daemon"]
    print("[BUILD]", " ".join(cmd), "cwd=" + AVBOX)
    subprocess.run(cmd, cwd=AVBOX, env=envp, check=True)
    return os.path.join(AVBOX, "app/build/outputs/apk/release/AVBox_release.apk")


def transplant(src, master, out):
    cmd = [sys.executable, os.path.join(HERE, "transplant_shard_skeleton.py"),
           "--src", src, "--master", master, "--out", out]
    print("[TRANSPLANT]", " ".join(cmd))
    subprocess.run(cmd, cwd=ROOT, check=True)
    return out


def upload_base(op, admin_url, ready_base, name, flavor):
    data = open(ready_base, "rb").read()
    print("[BASE] %d bytes sha256=%s" % (len(data), hashlib.sha256(data).hexdigest()))
    boundary = "----qqboxReleaseBoundary"
    parts = []
    parts.append(("--%s\r\nContent-Disposition: form-data; name=\"flavor\"\r\n\r\n%s\r\n"
                  % (boundary, flavor)).encode())
    parts.append(("--%s\r\nContent-Disposition: form-data; name=\"base_apk_file\"; filename=\"%s\"\r\n"
                  "Content-Type: application/vnd.android.package-archive\r\n\r\n"
                  % (boundary, name)).encode())
    parts.append(data)
    parts.append(("\r\n--%s--\r\n" % boundary).encode())
    req = urllib.request.Request(admin_url + "ajax.php?act=app_apkgen_upload", data=b"".join(parts),
                                 headers={"Content-Type": "multipart/form-data; boundary=" + boundary,
                                          "User-Agent": "Mozilla/5.0"})
    with op.open(req, timeout=600) as f:
        up = json.loads(f.read().decode("utf-8", "replace"))
    print("[UPLOAD]", json.dumps(up, ensure_ascii=False)[:300])
    if up.get("code") != 200:
        raise SystemExit("母版上传失败: %s" % up)
    return up["msg"]


def resolve_base_path(op, admin_url, name):
    meta = call(op, admin_url, "meta")["msg"]
    bases = [b for b in meta["bases"] if b["name"].endswith(name)]
    if not bases:
        raise SystemExit("母包未在 meta 中: %s" % [b["name"] for b in meta["bases"]])
    bases.sort(key=lambda b: b.get("mtime", 0), reverse=True)
    print("[BASE_PATH]", bases[0]["path"])
    return bases[0]["path"]


def inject(op, admin_url, base_path, endpoint, appid, appkey, app_name, flavor):
    t0 = time.time()
    d = call(op, admin_url, "async", {
        "endpoint": endpoint, "appid": appid, "appkey": appkey,
        "app_name": app_name, "flavor": flavor, "base_path": base_path, "base_abs": "",
    })
    print("[SUBMIT] %.1fs %s" % (time.time() - t0, json.dumps(d, ensure_ascii=False)[:300]))
    if d.get("code") != 200:
        raise SystemExit("注入提交失败: %s" % d)
    job = d["msg"]["job"]
    for i in range(200):
        time.sleep(3)
        m = call(op, admin_url, "status&job=" + job).get("msg", {})
        state = m.get("state")
        if i % 5 == 0 or state != "running":
            print("[POLL] %3.0fs state=%s" % (time.time() - t0, state))
        if state != "running":
            break
    if state != "ok":
        raise SystemExit("注入失败: %s" % json.dumps(m, ensure_ascii=False)[:900])
    res = m["result"]
    print("[RESULT] id=%s size=%s sha256=%s shards=%s carriers=%s dex=%s pt=%s v2=%s" % (
        res.get("id"), res.get("size"), res.get("sha256"), res.get("shards"),
        res.get("carriers"), res.get("dex_patched"), res.get("pt_hits"), res.get("v2_verified")))
    return res["id"]


def download(op, admin_url, out, release_id):
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    with op.open(urllib.request.Request(admin_url + "ajax.php?act=app_apkgen_download&id=" + str(release_id)),
                 timeout=300) as f, open(out, "wb") as o:
        while True:
            chunk = f.read(1 << 20)
            if not chunk:
                break
            o.write(chunk)
    print("[DL] %s %dB sha256=%s" % (out, os.path.getsize(out), sha256(out)))


def compat_fix(raw, out):
    """后台注入会平移 ZIP 条目、破坏 resources.arsc 4 字节对齐；出包末尾必须修。"""
    cmd = [sys.executable, os.path.join(HERE, "apk_compat_fix.py"),
           "--in", raw, "--out", out]
    print("[COMPAT]", " ".join(cmd))
    subprocess.run(cmd, cwd=ROOT, check=True)
    os.remove(raw)
    print("[COMPAT] 已清理中间包 %s" % raw)
    return out


def main():
    ap = argparse.ArgumentParser(description="QQbox 手机端标准出包（源码 -> 母版 -> 后台注入 -> 成品）")
    ap.add_argument("--build", action="store_true", help="先跑 Gradle assembleRelease")
    ap.add_argument("--master", help="已注入的 secv2 母版 APK（提供时移植骨架）")
    ap.add_argument("--ready-base", help="已移植骨架的母包；提供时跳过 --build/--master")
    ap.add_argument("--out", required=True, help="成品 APK 输出路径")
    ap.add_argument("--name", help="上传母版名，默认 secv2_master_avbox_<日期>.apk")
    ap.add_argument("--flavor", default="mobile")
    ap.add_argument("--endpoint", default=env("QQBOX_ENDPOINT", "http://fixbox.tmde.top"))
    ap.add_argument("--appid", default=env("QQBOX_APPID", "10000"))
    ap.add_argument("--appkey", default=env("QQBOX_APPKEY", "iiS2JrzJzNJ5jw6JhtKbcBdbwYNjzM72"))
    ap.add_argument("--app-name", default="avbox")
    ap.add_argument("--admin-url", default=env("QQBOX_ADMIN_URL", "http://fixbox.tmde.top/admin/"))
    ap.add_argument("--user", default=env("QQBOX_ADMIN_USER", "xiaochongge"))
    ap.add_argument("--pwd", default=env("QQBOX_ADMIN_PWD", "131521a"))
    ap.add_argument("--clean-old", action="store_true", help="出包后清理旧母版")
    ap.add_argument("--no-compat-fix", action="store_true",
                    help="跳过 resources.arsc 对齐 + 重签（仅排障用，产出的包在 Android 11+ 可能 -124）")
    a = ap.parse_args()

    if not a.ready_base and not (a.build or a.master):
        raise SystemExit("需指定 --ready-base，或 --build + --master")

    name = a.name or ("secv2_master_avbox_%s.apk" % time.strftime("%Y%m%d"))
    ready = a.ready_base
    if not ready:
        src = build_source() if a.build else os.path.join(
            AVBOX, "app/build/outputs/apk/release/AVBox_release.apk")
        ready = os.path.join(AVBOX, "app/build/outputs/apk/release/AVBox_readybase.apk")
        transplant(src, a.master, ready)

    op = admin_opener(a.admin_url, a.user, a.pwd)
    upload_base(op, a.admin_url, ready, name, a.flavor)
    base_path = resolve_base_path(op, a.admin_url, name)
    release_id = inject(op, a.admin_url, base_path, a.endpoint, a.appid,
                        a.appkey, a.app_name, a.flavor)
    if a.no_compat_fix:
        download(op, a.admin_url, a.out, release_id)
        print("[COMPAT] 已跳过（--no-compat-fix），成品在 Android 11+ 可能是 -124")
    else:
        raw = a.out + ".raw"
        download(op, a.admin_url, raw, release_id)
        compat_fix(raw, a.out)

    if a.clean_old:
        # 后台母版实际名带 sha256 前缀（5911b84408a6_<name>.apk），
        # clean_bases.py 的 --keep 是精确匹配，必须用 resolve_base_path 的 basename。
        keep_name = os.path.basename(base_path)
        cmd = [sys.executable, os.path.join(HERE, "clean_bases.py"),
               "--keep", keep_name, "--admin-url", a.admin_url,
               "--user", a.user, "--pwd", a.pwd]
        print("[CLEAN]", " ".join(cmd))
        subprocess.run(cmd, cwd=ROOT, check=True)

    print("[VERIFY] 安装到雷电模拟器后按 docs/变更说明与出包流程-2026-12-21.md 的验收清单逐项核对")


if __name__ == "__main__":
    main()
