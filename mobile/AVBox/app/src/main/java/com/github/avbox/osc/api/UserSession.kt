package com.github.avbox.osc.api

import android.content.Context
import android.provider.Settings
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.KV
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

/**
 * =============================================================================
 * 登录态 / 用户资料（对接后台 user_logon / user_reg / get_info / get_vip）
 * -----------------------------------------------------------------------------
 * - 会话全量持久化到 KV，冷启动自动恢复；StateFlow 供 Compose 观察登录变化。
 * - vip 判定对齐 extend/api/user_logon.php 与 get_info.php：
 *     999999999 = 永久会员；888888888 = 免费模式（mode=n，全员会员）；
 *     其余为 Unix 秒时间戳，> now 即有效会员。
 * - 所有网络方法为同步阻塞，调用方须放 IO 线程（Dispatchers.IO）。
 * =============================================================================
 */
object UserSession {

    private const val TAG = "UserSession"
    private const val K_TOKEN = "user.token"
    private const val K_ID = "user.id"
    private const val K_USER = "user.account"
    private const val K_NAME = "user.name"
    private const val K_PIC = "user.pic"
    private const val K_VIP = "user.vip"
    private const val K_FEN = "user.fen"
    private const val K_EMAIL = "user.email"
    private const val K_PHONE = "user.phone"
    private const val K_INV = "user.inv"
    private const val K_KAM = "user.kam"
    private const val K_DEVICE = "user.device_code"

    data class Profile(
        val token: String = "",
        val id: String = "",
        val user: String = "",
        val name: String = "",
        val pic: String = "",
        val vip: String = "",
        val fen: String = "",
        val email: String = "",
        val phone: String = "",
        val inv: String = "",
        val kam: String = "",
    ) {
        val loggedIn: Boolean get() = token.isNotEmpty()
        val displayName: String get() = name.ifEmpty { user }
    }

    private val _state = MutableStateFlow(load())
    val state: StateFlow<Profile> get() = _state

    /** 同步快照，供非 Compose 代码（如权限判定）读取。 */
    @JvmStatic fun current(): Profile = _state.value

    private fun load(): Profile = Profile(
        token = KV.get(K_TOKEN, ""),
        id = KV.get(K_ID, ""),
        user = KV.get(K_USER, ""),
        name = KV.get(K_NAME, ""),
        pic = KV.get(K_PIC, ""),
        vip = KV.get(K_VIP, ""),
        fen = KV.get(K_FEN, ""),
        email = KV.get(K_EMAIL, ""),
        phone = KV.get(K_PHONE, ""),
        inv = KV.get(K_INV, ""),
        kam = KV.get(K_KAM, ""),
    )

    @JvmStatic fun token(): String = KV.get(K_TOKEN, "")
    @JvmStatic fun account(): String = KV.get(K_USER, "")
    @JvmStatic fun isLoggedIn(): Boolean = token().isNotEmpty()

    /** 会员判定：与后台 mode 语义一致。 */
    @JvmStatic
    fun isVip(): Boolean {
        val p = load()
        if (!p.loggedIn) return false
        val v = p.vip.trim()
        if (v == "999999999" || v == "888888888") return true
        val exp = v.toLongOrNull() ?: return false
        return exp > System.currentTimeMillis() / 1000L
    }

    @JvmStatic
    fun vipLabel(): String = when {
        !isLoggedIn() -> "未登录"
        isVip() -> "会员"
        else -> "普通用户"
    }

    /** 稳定机器码：优先 ANDROID_ID，取不到则持久化一个 UUID。 */
    @JvmStatic
    fun deviceCode(context: Context): String {
        var code = ""
        try {
            code = Settings.Secure.getString(
                context.applicationContext.contentResolver,
                Settings.Secure.ANDROID_ID
            ).orEmpty()
        } catch (e: Throwable) {
            AppLog.e("$TAG android_id failed ${e.message}")
        }
        if (code.isEmpty() || code == "9774d56d682e549c") {
            code = KV.get(K_DEVICE, "")
            if (code.isEmpty()) {
                code = UUID.randomUUID().toString().replace("-", "")
                KV.put(K_DEVICE, code)
            }
        }
        return code
    }

    private fun s(o: JsonObject?, key: String): String {
        if (o == null || !o.has(key)) return ""
        val v = o.get(key) ?: return ""
        if (v.isJsonNull) return ""
        return try { v.asString } catch (e: Throwable) { "" }
    }

    /** 应用 get_info 的 msg（user_info 对象）。 */
    @JvmStatic
    fun applyInfo(msg: JsonObject?) {
        if (msg == null) return
        KV.put(K_ID, s(msg, "id"))
        KV.put(K_USER, s(msg, "user"))
        KV.put(K_NAME, s(msg, "name"))
        KV.put(K_PIC, s(msg, "pic"))
        KV.put(K_VIP, s(msg, "vip"))
        KV.put(K_FEN, s(msg, "fen"))
        KV.put(K_EMAIL, s(msg, "email"))
        KV.put(K_PHONE, s(msg, "phone"))
        KV.put(K_INV, s(msg, "inv"))
        KV.put(K_KAM, s(msg, "kam"))
        _state.value = load()
    }

