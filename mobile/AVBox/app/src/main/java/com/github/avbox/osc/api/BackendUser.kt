package com.github.avbox.osc.api

import com.github.avbox.osc.util.AppLog
import com.google.gson.JsonElement

/**
 * =============================================================================
 * 后台「用户管理」接口客户端（secv2：全部走 SecureLinkV2 加密通道）
 * -----------------------------------------------------------------------------
 * 请求参数整体封装进 V2 密文载荷（HMAC-CTR + RC4 + HMAC-SHA256 签名），
 * 响应经服务端验签后解密，业务层拿到的仍是原始 {code,msg,time}。
 * 握手会话无效时直接返回 null，不向任何地址发明文请求。
 * 依赖全部为项目已有组件（Gson / AppLog），无新增 gradle 依赖。
 * =============================================================================
 */
object BackendUser {

    private const val TAG = "BackendUser"

    data class Reply(
        val code: Int,
        /** msg 为字符串时的文本（错误提示 / 成功文案）。 */
        val msgText: String,
        /** 原始 msg 元素：可能是对象（登录/信息）、数组（积分商品）、字符串。 */
        val msg: JsonElement?,
        val raw: String,
    ) {
        val ok: Boolean get() = code == 200
        fun obj(): com.google.gson.JsonObject? =
            if (msg != null && msg.isJsonObject) msg.asJsonObject else null
        fun arr(): com.google.gson.JsonArray? =
            if (msg != null && msg.isJsonArray) msg.asJsonArray else null
    }

    /** V2 统一通道：会话无效直接空转；成功则返回后端原始 {code,msg,time}。 */
    @JvmStatic
    fun call(act: String, params: Map<String, String> = emptyMap()): Reply? {
        if (!SecureLinkV2.sessionValid()) return null
        val o = SecureLinkV2.callV2(act, params) ?: return null
        return try {
            val code = o.get("code")?.asInt ?: -1
            val m: JsonElement? = o.get("msg")
            val text = if (m != null && m.isJsonPrimitive && !m.isJsonNull) {
                try { m.asString } catch (e: Throwable) { "" }
            } else ""
            Reply(code, text, m, o.toString())
        } catch (e: Throwable) {
            AppLog.e("$TAG call($act) bad json: ${e.message}")
            null
        }
    }

    // ------------------------------------------------------------ 用户管理业务接口
    /** 登录：extend/api/user_logon.php，参数 account/password/markcode。 */
    @JvmStatic
    fun login(account: String, password: String, markcode: String): Reply? = call(
        "user_logon", mapOf(
            "account" to account,
            "password" to password,
            "markcode" to markcode,
        )
    )

    /** 注册：extend/api/user_reg.php，参数 name/user/password/inv/markcode。 */
    @JvmStatic
    fun register(name: String, user: String, password: String, markcode: String, inv: String = "0"): Reply? = call(
        "user_reg", mapOf(
            "name" to name,
            "user" to user,
            "password" to password,
            "inv" to inv,
            "markcode" to markcode,
        )
    )

    /** 用户信息：extend/api/get_info.php，msg 为 user_info 对象。 */
    @JvmStatic
    fun info(token: String): Reply? = call("get_info", mapOf("token" to token))

    /** 会员验证：extend/api/get_vip.php，code=200 有效 / 201 失效。 */
    @JvmStatic
    fun vip(token: String): Reply? = call("get_vip", mapOf("token" to token))

    /** 积分商品列表：extend/api/get_fenAll.php，msg 为数组。 */
    @JvmStatic
    fun fenAll(): Reply? = call("get_fenAll")

    /** 积分兑换：extend/api/get_fen.php，参数 token/fid/mark。 */
    @JvmStatic
    fun fen(token: String, fid: String, mark: String = ""): Reply? = call(
        "get_fen", mapOf("token" to token, "fid" to fid, "mark" to mark)
    )

    /** 卡密充值：extend/api/card.php，logon_way=0 时用 account/token/kami。 */
    @JvmStatic
    fun card(token: String, account: String, kami: String): Reply? = call(
        "card", mapOf("token" to token, "account" to account, "kami" to kami)
    )

    /** 商品列表：extend/api/goods.php。 */
    @JvmStatic
    fun goods(): Reply? = call("goods")

    /** 签到：extend/api/clock.php。 */
    @JvmStatic
    fun clock(token: String): Reply? = call("clock", mapOf("token" to token))

    /** 公告：extend/api/notice.php。 */
    @JvmStatic
    fun notice(pg: Int = 1): Reply? = call("notice", mapOf("pg" to pg.toString()))

}
