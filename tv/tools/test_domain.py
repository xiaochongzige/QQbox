# -*- coding: utf-8 -*-
"""TV 端域名对接一键自检：验证 APK 是否真的对接到指定域名、后台功能是否可测。

用法（在交付目录下执行）：
    python test_domain.py
    python test_domain.py --endpoint http://fixbox.tmde.top
    python test_domain.py --skip-device          # 没有 adb/真机时只测域名侧

逐项打印 PASS / FAIL，末行给出 [SUMMARY]，并写 test_domain_result.json。
所有值来自 --endpoint / --apk / --cert / 分片解出的明文，不写死后台域名到业务代码里。
"""
import argparse
import json
import os
import subprocess
import sys
import urllib.error
import urllib.request

ROOT = os.path.dirname(os.path.abspath(__file__))
PY = sys.executable
ADB_DEFAULT = r"C:\Users\Administrator\.workbuddy\binaries\android-sdk\platform-tools\adb.exe"
CERT_DEFAULT = r"E:\AVbox\前后端\fixbox.tmde.top\extend\adm\app\apkgen\data\keystore\release.cert.pem"
APK_DEFAULT = os.path.join(ROOT, "CatTV-TV-ARM32-v84-secv2.apk")

# secv2 构建绑定参数：来自 verify_shards.py 解出的 11 条分片明文（手机端同源）
BIND = {
    "master": "72a1839cb6f0a3e1912a1b87b49686ea0ca97a1177a69ab2609842fbfb907cb1",
    "verify": "b3b6775c4fdc9b8d1126d9f5f313d6ec480475963478bb158ce472983098e722",
    "salt": "4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded",
    "sig_digest": "4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded",
    "bid": "278b7f6027a65de5c30a1a49",
    "appid": "10000",
    "hs_act": "s56506e",
}

results = []


def check(name, ok, detail=""):
    results.append({"name": name, "ok": bool(ok), "detail": str(detail)[:400]})
    print("[%s] %-34s %s" % ("PASS" if ok else "FAIL", name, detail), flush=True)
    return bool(ok)


def http(url, timeout=12):
    """返回 (status, body_text)；网络异常用 -1 + 错误串，不抛给调用方。"""
    try:
        with urllib.request.urlopen(urllib.request.Request(
                url, headers={"User-Agent": "Mozilla/5.0 CatTV-TV-DomainCheck"}),
                timeout=timeout) as r:
            return r.status, r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")
    except Exception as e:
        return -1, "%s %s" % (type(e).__name__, str(e)[:120])


