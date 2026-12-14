package com.github.avbox.osc.api

/** 生成产物：分片元数据。此文件不含任何密文片段、也不含任何明文对接信息。 */
internal object ShardMeta {
    const val EPOCH = 1
    const val N = 6
    const val DEX_CLASS = "com.github.avbox.osc.sec.ShardDex"
    val IDS = arrayOf("ep_https", "ep_http", "api_path", "hs_act", "appid", "appkey", "build_id", "epoch", "master", "verify", "pin")
    /** 物理位置 k 存放逻辑片 ORDER[k]（乱序存储）。 */
    val ORDER = intArrayOf(3, 0, 5, 2, 4, 1)
    enum class Loc { ASSET, RAW, DEX }
    val LOC = arrayOf(Loc.ASSET, Loc.ASSET, Loc.RAW, Loc.ASSET, Loc.ASSET, Loc.DEX)
    val PATH = arrayOf("assets/sec/a/n0.dat", "assets/fonts/n1.dat", "res/raw/sec_n2.dat", "assets/lib/arm64-v8a/libn3.so", "assets/cache/n4.dex", "classes30.dex")
}
