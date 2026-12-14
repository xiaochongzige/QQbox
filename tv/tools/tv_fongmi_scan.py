"""聚焦 TV APK 的 FongMi/TV 配置链路：类清单、Hawk key、默认订阅地址、配置字段。"""
import json
import re
import struct
import zipfile
from pathlib import Path

TV = Path(r"E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk")
OUT = Path(r"C:\Users\Administrator\WorkBuddy\2026-12-14-09-19-02\_analysis\tv_fongmi_scan.json")


def uleb128(buf, off):
    r = 0
    s = 0
    while True:
        b = buf[off]
        off += 1
        r |= (b & 0x7F) << s
        if not (b & 0x80):
            return r, off
        s += 7


def dex_strings(data):
    if data[:4] != b"dex\n":
        return []
    n = struct.unpack_from("<I", data, 56)[0]
    base = struct.unpack_from("<I", data, 60)[0]
    out = []
    for i in range(n):
        p = struct.unpack_from("<I", data, base + i * 4)[0]
        _, p = uleb128(data, p)
        e = data.find(b"\x00", p)
        if e >= 0:
            out.append(data[p:e].decode("utf-8", "replace"))
    return out


z = zipfile.ZipFile(TV)
S = set()
for n in z.namelist():
    if n.endswith(".dex"):
        S.update(dex_strings(z.read(n)))

res = {}

# FongMi 业务类（排除 androidx / 第三方）
res["fongmi_classes"] = sorted({
    s for s in S if s.startswith("Lcom/fongmi/android/tv/") and s.endswith(";")
    and ("api" in s.lower() or "config" in s.lower() or "bean" in s.lower()
         or "model" in s.lower() or "server" in s.lower() or "util" in s.lower())
})[:120]

# 类名含 ApiConfig / Config / Hawk / Url 的全部描述符
res["config_classes"] = sorted({
    s for s in S if s.startswith("L") and s.endswith(";")
    and re.search(r"(ApiConfig|ConfigLoader|ConfigParser|Hawk|ApiUrl|UrlConfig|Subscribe|Setting)", s)
})[:80]

# Hawk / KV 存储键（TVBox 系常见）
res["kv_keys"] = sorted({
    s for s in S if re.fullmatch(r"[a-z0-9_]{3,40}", s)
    and re.search(r"(api|url|config|subscribe|site|live|spider|jar|wallpaper|home|parse|doh|epg|proxy|port)", s)
})[:120]

# 默认订阅地址 / 内置 URL（含域名的 http 串，排除库噪声）
noise = ("apache.org", "w3.org", "schemas", "slf4j", "json-schema", "dashif", "adobe.com",
         "purl.org", "ns.", "xml", "ietf.org", "iana.org", "openssl", "github.com", "google",
         "gstatic", "youtube", "soundcloud", "themoviedb", "jsdelivr", "npmjs", "mozilla")
res["urls_with_host"] = sorted({
    s for s in S if s.startswith("http") and "." in s and len(s) < 200
    and not any(x in s for x in noise)
})[:100]

# 配置 JSON 字段名（TVBox 协议）
res["json_fields"] = sorted({
    s for s in S if re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{2,24}", s)
    and s in ("sites", "lives", "spider", "parses", "flags", "wallpaper", "logo", "jarCache",
              "key", "name", "type", "api", "searchable", "quickSearch", "filterable",
              "changeable", "playerType", "ext", "jar", "categories", "timeout", "hide",
              "url", "group", "channels", "epg", "ua", "referer", "origin", "tvAuth",
              "users", "locked", "allow", "app_jsonc", "storeHouse", "ini", "app_api")
})

# 加密配置 / 代理 / 门禁痕迹
res["crypto_markers"] = sorted({
    s for s in S if re.search(r"(;pk;|2423|2324|AES|CBC|ECB|extract|decrypt|base64|Base64|MD5|sha256)", s)
    and len(s) < 60
})[:60]
res["v2_gate_markers"] = sorted({
    s for s in S if re.search(r"(api\.php|/app/api\.json|sig_digest|build_id|s56506e|fixbox|neutral\.invalid|v=2|X-Secure)", s)
})[:40]
res["local_proxy"] = sorted({
    s for s in S if re.search(r"(127\.0\.0\.1|localhost|/proxy\?|9978|18927|NanoHTTPD|serverPort)", s)
    and len(s) < 90
})[:60]

# 版本 / 包名 / 启动 Activity
res["app_identity"] = sorted({
    s for s in S if re.search(r"(1\.3\.4|TV-v84|CatTV|com\.fongmi|com\.github\.tvbox|com\.gsoft\.mitv)", s)
    and len(s) < 100
})[:60]

OUT.parent.mkdir(parents=True, exist_ok=True)
OUT.write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")

for k, v in res.items():
    print(f"==== {k}  ({len(v)})")
    for x in v[:70]:
        print("   ", x)
