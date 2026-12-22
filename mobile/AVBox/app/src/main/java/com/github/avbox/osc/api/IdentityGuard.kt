package com.github.avbox.osc.api

import com.google.gson.JsonObject

/**
 * =============================================================================
 * APPID / APPKEY 身份一致性门禁（后台「应用管理-编辑」页顶部两项）
 * -----------------------------------------------------------------------------
 * 数据来源：
 *   本地    —— SecureConfig 分片解密结果 appid / appkey（apkgen 注入，进程内内存）
 *   服务端  —— act=ini 下发的 appkey，来自 api.php 用 ?app=<appid> 查出的
 *              $app_res = Db::table('app')->where('id', $appid)->find()
 *
 * 为什么 appkey 比对同时覆盖 appid：
 *   服务端先按请求里的 app 参数取应用记录，再把该记录的 appkey 写进 ini.msg。
 *   本地 appid 被改成另一个有效应用 id 时，服务端返回的是那个应用的 appkey，
 *   与本包注入的 appkey 不同 -> appkey-mismatch；
 *   本地 appid 被改成不存在的 id 时，app.php 直接 out(101) -> ini 解密失败 -> 同步失败。
 *   后台未来若在 ini.msg 显式下发 appid / app_id，这里也会做一次直接比对。
 *
 * 校验时机（「每次登录连接服务器」）：
 *   1. 冷启动握手成功后的首次 act=ini（SecureGate 门禁内）
 *   2. 每次 user_logon 之前重新拉一次 ini（requireFreshLogin）
 *   3. 运行期任何非 ini 的业务 act（SecureLinkV2.callV2 / callRawV2）
 *   4. AdminBootstrap.syncNow() 的每次即时同步（仓库页 / 个人中心回前台）
 *
 * 会话失效 / 校验失败一律视为未验证，绝不落盘 appkey 明文，只落状态字符串。
 * =============================================================================
 */
object IdentityGuard {

    const val KEY_STATE = "admin.identity.state"
    const val KEY_REASON = "admin.identity.reason"
    const val KEY_TIME = "admin.identity.time"

    @Volatile private var ok = false
    @Volatile private var reason = "not-checked"

    @JvmStatic fun verified(): Boolean = ok && SecureLinkV2.sessionValid()
    @JvmStatic fun reason(): String = reason

    @JvmStatic
    fun reset() {
        ok = false
        reason = "not-checked"
    }

    /** 常量时间比较，避免按字节差异逐位试探后台 appkey。 */
    private fun constantEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var d = 0
        for (i in a.indices) d = d or (a[i].code xor b[i].code)
        return d == 0
    }

    private fun fail(why: String): Boolean {
        ok = false
        reason = why
        com.github.avbox.osc.util.KV.put(KEY_STATE, "fail")
        com.github.avbox.osc.util.KV.put(KEY_REASON, why)
        com.github.avbox.osc.util.KV.put(KEY_TIME, System.currentTimeMillis())
        println("echo-identity-guard: FAIL $why")
        return false
    }

    private fun pass(): Boolean {
        ok = true
        reason = "ok"
        com.github.avbox.osc.util.KV.put(KEY_STATE, "pass")
        com.github.avbox.osc.util.KV.put(KEY_REASON, "ok")
        com.github.avbox.osc.util.KV.put(KEY_TIME, System.currentTimeMillis())
        println("echo-identity-guard: PASS appid=${SecureConfig.appid()}")
        return true
    }

    /** ini 解密成功后立即调用：不通过则调用方不得落 KV、不得写订阅地址。 */
    @JvmStatic
    fun verifyIni(msg: JsonObject): Boolean {
        if (!SecureConfig.ready()) return fail("config-not-ready")
        val localId = SecureConfig.appid()
        val localKey = SecureConfig.str("appkey")
        if (localId <= 0) return fail("no-local-appid")
        if (localKey.isEmpty()) return fail("no-local-appkey")

        val serverKey = str(msg, "appkey")
        if (serverKey.isEmpty()) return fail("no-server-appkey")
        // 不同应用记录由后台随机生成 appkey；这里同时把 appid 的归属钉死
        if (!constantEquals(serverKey, localKey)) return fail("appkey-mismatch")

        // 兼容后台显式下发 appid / app_id 的版本
        val explicit = firstInt(msg, "appid", "app_id", "appId")
        if (explicit > 0 && explicit != localId) return fail("appid-mismatch")

        if (!SecureLinkV2.sessionValid()) return fail("no-session")
        return pass()
    }

    /**
     * 每次登录前调用：重新拉一次 act=ini 并复核身份。
     * 后台刚改过 APPKEY / 应用归属时，旧缓存不会让登录继续通过。
     * 应在 IO 线程调用。
     */
    @JvmStatic
    fun requireFreshLogin(): Boolean {
        if (!SecureLinkV2.sessionValid()) return fail("no-session")
        val synced = try {
            AdminBootstrap.syncNow()
        } catch (t: Throwable) {
            false
        }
        if (!synced) return fail("ini-unavailable")
        return verified()
    }

    /** 供后台管理页只读展示：不输出任何密钥内容。 */
    @JvmStatic
    fun stateText(): String {
        val s = com.github.avbox.osc.util.KV.get(KEY_STATE, "unknown")
        return if (s == "pass") "已通过（appid=${SecureConfig.appid()}）" else "$s / ${reason()}"
    }

    private fun str(o: JsonObject, key: String): String {
        if (!o.has(key)) return ""
        val v = o.get(key) ?: return ""
        if (v.isJsonNull) return ""
        return try { v.asString.trim() } catch (t: Throwable) { "" }
    }

    private fun firstInt(o: JsonObject, vararg keys: String): Int {
        for (k in keys) {
            val s = str(o, k)
            val v = s.toIntOrNull() ?: continue
            if (v > 0) return v
        }
        return 0
    }
}
