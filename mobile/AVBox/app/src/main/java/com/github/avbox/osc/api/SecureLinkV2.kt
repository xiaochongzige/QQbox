package com.github.avbox.osc.api

import android.content.Context
import com.github.avbox.osc.net.HttpClients
import com.github.avbox.osc.net.LoopbackProxySelector
import com.github.avbox.osc.util.AppLog
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * =============================================================================
 * 协议 V2：前后端唯一配对 + 启动握手 + 全业务加密通道
 * -----------------------------------------------------------------------------
 * 握手失败 -> sessionValid()=false -> 门禁不进主界面；
 * AdminConfigClient / BackendUser 的所有 sync/callAct 都经 callV2()，
 * 会话无效时直接空转，不会向旧后台发出任何明文请求。
 *
 * 配对原理：
 *   旧后台没有 master/verify/config -> 解不开 p、签不出 X-Secure-Sig -> 前端拒绝
 *   旧 App 没有 v=2 / bid / 分片密钥 -> 后端 api.php 直接拒绝
 * =============================================================================
 */
object SecureLinkV2 {

    private const val TAG = "SecureLinkV2"

    data class Handshake(val ok: Boolean, val detail: String)

    @Volatile private var sid = ""
    @Volatile private var exp = 0L
    @Volatile private var activeEndpoint = ""
    @Volatile private var lastDetail = ""

    @JvmStatic fun sessionValid(): Boolean =
        sid.isNotEmpty() && System.currentTimeMillis() / 1000L < exp

    @JvmStatic fun activeEndpoint(): String = activeEndpoint
    @JvmStatic fun lastDetail(): String = lastDetail

    /**
     * 后台专用客户端。全局 network_security_config 必须放行明文 HTTP
     * （App 还要访问大量第三方 http 片源），因此证书固定放在运行时代码里：
     * pin 由分片解密得到，APK 静态文件里不会出现域名或指纹。
     * 生成器 pin 为空时（服务器尚未启用 TLS）自动跳过，部署 https 后回填即生效。
     */
    private fun client(): OkHttpClient? {
        val base = HttpClients.defaultClient ?: com.github.catvod.net.OkHttp.client() ?: return null
        val pin = SecureConfig.certPin()
        if (pin.isEmpty() || !SecureConfig.ready()) return base
        return try {
            val host = java.net.URI.create(SecureConfig.httpsEndpoint()).host ?: return base
            val pinner = okhttp3.CertificatePinner.Builder()
                .add(host, "sha256/$pin").build()
            base.newBuilder().certificatePinner(pinner).build()
        } catch (t: Throwable) { base }
    }

    private fun nonceHex(): String {
        val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return SecureConfig.hexString(b)
    }

    // ------------------------------------------------------------ 握手
    /** IO 线程调用。逐一尝试 https/http 端点，全部失败返回 ok=false。 */
    @JvmStatic
    fun handshake(ctx: Context): Handshake {
        resetSession()
        if (!SecureConfig.init(ctx)) {
            lastDetail = "config"
            return Handshake(false, lastDetail)
        }
        val eps = SecureConfig.endpoints()
        if (eps.isEmpty()) {
            lastDetail = "no-endpoint"
            return Handshake(false, lastDetail)
        }
        // 后台端点保留系统代理（ROM 代理常同时承担 DNS），其余动态 spider 链路直连
        LoopbackProxySelector.preferSystemProxy(
            eps.mapNotNull { ep ->
                try {
                    java.net.URI.create(ep).host?.takeIf { it.isNotEmpty() }
                } catch (t: Throwable) { null }
            }
        )
        var last = "no-response"
        for (ep in eps) {
            val r = tryHandshake(ep)
            if (r.ok) {
                activeEndpoint = ep
                lastDetail = "ok"
                return r
            }
            last = r.detail
        }
        lastDetail = last
        return Handshake(false, last)
    }

