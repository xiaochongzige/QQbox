# 基线包与构建输入

## 原始 TV APK（未对接）

    path    E:\AVbox\前后端\CatTV-TV-ARM32-v84.apk
    sha256  90c6f7bfadbb50c0bb5615ecd48e9c1a811c83169bc3913302e0ed9ce8828595
    包名    com.cattv.tv
    版本    1.3.4-TV-v84 (versionCode 146)
    ABI     armeabi-v7a
    原签名证书 DER SHA256
            e5350e0f16992f7834db38b9b887eef966fcd945b461ab06cfd9a005a53c4f70
            （与后台 sig_digest 不一致，故必须重签）

## unsigned 基线包的生成

`CatTV-TV-ARM32-v84-unsigned.apk` 是 `build_tv.py` 的输入，由 `tools/tv_patch.py`
从原始 APK 注入 6 个分片载体并剥离 v1/v2/v3 旧签名得到。它属于二进制中间产物，
不放入源码包；需要重建时执行：

    python tools/tv_patch.py --tv "E:/AVbox/前后端/CatTV-TV-ARM32-v84.apk" --donor "E:/AVbox/前后端/fixbox.tmde.top/extend/adm/app/apkgen/data/out/build_1.apk" --out CatTV-TV-ARM32-v84-unsigned.apk

或直接复用交付目录下已有的 `CatTV-TV-ARM32-v84-unsigned.apk`。

## 分片载体

`carriers/` 下 6 个文件与 `ShardMeta.LOC` 一一对应，从当前最终 APK 原样抽出：

    assets/sec/a/n0.dat
    assets/fonts/n1.dat
    res/IT.dat
    assets/lib/arm64-v8a/libn3.so
    assets/cache/n4.dex
    classes10.dex

`classes10.dex` 由 donor 的 `classes8.dex` 改名而来，避免覆盖 TV APK 自带的
`classes8.dex`；Android 按 `classesN.dex` 顺序额外加载，`ShardDex` 类才能被找到。

## 签名密钥

    release.key.pem   私钥，key_prep.py 转 PKCS#8 DER 后交 apksigner
    release.cert.pem  证书，SHA256(DER) = 4cb422d7895600e4e05949825ae9759732d9dae35c0025f75a054d0c0c808ded

换证书会导致 `salt = SHA256(certDER)` 变化，分片重组与 REQ 验签同时失效。
