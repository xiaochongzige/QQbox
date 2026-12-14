# -*- coding: utf-8 -*-
"""把 release.key.pem / release.cert.pem 转成 apksigner 可直接消费的 DER。
apksigner 的 --key 只认 PKCS#8 DER（.pk8）；传 PEM 会报
InvalidKeySpecException: Not an RSA, EC, or DSA private key。
用法: python key_prep.py <key.pem> <cert.pem> <out.pk8> <out.der>
"""
import sys, base64
from cryptography.hazmat.primitives import serialization

key_pem, cert_pem, pk8, der = sys.argv[1:5]

kb = base64.b64decode("".join(x for x in open(key_pem, encoding="utf-8").read().splitlines()
                              if "PRIVATE KEY" not in x))
k = serialization.load_der_private_key(kb, password=None)
out = k.private_bytes(serialization.Encoding.DER,
                      serialization.PrivateFormat.PKCS8,
                      serialization.NoEncryption())
open(pk8, "wb").write(out)

cb = base64.b64decode("".join(x for x in open(cert_pem, encoding="utf-8").read().splitlines()
                              if "CERTIFICATE" not in x))
# PEM 体已经是 DER 编码的 X.509，直接落盘即可（apksigner 用 CertificateFactory 读取）
open(der, "wb").write(cb)

print("pk8", len(out), "bytes", "cert DER", len(cb), "bytes",
      "key_size", k.key_size)
