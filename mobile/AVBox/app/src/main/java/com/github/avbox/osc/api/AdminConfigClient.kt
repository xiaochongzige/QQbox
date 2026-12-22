package com.github.avbox.osc.api

import com.github.avbox.osc.net.HttpClients
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.KVKeys
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Request
import java.net.URI
import java.security.MessageDigest

/**
 * =============================================================================
 * AVBox <-> 后台协议层（secv2：对接信息全部由分片加密通道提供，本文件无明文）
 * 目标仓库: github.com/xiaochongzige/AVBox (fork，可自由修改)
 * -----------------------------------------------------------------------------
 * 协议（端点/路径/appid 均在运行时由 SecureConfig 解密得到）：
 *   POST {端点}{接口路径}?act=ini&app={appid}  (V2 密文载荷)
 *        -> bin2hex(RC4(HTTP_HOST, json)) 的 hex 密文
 *        -> 解密后 {"code":200,"msg":{...70字段...},"time":...}
 *   msg 内 app_json 指向主聚合接口 {base}/app/api.json（标准 TVBox 配置：
 *        sites[] 点播 / lives[] 直播 / parses[] / spider / wallpaper / flags）
 *   msg 内 app_jsonb 备用接口、app_jsonc 多仓接口 {base}/app/duocang.json
 *   msg 内还内联 site/zblist/storeHouse/analysis/home_ad/notice/level 业务数组
 *   「应用管理-编辑」页 91 字段中，密钥/注册/支付/邮件为服务端内部配置，
 *    不下发到客户端；客户端可消费的即 ini 的 msg。
 *
 * 线路控制（用户要求：所有点播/直播线路全部由后台控制）：
 *   把 app_json 规范化后写入 KVKeys.API_URL。ConfigLoader.awaitLoadConfig()
 *   从该键读订阅地址，ApiConfig.parseJson() 解析 sites/lives，因此点播与直播
 *   线路全部由后台 app/api.json 决定，前端不再提供手动增删/切换入口。
 *
 * 依赖：全部为项目已有依赖（OkHttp / Gson / KV / KVKeys / HttpClients / AppLog），
 *       不新增 gradle 依赖；不改变任何现有类的对外契约。
 * =============================================================================
 */
object AdminConfigClient {

    private const val TAG = "AdminConfig"

    // ------------------------------------------------------------ KV 键
    const val KEY_ENDPOINT = "admin_endpoint"
    const val KEY_APPID = "admin_appid"
    const val KEY_TOKEN = "admin_token"
    const val KEY_UID = "admin_uid"
    const val KEY_LAST_SYNC = "admin_last_sync"
    const val KEY_DISABLED = "admin_disabled"
    /** 整包解密后的 ini.msg JSON 缓存，BackConfig 从这里读全部字段。 */
    const val KEY_INI_MSG = "admin.ini.msg"
    const val KEY_APPKEY = "admin.appkey"
    const val KEY_PRIMARY = "admin.ini.app_json"
    const val KEY_BACKUP = "admin.ini.app_jsonb"
    const val KEY_DEPOT = "admin.ini.app_jsonc"

    // 端点 / appid / appkey 已迁移到 SecureConfig 分片通道，此处不再保留任何明文常量。
    // 以下两个占位常量仅为兼容旧 UI 引用（空值 / 0），真实值一律运行时解密获得。
    const val DEFAULT_ENDPOINT = ""
    const val DEFAULT_APPID = 0

    private val gson = Gson()
    private val HEX_RE = Regex("^[0-9a-fA-F]+$")

    // ------------------------------------------------------------ 配置读取
    @JvmStatic
    fun endpoint(): String {
        // 唯一配对：端点只来自分片解密结果，手动覆盖值不再生效。
        return if (SecureConfig.ready()) SecureConfig.endpoints().firstOrNull().orEmpty()
               else SecureLinkV2.activeEndpoint().trimEnd('/')
    }

    @JvmStatic
    fun setEndpoint(url: String) {
        KV.put(KEY_ENDPOINT, url.trimEnd('/'))
        KV.put(KEY_DISABLED, false)
    }

    @JvmStatic
    fun appid(): Int = SecureConfig.appid()

    @JvmStatic
    fun setAppid(v: Int) { KV.put(KEY_APPID, v) }

    /** appkey 只来自分片解密结果，不再从明文注入或 ini 明文下发读取。 */
    @JvmStatic
    fun appkey(): String = SecureConfig.str("appkey")

    /** 开箱即用：默认启用。用户显式禁用后才关闭。 */
    @JvmStatic
    fun isEnabled(): Boolean = KV.get(KEY_DISABLED, false) != true

