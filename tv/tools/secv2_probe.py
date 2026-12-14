#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
secv2 协议客户端（Python 参考实现，仅依赖标准库）。
用途：在不动 Android 端的前提下，对本机已知 build 做真实后台握手与业务探测，
      输出 TV 端移植时必须逐字节对齐的算法与参数证据。

算法与后台 include/secure_link.php、手机端 SecureConfig.kt 严格一致：
  master_eff = HMAC(master, "BIND" || salt)
  L1 = 0x01 || epoch(4B BE) || nonce(12B) || len(4B BE) || ct || tag(32B)
  tag = HMAC(master_eff, "TAG" || ident || epoch || nonce || ct)
  ct  = CTR(master_eff, ident, epoch, nonce, plain)   CTR 块 = HMAC(key,"KS"+ident+epoch+nonce+counter64BE)
  L2 = RC4(HMAC(master_eff,"L2"+ident+epoch)[:16], L1)
  p  = base64(L2)
  REQ sig = HMAC(master_eff, "REQ"+p+n+ts+bid)      (hex)
  RESP sig= HMAC(verify,     "RESP"+msg+t+n)        (hex, 响应头 X-Secure-Sig)

参数全部来自命令行或环境变量，不在代码里硬编码任何业务密钥。
"""
import argparse
import base64
import hashlib
import hmac
import json
import os
import struct
import sys
import time
import urllib.parse
import urllib.request

IDENT_REQ = b"req"
IDENT_RESP = b"resp"


def hm(key: bytes, msg: bytes) -> bytes:
    return hmac.new(key, msg, hashlib.sha256).digest()


def rc4(key: bytes, data: bytes) -> bytes:
    s = list(range(256))
    j = 0
    for i in range(256):
        j = (j + s[i] + key[i % len(key)]) % 256
        s[i], s[j] = s[j], s[i]
    a = j = 0
    out = bytearray(len(data))
    for n, b in enumerate(data):
        a = (a + 1) % 256
        j = (j + s[a]) % 256
        s[a], s[j] = s[j], s[a]
        out[n] = b ^ s[(s[a] + s[j]) % 256]
    return bytes(out)


def ctr(key: bytes, ident: bytes, epb: bytes, nonce: bytes, data: bytes) -> bytes:
    out = bytearray(len(data))
    off = 0
    c = 0
    while off < len(data):
        ks = hm(key, b"KS" + ident + epb + nonce + struct.pack(">Q", c))
        take = min(32, len(data) - off)
        for i in range(take):
            out[off + i] = data[off + i] ^ ks[i]
        off += take
        c += 1
    return bytes(out)


def encrypt_envelope(key: bytes, ident: bytes, epoch: int, plain: bytes) -> str:
    epb = struct.pack(">I", epoch)
    nonce = os.urandom(12)
    ct = ctr(key, ident, epb, nonce, plain)
    tag = hm(key, b"TAG" + ident + epb + nonce + ct)
    l1 = b"\x01" + epb + nonce + struct.pack(">I", len(ct)) + ct + tag
    l2 = rc4(hm(key, b"L2" + ident + epb)[:16], l1)
    return base64.b64encode(l2).decode("ascii")


def decrypt_envelope(key: bytes, ident: bytes, epoch: int, b64: str):
    epb = struct.pack(">I", epoch)
    l2 = base64.b64decode(b64, validate=True)
    l1 = rc4(hm(key, b"L2" + ident + epb)[:16], l2)
    if len(l1) < 21 + 32 or l1[0] != 1:
        return None, "bad-L1"
    if struct.unpack(">I", l1[1:5])[0] != epoch:
        return None, "epoch-mismatch"
    nonce = l1[5:17]
    n = struct.unpack(">I", l1[17:21])[0]
    if 21 + n + 32 != len(l1):
        return None, "length-mismatch"
    ct = l1[21:21 + n]
    tag = l1[21 + n:21 + n + 32]
    if not hmac.compare_digest(tag, hm(key, b"TAG" + ident + epb + nonce + ct)):
        return None, "bad-tag"
    return ctr(key, ident, epb, nonce, ct), "ok"


class SecV2:
    def __init__(self, args):
        self.master = bytes.fromhex(args.master)
        self.verify = bytes.fromhex(args.verify)
        self.salt = bytes.fromhex(args.salt)
        self.eff = hm(self.master, b"BIND" + self.salt)
        self.epoch = args.epoch
        self.bid = args.bid
        self.appid = args.appid
        self.ep = args.endpoint.rstrip("/")
        self.api_path = args.api_path
        self.hs_act = args.hs_act
        self.sig_digest = args.sig_digest
        self.timeout = args.timeout
        self.sid = ""
        self.trace = []

    def _post(self, act: str, payload: dict, with_sid: bool):
        # 表单 n/ts 必须与加密 payload 内的 nonce/ts 一致（后台 sl_verify_request 会逐项复核）
        n = payload["nonce"]
        ts = str(payload["ts"])
        p = encrypt_envelope(self.eff, IDENT_REQ, self.epoch,
                             json.dumps(payload, separators=(",", ":")).encode("utf-8"))
        sig = hm(self.eff, ("REQ" + p + n + ts + self.bid).encode("utf-8")).hex()
        form = {"p": p, "sig": sig, "n": n, "ts": ts, "bid": self.bid}
        if with_sid:
            form["sid"] = self.sid
        url = f"{self.ep}{self.api_path}?act={act}&app={self.appid}&v=2"
        data = urllib.parse.urlencode(form).encode("utf-8")
        req = urllib.request.Request(url, data=data, headers={
            "User-Agent": "AVBox/SecureV2",
            "X-AVBox-V2": "1",
            "Content-Type": "application/x-www-form-urlencoded",
        })
        with urllib.request.urlopen(req, timeout=self.timeout) as r:
            raw = r.read().decode("utf-8", "replace")
            server_sig = r.headers.get("X-Secure-Sig", "")
        root = json.loads(raw)
        msg = str(root.get("msg", ""))
        t = str(root.get("t", ""))
        want = hm(self.verify, ("RESP" + msg + t + n).encode("utf-8")).hex()
        sig_ok = hmac.compare_digest(server_sig, want)
        plain, why = decrypt_envelope(self.eff, IDENT_RESP, self.epoch, msg) if msg else (None, "empty-msg")
        return {
            "act": act, "http_code_field": root.get("code"), "server_sig_ok": sig_ok,
            "resp_decrypt": why,
            "plain": plain.decode("utf-8", "replace") if plain else None,
        }, n

    def handshake(self):
        n = os.urandom(16).hex()
        ts = str(int(time.time()))
        hello = {
            "bid": self.bid, "ep": self.epoch, "v": 2,
            "nonce": n, "ts": ts, "sig_digest": self.sig_digest,
            "caps": "ini,user,card,notice",
        }
        # 复用 _post 的签名/封包逻辑：单独构造以保证 nonce/ts 与 payload 一致
        p = encrypt_envelope(self.eff, IDENT_REQ, self.epoch,
                             json.dumps(hello, separators=(",", ":")).encode("utf-8"))
        sig = hm(self.eff, ("REQ" + p + n + ts + self.bid).encode("utf-8")).hex()
        form = {"p": p, "sig": sig, "n": n, "ts": ts, "bid": self.bid}
        url = f"{self.ep}{self.api_path}?act={self.hs_act}&app={self.appid}&v=2"
        req = urllib.request.Request(url, data=urllib.parse.urlencode(form).encode("utf-8"), headers={
            "User-Agent": "AVBox/SecureV2", "X-AVBox-V2": "1",
            "Content-Type": "application/x-www-form-urlencoded",
        })
        with urllib.request.urlopen(req, timeout=self.timeout) as r:
            raw = r.read().decode("utf-8", "replace")
            server_sig = r.headers.get("X-Secure-Sig", "")
        root = json.loads(raw)
        msg = str(root.get("msg", ""))
        t = str(root.get("t", ""))
        want = hm(self.verify, ("RESP" + msg + t + n).encode("utf-8")).hex()
        sig_ok = hmac.compare_digest(server_sig, want)
        plain, why = decrypt_envelope(self.eff, IDENT_RESP, self.epoch, msg) if msg else (None, "empty-msg")
        ses = json.loads(plain) if plain else {}
        self.sid = ses.get("sid", "")
        return {
            "step": "handshake",
            "url": url,
            "http_code_field": root.get("code"),
            "server_sig_ok": sig_ok,
            "resp_decrypt": why,
            "session": {k: v for k, v in ses.items() if k != "sid"} | {"sid_prefix": self.sid[:12] + "..."},
            "sid_len": len(self.sid),
        }

    def call(self, act, params=None):
        n = os.urandom(16).hex()
        ts = str(int(time.time()))
        payload = {"act": act, "sid": self.sid, "ts": ts, "nonce": n}
        if params:
            payload.update(params)
        r, _ = self._post(act, payload, True)
        r["step"] = "call:" + act
        return r


def main():
    ap = argparse.ArgumentParser(description="secv2 真实后台协议探针")
    ap.add_argument("--master", default=os.environ.get("SL_MASTER", ""))
    ap.add_argument("--verify", default=os.environ.get("SL_VERIFY", ""))
    ap.add_argument("--salt", default=os.environ.get("SL_SALT", ""))
    ap.add_argument("--sig-digest", dest="sig_digest", default=os.environ.get("SL_SIG_DIGEST", ""))
    ap.add_argument("--bid", default=os.environ.get("SL_BID", ""))
    ap.add_argument("--appid", default=os.environ.get("SL_APPID", "10000"))
    ap.add_argument("--epoch", type=int, default=1)
    ap.add_argument("--endpoint", default="http://fixbox.tmde.top")
    ap.add_argument("--api-path", default="/api.php")
    ap.add_argument("--hs-act", default="s56506e")
    ap.add_argument("--act", action="append", default=[], help="握手成功后追加调用的业务 act，可重复")
    ap.add_argument("--timeout", type=float, default=12)
    ap.add_argument("--out", default=None)
    a = ap.parse_args()
    for k in ("master", "verify", "salt", "sig_digest", "bid"):
        if not getattr(a, k):
            print(f"[ERROR] 缺少 --{k.replace('_', '-')} 或对应环境变量", file=sys.stderr)
            return 2

    cli = SecV2(a)
    out = {"endpoint": a.endpoint, "bid": a.bid, "appid": a.appid, "epoch": a.epoch,
           "master_eff_sha256": hashlib.sha256(cli.eff).hexdigest(), "steps": []}
    try:
        out["steps"].append(cli.handshake())
        if not cli.sid:
            print("[FAIL] handshake 未取得 sid")
        else:
            for act in a.act:
                out["steps"].append(cli.call(act))
    except Exception as e:
        out["steps"].append({"step": "error", "type": type(e).__name__, "detail": str(e)[:300]})

    text = json.dumps(out, ensure_ascii=False, indent=2)
    print(text)
    if a.out:
        with open(a.out, "w", encoding="utf-8") as f:
            f.write(text)
        print("[OUT] " + a.out)
    return 0


if __name__ == "__main__":
    sys.exit(main())