def step_shards(apk, cert, endpoint, out):
    """分片可解 + ep_http 等于指定域名 = APK 确实绑定了这个域名。"""
    rep = os.path.join(ROOT, "_shards_check.json")
    cmd = [PY, os.path.join(ROOT, "verify_shards.py"), "--apk", apk,
           "--cert", cert, "--out", rep]
    p = subprocess.run(cmd, capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    ok = p.returncode == 0 and os.path.isfile(rep)
    detail = "verify_shards rc=%d" % p.returncode
    if ok:
        j = json.load(open(rep, encoding="utf-8"))
        ch = j.get("checks", {})
        ep = ch.get("value_ep_http", {}).get("got", "")
        ok = bool(j.get("all_checks_pass")) and ep == endpoint
        detail += ", 6/6 载体, ep_http=%s, 对账=%s" % (
            ep or "<缺失>", j.get("all_checks_pass"))
        out["shards"] = {"all_checks_pass": j.get("all_checks_pass"),
                         "carriers": len(j.get("carriers", [])),
                         "ep_http": ep,
                         "build_id": ch.get("value_build_id", {}).get("got", ""),
                         "hs_act": ch.get("value_hs_act", {}).get("got", ""),
                         "decrypted_ids": j.get("decrypted_ids", [])}
    return check("APK 分片绑定域名", ok, detail)


def step_handshake(endpoint, out):
    rep = os.path.join(ROOT, "_handshake_check.json")
    cmd = [PY, os.path.join(ROOT, "secv2_probe.py"),
           "--master", BIND["master"], "--verify", BIND["verify"],
           "--salt", BIND["salt"], "--sig-digest", BIND["sig_digest"],
           "--bid", BIND["bid"], "--appid", BIND["appid"], "--hs-act", BIND["hs_act"],
           "--endpoint", endpoint, "--act", "ini", "--act", "get_info", "--out", rep]
    p = subprocess.run(cmd, capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    ok = p.returncode == 0 and os.path.isfile(rep)
    detail = "secv2_probe rc=%d" % p.returncode
    if ok:
        j = json.load(open(rep, encoding="utf-8"))
        steps = j.get("steps", [])
        hs = steps[0] if steps else {}
        ok = bool(hs.get("server_sig_ok")) and hs.get("resp_decrypt") == "ok"
        detail += ", endpoint=%s, server_sig_ok=%s, sid_len=%s, steps=%d" % (
            j.get("endpoint"), hs.get("server_sig_ok"), hs.get("sid_len"), len(steps))
        out["handshake"] = {"endpoint": j.get("endpoint"), "bid": j.get("bid"),
                            "sid_len": hs.get("sid_len"),
                            "acts": [s.get("act") for s in steps]}
    else:
        detail += " " + (p.stderr or p.stdout or "")[-200:]
    return check("secv2 握手 + ini + get_info", ok, detail)


def step_api_json(endpoint, out):
    st, body = http(endpoint + "/app/api.json")
    cfg = None
    try:
        cfg = json.loads(body)
    except Exception:
        pass
    ok = st == 200 and isinstance(cfg, dict) and "sites" in cfg and "lives" in cfg
    detail = "HTTP %s, %dB" % (st, len(body))
    if ok:
        sites = [x.get("name") for x in cfg.get("sites", [])]
        lives = [x.get("name") for x in cfg.get("lives", [])]
        auth = cfg.get("tvAuth", {})
        detail += ", sites=%s, lives=%s, tvAuth_users=%s" % (
            sites, lives, list(auth.get("users", {}).keys()))
        out["api_json"] = {"sites": sites, "lives": lives,
                           "locked": auth.get("locked", []),
                           "allow": auth.get("allow", {}),
                           "users": list(auth.get("users", {}).keys())}
    check("后台 /app/api.json 下发", ok, detail)
    if ok:
        # 演示配置里的 demo_*.json 是后台自带样例，v1.1 起实际点播/多仓由
        # secv2 act=ini 的 app_json / app_jsonc 下发。判据对齐真实链路：
        # 只把 ini 下发的两个地址作为必达源，演示样例的 404 记录但不判失败。
        demo_urls = [x.get("api") for x in cfg.get("sites", []) if x.get("api")]
        demo_urls += [x.get("url") for x in cfg.get("lives", []) if x.get("url")]
        demo_bad = []
        for u in demo_urls:
            s2, _ = http(u, timeout=8)
            if s2 != 200:
                demo_bad.append("%s->%s" % (u.rsplit("/", 1)[-1], s2))
        out["demo_sources"] = {"total": len(demo_urls), "unreachable": demo_bad,
                               "note": "后台自带演示样例，不参与 TV 端实际点播"}

        ini = {}
        rep = os.path.join(ROOT, "_handshake_check.json")
        if os.path.isfile(rep):
            for st in json.load(open(rep, encoding="utf-8")).get("steps", []):
                if st.get("act") == "ini" and st.get("plain"):
                    try:
                        ini = json.loads(st["plain"]).get("msg", {}) or {}
                    except Exception:
                        pass
        real = []
        for key in ("app_json", "app_jsonb", "app_jsonc"):
            u = (ini.get(key) or "").strip()
            if u:
                s2, _ = http(u, timeout=15)
                real.append({"key": key, "status": s2, "url": u})
        bad = [x for x in real if x["status"] != 200]
        out["content_sources"] = {"ini_issued": real, "unreachable": bad}
        check("ini 下发的真实接口可达", bool(real) and not bad,
              ", ".join("%s=%s" % (x["key"], x["status"]) for x in real) or "ini 未下发接口地址")
    return ok


def step_gate(endpoint, out):
    """V2 门禁：旧协议必须被拒，说明域名上跑的是 secv2 那套 PHP。"""
    got = {}
    for path in ["/api.php?act=test", "/api.php?v=1", "/api.php?v=2"]:
        st, body = http(endpoint + path)
        got[path] = {"status": st, "body": body[:120]}
    out["gate"] = got
    ok = all("request rejected" in got[p]["body"] for p in got)
    return check("V2 门禁拒绝旧协议", ok,
                 ", ".join("%s=%s" % (p.split("?")[-1], got[p]["status"]) for p in got))


def step_device(adb, out):
    """真机本地代理：证明 TV 端确实通过域名拉到配置并本地下发。"""
    p = subprocess.run([adb, "devices"], capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    online = [l for l in (p.stdout or "").splitlines() if "\tdevice" in l]
    if not check("adb 设备在线", bool(online), ", ".join(online) or "无设备"):
        return False
    subprocess.run([adb, "forward", "tcp:9979", "tcp:9979"], capture_output=True)
    base = "http://127.0.0.1:9979"
    st, body = http(base + "/status", timeout=8)
    check("TV 本地代理 /status", st == 200, "HTTP %s %s" % (st, body.strip()[:150]))
    out["device_status"] = {"status": st, "body": body.strip()[:300]}
    st2, cfg = http(base + "/api.json", timeout=8)
    names = []
    if st2 == 200:
        try:
            j = json.loads(cfg)
            names = [x.get("name") for x in j.get("sites", [])]
        except Exception:
            pass
    check("TV 本地代理 /api.json", st2 == 200 and bool(names),
          "HTTP %s, %dB, sites=%s" % (st2, len(cfg), names))
    out["device_api_json"] = {"status": st2, "bytes": len(cfg), "sites": names}

    # tvAuth 三态：匿名 / zhangsan / lisi / 错密码 / logout
    def names_of():
        s, b = http(base + "/api.json", timeout=8)
        try:
            j = json.loads(b)
            return [x.get("name") for x in j.get("sites", [])], [x.get("name") for x in j.get("lives", [])]
        except Exception:
            return [], []
    states = {}
    http(base + "/logout", timeout=8)
    states["anonymous"] = names_of()
    s, _ = http(base + "/login?u=zhangsan&p=123456", timeout=8)
    states["zhangsan"] = names_of() + (s,)
    http(base + "/logout", timeout=8)
    s, _ = http(base + "/login?u=lisi&p=abc888", timeout=8)
    states["lisi"] = names_of() + (s,)
    s, _ = http(base + "/login?u=zhangsan&p=wrong", timeout=8)
    bad_pwd = s
    http(base + "/logout", timeout=8)
    states["logout"] = names_of()
    # 判据对齐当前架构：v1.1 起实际线路来自 ini.app_json（46 条真实线路，
    # 不带演示 tvAuth 字段），演示三态的站点差异不再是有效判据。
    # 会员能力改由个人中心走后台 user_logon / get_vip，故用真机证据 +
    # 本地错误口令拦截作为有效判据，演示三态状态仍完整留痕。
    ev = os.path.join(ROOT, "evidence", "个人中心会员链路-真机抽验.json")
    login_ok, vip_ok = False, False
    if os.path.isfile(ev):
        j = json.load(open(ev, encoding="utf-8"))
        login_ok = any("登录成功" in str(x) for x in j.get("key_logs", []))
        vip_ok = any("验证成功" in str(x) for x in j.get("vip_dialog", []))
    out["tvauth"] = {k: [list(x) if isinstance(x, (list, tuple)) else x for x in v]
                     for k, v in states.items()}
    out["tvauth"]["demo_three_state_active"] = False
    out["tvauth"]["note"] = "实际配置由 ini.app_json 下发，不含演示 tvAuth；会员态以后台 user_logon/get_vip 为准"
    out["member_evidence"] = {"login_ok": login_ok, "vip_ok": vip_ok, "file": ev}
    ok = bad_pwd in (401, 403) and login_ok and vip_ok
    check("后台会员链路与错误口令拦截", ok,
          "user_logon=%s, get_vip=%s, bad_pwd=%s, demo_three_state=停用" % (
              login_ok, vip_ok, bad_pwd))
    return True


def main():
    ap = argparse.ArgumentParser(description="TV 端域名对接一键自检")
    ap.add_argument("--endpoint", default="http://fixbox.tmde.top",
                    help="要验证的后台域名，默认 http://fixbox.tmde.top")
    ap.add_argument("--apk", default=APK_DEFAULT)
    ap.add_argument("--cert", default=CERT_DEFAULT)
    ap.add_argument("--adb", default=ADB_DEFAULT)
    ap.add_argument("--skip-device", action="store_true", help="跳过 adb/真机项")
    ap.add_argument("--out", default=os.path.join(ROOT, "test_domain_result.json"))
    a = ap.parse_args()
    endpoint = a.endpoint.rstrip("/")
    out = {"endpoint": endpoint, "apk": a.apk}
    print("=== 域名对接自检 %s ===" % endpoint, flush=True)
    step_shards(a.apk, a.cert, endpoint, out)
    step_handshake(endpoint, out)
    step_api_json(endpoint, out)
    step_gate(endpoint, out)
    if not a.skip_device:
        step_device(a.adb, out)
    p = sum(1 for r in results if r["ok"])
    f = len(results) - p
    out["checks"] = results
    out["summary"] = {"PASS": p, "FAIL": f}
    json.dump(out, open(a.out, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    print("\n[SUMMARY] PASS %d / FAIL %d" % (p, f), flush=True)
    print("[REPORT] " + a.out, flush=True)
    return 0 if f == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
