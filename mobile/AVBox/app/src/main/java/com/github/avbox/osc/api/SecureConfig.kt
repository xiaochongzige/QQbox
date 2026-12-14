package com.github.avbox.osc.api

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * =============================================================================
 * 对接信息分片加密通道（方案 0+1 增强版）
 * -----------------------------------------------------------------------------
 * APK 内**不含任何明文对接信息**：域名、appid、appkey、接口路径、密钥全部被
 *   L1 HMAC-SHA256-CTR 认证加密 -> L2 RC4 -> L3 拆 6 片乱序 + 片内掩码 + crc16
 * 分散在 6 个物理位置（assets 多目录 / res/raw / 伪装 dex / 真 classes30.dex）。
 * 运行时按 ShardMeta 的乱序表重组，逆三层解密，明文**只驻留内存**。
 *
 * 签名绑定：master_eff = HMAC(master, "BIND" || SHA256(APK 签名证书 DER))。
 *   换证书重签名 -> salt 变化 -> 解不出任何明文，天然防重打包。
 *
 * 生成端：_fetch/deploy/secure_link_gen.py（同一份算法，三端严格一致）
 * =============================================================================
 */
object SecureConfig {

    @Volatile private var inited = false
    @Volatile private var ok = false
    private val values = ConcurrentHashMap<String, String>()
    @Volatile private var eff: ByteArray? = null
    @Volatile private var verifyKeyBytes: ByteArray? = null
    @Volatile private var certDigestValue = ""

    // ------------------------------------------------------------ 公开接口
    @JvmStatic fun ready(): Boolean = ok
    @JvmStatic fun str(id: String): String = values[id].orEmpty()
    @JvmStatic fun epoch(): Int = ShardMeta.EPOCH
    @JvmStatic fun masterEff(): ByteArray = eff ?: ByteArray(0)
    @JvmStatic fun verifyKey(): ByteArray = verifyKeyBytes ?: ByteArray(0)
    @JvmStatic fun appid(): Int = str("appid").toIntOrNull() ?: 0
    @JvmStatic fun apiPath(): String = str("api_path").ifEmpty { "/api.php" }
    @JvmStatic fun handshakeAct(): String = str("hs_act")
    @JvmStatic fun buildId(): String = str("build_id")
    @JvmStatic fun httpsEndpoint(): String = str("ep_https")
    @JvmStatic fun httpEndpoint(): String = str("ep_http")
    @JvmStatic fun certPin(): String = str("pin")
    /** SHA256(APK 签名证书 DER)，与后端 secure_link.config.php 的 sig_digest 对齐。 */
    @JvmStatic fun certDigest(): String = certDigestValue

    /** 连接地址候选：优先 https，回退 http。仅在握手成功后才会真正发起请求。 */
    @JvmStatic fun endpoints(): List<String> = listOf(httpsEndpoint(), httpEndpoint())
        .filter { it.isNotEmpty() }.distinct()

    /** 初始化，运行在 IO 线程；失败允许重试。任一环节失败 => ok=false => 门禁必然失败。 */
    @JvmStatic
    @Synchronized
    fun init(ctx: Context): Boolean {
        return try {
            val app = ctx.applicationContext
            val cert = signingCertDer(app) ?: throw IllegalStateException("no signing cert")
            val salt = sha256(cert)
            certDigestValue = hexString(salt)
            val ep = ShardMeta.EPOCH
            val epb = ByteBuffer.allocate(4).putInt(ep).array()
            // 分片层密钥只由签名证书派生，与 vault 内容无关（避免「解密需要 master、
            // master 又在分片里」的循环依赖）；换证书重签即解不开。
            val shardKey = hmac(salt, "SHARD".toByteArray() + epb)

            val containers = arrayOfNulls<ByteArray>(ShardMeta.N)
            for (pos in 0 until ShardMeta.N) {
                val blob = readContainer(app, pos)
                    ?: throw IllegalStateException("shard missing at pos $pos")
                containers[ShardMeta.ORDER[pos]] = blob
            }
            val parsed = ArrayList<Map<String, ByteArray>>(ShardMeta.N)
            for (i in 0 until ShardMeta.N) {
                parsed.add(unpackContainer(containers[i]
                    ?: throw IllegalStateException("shard hole at logical $i")))
            }

            values.clear()
            for (id in ShardMeta.IDS) {
                val shards = ArrayList<ByteArray>(ShardMeta.N)
                for (logical in 0 until ShardMeta.N) {
                    shards.add(parsed[logical][id]
                        ?: throw IllegalStateException("shard missing for $id/$logical"))
                }
                val plain = decryptShards(shardKey, id, ep, shards)
                    ?: throw IllegalStateException("decrypt failed for $id")
                values[id] = String(plain, Charsets.UTF_8)
            }

            // 协议层密钥：前后端共享 master，再与签名证书二次绑定
            val master = hex(values["master"].orEmpty())
            if (master.size != 32) throw IllegalStateException("bad master")
            eff = hmac(master, "BIND".toByteArray() + salt)
            verifyKeyBytes = hex(values["verify"].orEmpty())
            ok = str("ep_http").isNotEmpty() && str("hs_act").isNotEmpty() &&
                 str("appid").isNotEmpty() && (verifyKeyBytes?.size ?: 0) == 32
            inited = ok
            ok
        } catch (t: Throwable) {
            values.clear(); eff = null; verifyKeyBytes = null
            certDigestValue = ""; ok = false; inited = false
            false
        }
    }

