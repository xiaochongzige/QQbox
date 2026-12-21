package com.github.avbox.osc.api

import com.github.avbox.osc.util.AppLog
import com.google.gson.JsonParser
import java.net.URI

/**
 * 后台「是否开启后台接口加密」(ui_state_jk=y) 下的配置读取通道。
 *
 * 后台链路（本机后台源码实测）：
 *   extend/api/ini.php   ui_state_jk=y  -> app_json = {base}/api.php?act=jkjm
 *                        ui_state_dcjm=y -> app_jsonc = {base}/api.php?act=dcjm
 *   extend/api/jkjm.php  读 $app_res['app_json']（即「聚合接口」真实 URL）的内容，
 *                        用 livePass 的 key|iv 做 AES-128-CBC 后 base64 直出
 *   api.php              secv2 门禁：普通 OkHttp GET 只会拿到
 *                        {"code":400,"msg":"request rejected"}
 *
 * 因此这类 URL 不能当普通订阅地址拉，必须走 SecureLinkV2.callRawV2(act) 拿原始
 * 响应体，再按 include/global.php 的 aes(...,1) 复刻解密。
 *
 * 本模块只做三件事：识别加密 act、取明文、判定明文是不是可用配置；
 * 不参与线路选择、不写 KV、不决定回落顺序。
 */
object BackendEncryptedConfig {

    private const val TAG = "BackendEncryptedConfig"

    /** extend/api/ 下直出 AES 密文的 act。jkjm=聚合接口，dcjm=多仓，zbjm=直播。 */
    private val ENCRYPTED_ACTS = setOf("jkjm", "dcjm", "zbjm")
    private val ACT_RE = Regex("[?&]act=([A-Za-z0-9_]+)")

    /**
     * URL 是否指向后台自身的加密配置端点；是则返回 act 名，否则 null。
     * host + api_path 双重限定，避免第三方 URL 恰好带 act=jkjm 被误判。
     */
    @JvmStatic
    fun encryptedAct(url: String): String? {
        if (url.isEmpty()) return null
        val act = ACT_RE.find(url)?.groupValues?.get(1) ?: return null
        if (act !in ENCRYPTED_ACTS) return null
        val ep = SecureLinkV2.activeEndpoint()
        if (ep.isEmpty()) return null
        return try {
            val u = URI.create(url)
            val e = URI.create(ep)
            val sameHost = u.host?.equals(e.host, ignoreCase = true) == true
            val samePath = u.path.orEmpty().trimEnd('/') == SecureConfig.apiPath().trimEnd('/')
            if (sameHost && samePath) act else null
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * callRawV2 + AES-128-CBC(livePass key|iv) + base64 解密，返回明文。
     * 复杂度 O(n)，n 为配置字节数；瓶颈在 V2 请求的网络往返，不在解密。
     */
    @JvmStatic
    fun fetchPlain(act: String, params: Map<String, String> = emptyMap()): String? {
        val raw = SecureLinkV2.callRawV2(act, params) ?: return null
        val parts = BackConfig.livePassword().split("|")
        if (parts.size < 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            AppLog.e("$TAG livePass 不完整，无法解密 $act")
            return null
        }
        return try {
            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
            val key = javax.crypto.spec.SecretKeySpec(parts[0].toByteArray(Charsets.UTF_8), "AES")
            val iv = javax.crypto.spec.IvParameterSpec(parts[1].toByteArray(Charsets.UTF_8))
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key, iv)
            val ct = android.util.Base64.decode(raw.trim(), android.util.Base64.DEFAULT)
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Throwable) {
            AppLog.e("$TAG $act decrypt failed ${e.message}")
            null
        }
    }

    /**
     * 点播配置体校验：必须是 JSON 对象且带 sites / lives。
     * 用于挡掉 api.php 门禁错误信封 {"code":400,"msg":"request rejected"}
     * 被当成有效配置缓存/解析的情形。
     */
    @JvmStatic
    fun isVodConfig(body: String?): Boolean {
        if (body.isNullOrBlank()) return false
        return try {
            val root = JsonParser.parseString(body)
            if (!root.isJsonObject) return false
            val o = root.asJsonObject
            o.has("sites") || o.has("lives")
        } catch (e: Throwable) {
            false
        }
    }
}