    /** 应用 user_logon 的 msg：{token, info{...}}。返回是否成功登录。 */
    @JvmStatic
    fun applyLogin(msg: JsonObject?): Boolean {
        if (msg == null) return false
        val token = s(msg, "token")
        if (token.isEmpty()) return false
        KV.put(K_TOKEN, token)
        val info = if (msg.has("info") && msg.get("info").isJsonObject) {
            msg.getAsJsonObject("info")
        } else null
        if (info != null) applyInfo(info) else _state.value = load()
        // 新用户登录：重置公告已读集与首页跑马灯播放记录，按新用户身份重算角标
        NoticeCenter.onSessionChanged()
        AppLog.i("$TAG login applied user=${account()}")
        return true
    }

    @JvmStatic
    fun logout() {
        for (k in listOf(
            K_TOKEN, K_ID, K_USER, K_NAME, K_PIC, K_VIP, K_FEN,
            K_EMAIL, K_PHONE, K_INV, K_KAM
        )) KV.put(k, "")
        _state.value = load()
        RepoAccess.onSessionChanged()
        NoticeCenter.onSessionChanged()
        AppLog.i("$TAG logout")
    }

    // ------------------------------------------------------------ 业务动作（IO 线程调用）
    /**
     * 登录。成功返回 null（无错误），失败返回可直接展示的中文提示。
     * 登录后立即拉一次 get_info 补全 email/phone/kam 等字段。
     */
    @JvmStatic
    fun login(context: Context, account: String, password: String): String? {
        // 每次登录连接服务器前重拉 ini 复核 APPID/APPKEY，防止后台改过身份后本地缓存仍放行
        if (!IdentityGuard.requireFreshLogin()) return "应用身份校验失败，无法连接服务器"
        val r = BackendUser.login(account, password, deviceCode(context))
            ?: return "无法连接服务器"
        // secv2 的 sl_out_v2 把非 200 的 msg 统一换成 "request rejected"，
        // 顶层 code 才是真实业务码（113 = 账号密码不正确）。按 code 归一，
        // 未注册 / 密码错误等失败一律给「账号密码错误」，不暴露后台英文文案。
        if (!r.ok) return "账号密码错误"
        if (!applyLogin(r.obj())) return "登录返回数据异常"
        // 补全资料（失败不阻断登录）
        val info = BackendUser.info(token())
        if (info != null && info.ok) applyInfo(info.obj())
        RepoAccess.onSessionChanged()
        return null
    }

    /**
     * 注册。成功后自动用同账号密码登录，返回 null 表示已登录。
     * 后台 user_reg 成功仅返回 code=200 文案，不含 token，故需二次登录。
     */
    @JvmStatic
    fun register(context: Context, name: String, user: String, password: String): String? {
        val r = BackendUser.register(name, user, password, deviceCode(context))
            ?: return "无法连接服务器"
        // 非 200 的 msg 在 secv2 下被隐藏成 "request rejected"，只按 code 归一
        if (!r.ok) return "注册失败（${r.code}）"
        return login(context, user, password)
    }

    /** 刷新资料，返回是否成功。 */
    @JvmStatic
    fun refresh(): Boolean {
        if (!isLoggedIn()) return false
        val r = BackendUser.info(token()) ?: return false
        if (!r.ok) return false
        applyInfo(r.obj())
        return true
    }

    /** 卡密兑换，返回提示文案（成功/失败都给可展示文本）。 */
    @JvmStatic
    fun redeemCard(kami: String): String {
        if (!isLoggedIn()) return "请先登录"
        val r = BackendUser.card(token(), account(), kami) ?: return "无法连接服务器"
        refresh()
        return r.msgText.ifEmpty { if (r.ok) "兑换成功" else "兑换失败（${r.code}）" }
    }

    /** 积分兑换（fid 来自 get_fenAll），返回提示文案。 */
    @JvmStatic
    fun exchangeFen(fid: String, mark: String = ""): String {
        if (!isLoggedIn()) return "请先登录"
        val r = BackendUser.fen(token(), fid, mark) ?: return "无法连接服务器"
        refresh()
        return r.msgText.ifEmpty { if (r.ok) "兑换成功" else "兑换失败（${r.code}）" }
    }

    /**
     * 签到，返回提示文案。
     * extend/api/clock.php：147 = 今天已经签到过，200 = 签到成功。
     * secv2 的 sl_out_v2 会把非 200 的 msg 换成 "request rejected"，
     * 所以必须按顶层 code 归一，不能用 msgText 直接展示。
     */
    @JvmStatic
    fun clock(): String {
        if (!isLoggedIn()) return "请先登录"
        val r = BackendUser.clock(token()) ?: return "无法连接服务器"
        refresh()
        return when (r.code) {
            147 -> "重复签到"
            200 -> "签到成功"
            else -> "签到失败（${r.code}）"
        }
    }
}