    // ------------------------------------------------------------ 分片读取
    private fun readContainer(ctx: Context, pos: Int): ByteArray? = try {
        when (ShardMeta.LOC[pos]) {
            ShardMeta.Loc.DEX -> {
                // 真 dex 分片：classes30.dex 由 ART 加载，反射取回常量
                val s = Class.forName(ShardMeta.DEX_CLASS)
                    .getMethod("value").invoke(null) as? String ?: return null
                Base64.decode(s, Base64.DEFAULT)
            }
            ShardMeta.Loc.RAW -> {
                val leaf = ShardMeta.PATH[pos].substringAfterLast('/').substringBeforeLast('.')
                val rid = ctx.resources.getIdentifier(leaf, "raw", ctx.packageName)
                if (rid == 0) null else ctx.resources.openRawResource(rid).readBytes()
            }
            ShardMeta.Loc.ASSET -> {
                val rel = ShardMeta.PATH[pos].removePrefix("assets/")
                var b = ctx.assets.open(rel).readBytes()
                // 伪装 dex 载体：前 12 字节是 magic(8) + 长度(4)，需剥离
                if (rel.endsWith("n4.dex") && b.size > 12) b = b.copyOfRange(12, b.size)
                b
            }
        }
    } catch (t: Throwable) { null }

    private fun unpackContainer(blob: ByteArray): Map<String, ByteArray> {
        require(blob.size >= 4 && blob[0] == 0xA7.toByte() && blob[1] == 0x5C.toByte())
        val cnt = be16(blob, 2)
        var p = 4
        val out = HashMap<String, ByteArray>(cnt)
        repeat(cnt) {
            val il = blob[p].toInt() and 0xFF; p += 1
            val id = String(blob, p, il, Charsets.US_ASCII); p += il
            val ln = be32(blob, p); p += 4
            out[id] = blob.copyOfRange(p, p + ln); p += ln
        }
        return out
    }

    // ------------------------------------------------------------ 三层解密
    /** 与生成器 decrypt_one 严格一致：逆掩码 -> crc16 -> RC4 -> HMAC-CTR -> tag 校验。 */
    internal fun decryptShards(key: ByteArray, ident: String, ep: Int, shards: List<ByteArray>): ByteArray? {
        if (shards.size != ShardMeta.N) return null
        val ib = ident.toByteArray(Charsets.US_ASCII)
        val epb = ByteBuffer.allocate(4).putInt(ep).array()
        val parts = ArrayList<ByteArray>(shards.size)
        for ((idx, sh) in shards.withIndex()) {
            if (sh.size < 4 || sh[0] != 0xA7.toByte() || sh[1] != idx.toByte()) return null
            val body = sh.copyOfRange(4, sh.size)
            if (crc16(body) != be16(sh, 2)) return null
            parts.add(unmask(key, idx, body))
        }
        val l2 = concat(parts)
        val l1 = rc4(hmac(key, "L2".toByteArray() + ib + epb).copyOfRange(0, 16), l2)
        if (l1.size < 21 + 32 || l1[0] != 1.toByte()) return null
        if (be32(l1, 1) != ep) return null
        val nonce = l1.copyOfRange(5, 17)
        val n = be32(l1, 17)
        if (n < 0 || 21 + n + 32 != l1.size) return null
        val ct = l1.copyOfRange(21, 21 + n)
        val tag = l1.copyOfRange(21 + n, 21 + n + 32)
        val want = hmac(key, "TAG".toByteArray() + ib + epb + nonce + ct)
        if (!MessageDigest.isEqual(tag, want)) return null
        return ctr(key, ib, ep, nonce, ct)
    }

    /** V2 载荷封装：L1(HMAC-CTR 认证加密) -> L2(RC4) -> Base64。 */
    internal fun encryptEnvelope(ident: String, plain: ByteArray): String {
        val key = masterEff()
        val ib = ident.toByteArray(Charsets.US_ASCII)
        val ep = ShardMeta.EPOCH
        val epb = ByteBuffer.allocate(4).putInt(ep).array()
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val ct = ctr(key, ib, ep, nonce, plain)
        val tag = hmac(key, "TAG".toByteArray() + ib + epb + nonce + ct)
        val l1 = byteArrayOf(1) + epb + nonce +
                 ByteBuffer.allocate(4).putInt(ct.size).array() + ct + tag
        val l2 = rc4(hmac(key, "L2".toByteArray() + ib + epb).copyOfRange(0, 16), l1)
        return Base64.encodeToString(l2, Base64.NO_WRAP)
    }