    @JvmStatic
    fun setEnabled(b: Boolean) { KV.put(KEY_DISABLED, !b) }

    // ------------------------------------------------------------ HTTP
    private fun httpGet(url: String): String? {
        var client = HttpClients.defaultClient
        if (client == null) client = com.github.catvod.net.OkHttp.client()
        if (client == null) {
            AppLog.e("$TAG no okhttp client available")
            return null
        }
        val request = Request.Builder().url(url)
            .header("User-Agent", "AVBox/AdminConfigClient")
            .build()
        var response: okhttp3.Response? = null
        return try {
            response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                AppLog.e("$TAG http ${response.code} $url")
                null
            } else {
                response.body?.string()
            }
        } catch (e: Throwable) {
            AppLog.e("$TAG http failed $url ${e.message}")
            null
        } finally {
            response?.close()
        }
    }

    // ------------------------------------------------------------ 加密协议复刻
    /** RC4：与 PHP Encrypted()/mi_rc4() 的 KSA + PRGA 逐字节等价。 */
    @JvmStatic
    fun rc4(key: ByteArray, data: ByteArray): ByteArray {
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

    /** PHP bin2hex(Encrypted(HTTP_HOST, json)) -> 明文 JSON。密钥 = URL 的 host[:port]。 */
    @JvmStatic
    fun decryptIni(endpoint: String, hex: String): String? {
        return try {
            val host = try {
                val u = URI.create(endpoint)
                if (u.port > 0) u.host + ":" + u.port else u.host
            } catch (e: Throwable) {
                endpoint.removePrefix("http://").removePrefix("https://")
            }
            val clean = hex.trim()
            val raw = ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            String(rc4(host.toByteArray(Charsets.UTF_8), raw), Charsets.UTF_8)
        } catch (e: Throwable) {
            AppLog.e("$TAG decryptIni failed ${e.message}")
            null
        }
    }

    /** Arr_sign：复刻 include/global.php，排除 sign/app/act 后拼 k=v& + appkey，md5。 */
    @JvmStatic
    fun arrSign(params: Map<String, String>, appkey: String): String {
        val sb = StringBuilder()
        for ((k, v) in params) {
            if (k == "sign" || k == "app" || k == "act") continue
            sb.append(k).append('=').append(v).append('&')
        }
        sb.append(appkey)
        return md5(sb.toString())
    }

    @JvmStatic
    fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }
    }

    /** 规范化后台下发的接口地址：空取默认、相对补 base、去掉 scheme 后多余斜杠。 */
    @JvmStatic
    fun resolveUrl(base: String, raw: String?, defaultPath: String): String {
        val v = raw?.trim().orEmpty()
        val s = when {
            v.isEmpty() -> base + defaultPath
            v.startsWith("http://") || v.startsWith("https://") -> v
            v.startsWith("/") -> base + v
            else -> base + "/" + v
        }
        val idx = s.indexOf("://")
        if (idx < 0) return s
        val head = s.substring(0, idx + 3)
        val tail = s.substring(idx + 3).replace(Regex("/{2,}"), "/")
        return head + tail
    }

    // ------------------------------------------------------------ 主流程
    /**
     * 拉取后台 ini（唯一权威下发），解密后整包落 KV，并把主聚合接口写入订阅地址。
     * 返回 true 表示成功解密并应用。应在 startInit() 之前、IO 线程调用。
     */
    @JvmStatic
    fun sync(applySubscription: Boolean = true): Boolean {
        // 握手会话无效时不发任何请求：避免门禁前泄露明文 / 连到旧后台
        if (!SecureLinkV2.sessionValid()) return false
        val base = SecureLinkV2.activeEndpoint().trimEnd('/')
        if (base.isEmpty()) return false
        val root = SecureLinkV2.callV2("ini", emptyMap()) ?: return false
        if (root.has("code") && root.get("code").asInt != 200) {
            AppLog.e("$TAG ini code != 200")
            return false
        }
        // V2 外层解密后，msg 可能是对象，也可能仍是后台内部的 hex 密文（infojm=y）
        val el = root.get("msg") ?: return false
        val msg: JsonObject = when {
            el.isJsonObject -> el.asJsonObject
            el.isJsonPrimitive -> {
                val s = el.asString
                val plain = if (s.trim().matches(HEX_RE)) decryptIni(base, s) else s
                if (plain.isNullOrEmpty()) return false
                try { JsonParser.parseString(plain).asJsonObject } catch (e: Throwable) { return false }
            }
            else -> return false
        }

        // 身份门禁：APPID / APPKEY 必须和后台「应用管理-编辑」一致，才允许落配置。
        // 不一致时既不写整包缓存也不写订阅地址，后续功能读不到后台数据。
        if (!IdentityGuard.verifyIni(msg)) return false

        // 整包缓存：BackConfig 的所有 getter 从这里读，70 字段全覆盖
        KV.put(KEY_INI_MSG, gson.toJson(msg))
        applyIniPayload(msg)

        if (applySubscription) applySubscriptionFromIni(base, msg)
        KV.put(KEY_LAST_SYNC, System.currentTimeMillis())
        AppLog.i("$TAG ini applied, fields=${msg.size()}")
        return true
    }

    /**
     * 把 ini.msg 的每个字段落到 KV：
     *   标量 -> admin.ini.<key>；数组 -> admin.arr.<key>（JSON 字符串）
     * 这样后台「应用管理-编辑」下发的每一项都能被前端读到，无需逐个硬编码。
     */
    @JvmStatic
    fun applyIniPayload(msg: JsonObject) {
        for ((k, v) in msg.entrySet()) {
            if (v == null || v.isJsonNull) continue
            if (v.isJsonArray || v.isJsonObject) {
                KV.put("admin.arr.$k", gson.toJson(v))
            } else {
                KV.put("admin.ini.$k", v.asString)
            }
        }
        val appkey = msg.get("appkey")?.asString.orEmpty()
        if (appkey.isNotEmpty()) KV.put(KEY_APPKEY, appkey)
    }

    /** 线路全由后台控制：把 app_json 写进 KVKeys.API_URL。 */
    @JvmStatic
    fun applySubscriptionFromIni(base: String, msg: JsonObject) {
        val primary = resolveUrl(base, msg.get("app_json")?.asString, "/app/api.json")
        val backup = resolveUrl(base, msg.get("app_jsonb")?.asString, "")
        val depot = resolveUrl(base, msg.get("app_jsonc")?.asString, "/app/duocang.json")
        KV.put(KEY_PRIMARY, primary)
        if (backup.isNotEmpty() && backup != base) KV.put(KEY_BACKUP, backup)
        KV.put(KEY_DEPOT, depot)

        val current = KV.get(KVKeys.API_URL, "")
        if (current != primary) {
            KV.put(KVKeys.API_URL, primary)
            // lives[] 同在该 api.json 内，直播线路由同一订阅下发，清空独立直播源
            KV.put(KVKeys.LIVE_API_URL, "")
            KV.put(KVKeys.API_LINE_SOURCE, "")
            KV.put(KVKeys.LIVE_API_LINE_SOURCE, "")
            AppLog.i("$TAG subscription <- backend: $primary")
        }
    }

    // ------------------------------------------------------------ 业务接口
    /** V2 统一通道：所有 act 走加密 + 服务端验签，会话无效直接空转。 */
    @JvmStatic
    fun callAct(act: String, params: Map<String, String> = emptyMap()): JsonObject? {
        if (!SecureLinkV2.sessionValid()) return null
        return SecureLinkV2.callV2(act, params)
    }

    @JvmStatic
    fun login(user: String, pwd: String): String? {
        if (!IdentityGuard.requireFreshLogin()) return null
        val r = callAct("user_logon", mapOf("user" to user, "pwd" to pwd, "reg_in" to "AVBox"))
            ?: return null
        if (r.get("code")?.asInt != 200) return null
        val msg = r.getAsJsonObject("msg") ?: return null
        val token = msg.get("token")?.asString ?: return null
        KV.put(KEY_TOKEN, token)
        msg.get("uid")?.let { KV.put(KEY_UID, it.asString) }
        return token
    }

    @JvmStatic fun getInfo() = callAct("get_info", mapOf("token" to KV.get(KEY_TOKEN, "")))
    @JvmStatic fun getVip() = callAct("get_vip", mapOf("token" to KV.get(KEY_TOKEN, "")))
    @JvmStatic fun clock() = callAct("clock", mapOf("token" to KV.get(KEY_TOKEN, "")))
    @JvmStatic fun useCard(kami: String) = callAct("card", mapOf(
        "token" to KV.get(KEY_TOKEN, ""), "kami" to kami))
    @JvmStatic fun goods() = callAct("goods")
    @JvmStatic fun notices(pg: Int = 1) = callAct("notice", mapOf("pg" to pg.toString()))

    @JvmStatic
    fun lastSyncText(): String {
        val t = KV.get(KEY_LAST_SYNC, 0L)
        return if (t == 0L) "尚未同步" else
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date(t))
    }
}