    private fun tryHandshake(ep: String): Handshake {
        val cli = client() ?: return Handshake(false, "no-http-client")
        val key = SecureConfig.masterEff()
        val n = nonceHex()
        val ts = (System.currentTimeMillis() / 1000L).toString()
        val bid = SecureConfig.buildId()

        val hello = JsonObject()
        hello.addProperty("bid", bid)
        hello.addProperty("ep", SecureConfig.epoch())
        hello.addProperty("v", 2)
        hello.addProperty("nonce", n)
        hello.addProperty("ts", ts)
        hello.addProperty("sig_digest", SecureConfig.certDigest())
        hello.addProperty("caps", "ini,user,card,notice")

        val p = SecureConfig.encryptEnvelope("req", hello.toString().toByteArray(Charsets.UTF_8))
        val sig = SecureConfig.hmacHex(key, ("REQ" + p + n + ts + bid).toByteArray(Charsets.UTF_8))
        val url = ep.trimEnd('/') + SecureConfig.apiPath() +
                  "?act=" + SecureConfig.handshakeAct() + "&app=" + SecureConfig.appid() + "&v=2"

        val body = FormBody.Builder()
            .add("p", p).add("sig", sig).add("n", n)
            .add("ts", ts).add("bid", bid).build()
        val req = Request.Builder().url(url).post(body)
            .header("User-Agent", "AVBox/SecureV2")
            .header("X-AVBox-V2", "1")
            .build()

        return try {
            cli.newBuilder().connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS).build()
                .newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return Handshake(false, "http-" + resp.code)
                    val raw = resp.body?.string().orEmpty()
                    val serverSig = resp.header("X-Secure-Sig").orEmpty()
                    if (serverSig.isEmpty()) return Handshake(false, "no-server-sig")
                    val root = JsonParser.parseString(raw).asJsonObject
                    val code = root.get("code")?.asInt ?: -1
                    val msg = root.get("msg")?.asString.orEmpty()
                    val t = root.get("t")?.asString.orEmpty()
                    if (code != 200 || msg.isEmpty()) return Handshake(false, "code-" + code)

                    // 服务端验签：假后台 / 中间人在这里被挡下
                    val want = SecureConfig.hmacHex(SecureConfig.verifyKey(),
                        ("RESP" + msg + t + n).toByteArray(Charsets.UTF_8))
                    if (!constantEquals(serverSig, want)) return Handshake(false, "bad-server-sig")

                    val plain = SecureConfig.decryptEnvelope("resp", msg)
                        ?: return Handshake(false, "session-decrypt-failed")
                    val ses = JsonParser.parseString(String(plain, Charsets.UTF_8)).asJsonObject
                    val s = ses.get("sid")?.asString.orEmpty()
                    val e = ses.get("exp")?.asLong ?: 0L
                    if (s.isEmpty() || e <= System.currentTimeMillis() / 1000L)
                        return Handshake(false, "bad-session")
                    sid = s; exp = e
                    AppLog.i("$TAG handshake ok")
                    Handshake(true, "ok")
                }
        } catch (t: Throwable) {
            Handshake(false, "io-" + (t.javaClass.simpleName ?: "err"))
        }
    }

    private fun constantEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var d = 0
        for (i in a.indices) d = d or (a[i].code xor b[i].code)
        return d == 0
    }

    private fun resetSession() {
        sid = ""; exp = 0L; activeEndpoint = ""
        // 新会话必须重新过一次 APPID/APPKEY 校验，不允许沿用上一次的通过态
        IdentityGuard.reset()
    }

    /** 除 act=ini（校验数据源本身）外，所有业务通道都要求身份已验证。 */
    private fun gateBusinessAct(act: String): Boolean {
        if (act == "ini") return true
        if (!IdentityGuard.verified()) {
            AppLog.e("$TAG blocked act=$act reason=${IdentityGuard.reason()}")
            println("echo-identity-gate: blocked act=$act reason=${IdentityGuard.reason()}")
            return false
        }
        return true
    }

    // ------------------------------------------------------------ 业务请求
    /**
     * 与 callV2 同一套 V2 门禁/签名，但返回业务 act 的原始响应体。
     * 用于 `api.php?act=dcjm` 这类 `die($jmdata)` 直出密文、不走 {code,msg,t}
     * 响应信封的接口；调用方自行解密并校验内容格式。
     */
    @JvmStatic
    fun callRawV2(act: String, params: Map<String, String> = emptyMap()): String? {
        if (!sessionValid()) return null
        if (!gateBusinessAct(act)) return null
        val cli = client() ?: return null
        val key = SecureConfig.masterEff()
        val n = nonceHex()
        val ts = (System.currentTimeMillis() / 1000L).toString()
        val bid = SecureConfig.buildId()

        val payload = JsonObject()
        payload.addProperty("act", act)
        payload.addProperty("sid", sid)
        payload.addProperty("ts", ts)
        payload.addProperty("nonce", n)
        for ((k, v) in params) payload.addProperty(k, v)

        val p = SecureConfig.encryptEnvelope("req", payload.toString().toByteArray(Charsets.UTF_8))
        val sig = SecureConfig.hmacHex(key, ("REQ" + p + n + ts + bid).toByteArray(Charsets.UTF_8))
        val url = activeEndpoint.trimEnd('/') + SecureConfig.apiPath() +
                  "?act=" + act + "&app=" + SecureConfig.appid() + "&v=2"
        val body = FormBody.Builder()
            .add("p", p).add("sig", sig).add("n", n)
            .add("ts", ts).add("bid", bid).add("sid", sid).build()
        val req = Request.Builder().url(url).post(body)
            .header("User-Agent", "AVBox/SecureV2")
            .header("X-AVBox-V2", "1").build()

        return try {
            cli.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string().orEmpty().takeIf { it.isNotEmpty() }
            }
        } catch (t: Throwable) {
            AppLog.e("$TAG callRawV2($act) failed ${t.javaClass.simpleName}")
            null
        }
    }

    /**
     * 所有 act 统一走这里。返回的是后端原始 {code,msg,time}（解密后），
     * 业务层解析逻辑完全不用改。会话无效时直接返回 null，绝不发明文请求。
     */
    @JvmStatic
    fun callV2(act: String, params: Map<String, String> = emptyMap()): JsonObject? {
        if (!sessionValid()) return null
        if (!gateBusinessAct(act)) return null
        val cli = client() ?: return null
        val key = SecureConfig.masterEff()
        val n = nonceHex()
        val ts = (System.currentTimeMillis() / 1000L).toString()
        val bid = SecureConfig.buildId()

        val payload = JsonObject()
        payload.addProperty("act", act)
        payload.addProperty("sid", sid)
        payload.addProperty("ts", ts)
        payload.addProperty("nonce", n)
        for ((k, v) in params) payload.addProperty(k, v)

        val p = SecureConfig.encryptEnvelope("req", payload.toString().toByteArray(Charsets.UTF_8))
        val sig = SecureConfig.hmacHex(key, ("REQ" + p + n + ts + bid).toByteArray(Charsets.UTF_8))
        val url = activeEndpoint.trimEnd('/') + SecureConfig.apiPath() +
                  "?act=" + act + "&app=" + SecureConfig.appid() + "&v=2"
        val body = FormBody.Builder()
            .add("p", p).add("sig", sig).add("n", n)
            .add("ts", ts).add("bid", bid).add("sid", sid).build()
        val req = Request.Builder().url(url).post(body)
            .header("User-Agent", "AVBox/SecureV2")
            .header("X-AVBox-V2", "1").build()

        return try {
            cli.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string().orEmpty()
                val serverSig = resp.header("X-Secure-Sig").orEmpty()
                val root = JsonParser.parseString(raw).asJsonObject
                val msg = root.get("msg")?.asString.orEmpty()
                val t = root.get("t")?.asString.orEmpty()
                if (serverSig.isEmpty() || msg.isEmpty()) return null
                val want = SecureConfig.hmacHex(SecureConfig.verifyKey(),
                    ("RESP" + msg + t + n).toByteArray(Charsets.UTF_8))
                if (!constantEquals(serverSig, want)) return null
                val plain = SecureConfig.decryptEnvelope("resp", msg) ?: return null
                JsonParser.parseString(String(plain, Charsets.UTF_8)).asJsonObject
            }
        } catch (t: Throwable) {
            AppLog.e("$TAG callV2($act) failed ${t.javaClass.simpleName}")
            null
        }
    }
}