    /** V2 载荷解封：Base64 -> 逆 RC4 -> 解析 L1 -> tag 校验 -> 逆 CTR。 */
    internal fun decryptEnvelope(ident: String, b64: String): ByteArray? = try {
        val key = masterEff()
        val ib = ident.toByteArray(Charsets.US_ASCII)
        val ep = ShardMeta.EPOCH
        val epb = ByteBuffer.allocate(4).putInt(ep).array()
        val l2 = Base64.decode(b64, Base64.DEFAULT)
        val l1 = rc4(hmac(key, "L2".toByteArray() + ib + epb).copyOfRange(0, 16), l2)
        if (l1.size < 21 + 32 || l1[0] != 1.toByte()) return null
        if (be32(l1, 1) != ep) return null
        val nonce = l1.copyOfRange(5, 17)
        val n = be32(l1, 17)
        if (n < 0 || 21 + n + 32 != l1.size) return null
        val ct = l1.copyOfRange(21, 21 + n)
        val tag = l1.copyOfRange(21 + n, 21 + n + 32)
        if (!MessageDigest.isEqual(tag, hmac(key, "TAG".toByteArray() + ib + epb + nonce + ct))) return null
        ctr(key, ib, ep, nonce, ct)
    } catch (t: Throwable) { null }

    // ------------------------------------------------------------ 基础算法
    @JvmStatic fun hmac(key: ByteArray, msg: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        return m.doFinal(msg)
    }

    @JvmStatic fun hmacHex(key: ByteArray, msg: ByteArray): String = hexString(hmac(key, msg))

    @JvmStatic fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    @JvmStatic fun hexString(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) sb.append(String.format("%02x", x.toInt() and 0xFF))
        return sb.toString()
    }

    @JvmStatic fun hex(s: String): ByteArray {
        if (s.length % 2 != 0) return ByteArray(0)
        return ByteArray(s.length / 2) { i ->
            ((Character.digit(s[i * 2], 16) shl 4) or Character.digit(s[i * 2 + 1], 16)).toByte()
        }
    }

    @JvmStatic fun rc4(key: ByteArray, data: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) % 256
            val t = s[i]; s[i] = s[j]; s[j] = t
        }
        var a = 0; j = 0
        val out = ByteArray(data.size)
        for (n in data.indices) {
            a = (a + 1) % 256
            j = (j + s[a]) % 256
            val t = s[a]; s[a] = s[j]; s[j] = t
            out[n] = (data[n].toInt() xor s[(s[a] + s[j]) % 256]).toByte()
        }
        return out
    }

    /** HMAC-SHA256-CTR：每块 32B 密钥流，异或（自反）。 */
    @JvmStatic fun ctr(key: ByteArray, ib: ByteArray, ep: Int, nonce: ByteArray, data: ByteArray): ByteArray {
        val epb = ByteBuffer.allocate(4).putInt(ep).array()
        var c = 0L
        var ks = ByteArray(0)
        val out = ByteArray(data.size)
        var filled = 0
        while (filled < data.size) {
            if (ks.isEmpty()) {
                ks = hmac(key, "KS".toByteArray() + ib + epb + nonce + ByteBuffer.allocate(8).putLong(c).array())
                c += 1
            }
            val take = minOf(ks.size, data.size - filled)
            for (i in 0 until take) out[filled + i] = (data[filled + i].toInt() xor ks[i].toInt()).toByte()
            filled += take
            ks = ByteArray(0)
        }
        return out
    }

    private fun mask(key: ByteArray, idx: Int): ByteArray =
        hmac(key, "MASK".toByteArray() + byteArrayOf(idx.toByte()))

    private fun unmask(key: ByteArray, idx: Int, body: ByteArray): ByteArray {
        val mk = mask(key, idx)
        return ByteArray(body.size) { i ->
            (body[i].toInt() xor (mk[i % 32].toInt() and 0xFF) xor ((i * 31) and 0xFF)).toByte()
        }
    }

    private fun crc16(data: ByteArray): Int {
        var c = 0xFFFF
        for (b in data) {
            c = c xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) {
                c = if (c and 0x8000 != 0) ((c shl 1) xor 0x1021) and 0xFFFF else (c shl 1) and 0xFFFF
            }
        }
        return c
    }

    private fun be16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun be32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
        ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

    private fun concat(parts: List<ByteArray>): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var p = 0
        for (x in parts) { System.arraycopy(x, 0, out, p, x.size); p += x.size }
        return out
    }

    private fun signingCertDer(ctx: Context): ByteArray? = try {
        val pm = ctx.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES)
            info.signatures?.firstOrNull()?.toByteArray()
        }
    } catch (t: Throwable) { null }
}
