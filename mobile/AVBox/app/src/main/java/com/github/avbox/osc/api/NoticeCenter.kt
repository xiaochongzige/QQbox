package com.github.avbox.osc.api

import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.KV
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

/**
 * =============================================================================
 * 公告中心：内容抽取、未读角标、首页一次性跑马灯
 * -----------------------------------------------------------------------------
 * - 后台 extend/api/notice.php 返回 [{content, date, name}]，id desc（最新在前）：
 *      content = 公告正文；date = 发布时间；name = 发布者（管理员/用户组）。
 *      旧实现优先取 name，导致弹窗只显示「管理员」，这里固定优先取 content。
 * - 未读：把每条公告正文做 SHA-256 取前 16 位作为 id，已读 id 集持久化到 KV；
 *      unread = 当前公告里不在已读集里的条数，打开公告弹窗即全部标记已读。
 * - 首页跑马灯：signature = 登录态指纹 + 公告集签名；进程内领取一次展示窗口，
 *      跑马灯持续循环滚动，到 BackConfig.noticeMarqueeSeconds() 秒自动关闭；
 *      切 tab / 旋转 / 重组合不重复出现，冷启动或「新公告 / 新登录」才重新展示。
 * - 所有网络动作在 sync() 内完成，调用方须放 IO 线程（Dispatchers.IO）。
 * 复杂度：公告条数 n（后台 ENUMS 分页，通常 <= 20），hash/去重为 O(n)。
 * =============================================================================
 */
object NoticeCenter {

    private const val TAG = "NoticeCenter"
    private const val K_READ = "notice.read.ids"
    private const val K_LAST_SIG = "notice.last.sig"
    private const val K_SESSION = "notice.session"
    private const val K_MARQUEE_PLAYED = "notice.marquee.played"

    data class Marquee(val text: String = "", val signature: String = "")

    private val _items = MutableStateFlow<List<String>>(emptyList())
    val items: StateFlow<List<String>> = _items.asStateFlow()

    private val _unread = MutableStateFlow(0)
    val unread: StateFlow<Int> = _unread.asStateFlow()

    private val _marquee = MutableStateFlow(Marquee())
    val marquee: StateFlow<Marquee> = _marquee.asStateFlow()

    /** 进程内已展示过公告条的 signature；冷启动会清空，切 tab / 旋转不会重复出现。 */
    @Volatile
    private var marqueeWindowOwner = ""

    /** 公告条关闭的绝对时刻（epoch ms）；0 = 常驻不关闭。全局持有，组合重建不重置。 */
    @Volatile
    private var marqueeDeadline = 0L

    private val _marqueeVisible = MutableStateFlow(false)
    val marqueeVisible: StateFlow<Boolean> = _marqueeVisible.asStateFlow()

    @JvmStatic fun marqueeDeadline(): Long = marqueeDeadline

    /** 后台 notice[] / ini 内联 notice[] 统一抽成「公告正文」列表。 */
    @JvmStatic
    fun lines(arr: JsonArray?): List<String> {
        if (arr == null || arr.size() == 0) return emptyList()
        return arr.mapNotNull { e ->
            val s = if (e.isJsonObject) {
                val o = e.asJsonObject
                // content 才是公告内容；name 是发布者，只能作为没有 content 时的兜底
                listOf("content", "text", "msg", "title", "name")
                    .firstNotNullOfOrNull { k -> jsonStr(o, k) }
                    ?: e.toString()
            } else {
                runCatching { e.asString }.getOrNull() ?: e.toString()
            }
            s.trim().takeIf { it.isNotEmpty() }
        }
    }

    /** 安全读取 JSON 字符串字段：非 primitive / JsonNull 一律返回 null。 */
    private fun jsonStr(o: JsonObject, key: String): String? {
        if (!o.has(key)) return null
        val e = o.get(key) ?: return null
        if (e.isJsonNull || !e.isJsonPrimitive) return null
        val s = runCatching { e.asString }.getOrNull() ?: return null
        return s.trim().takeIf { it.isNotEmpty() }
    }

    private fun idOf(text: String): String = try {
        val d = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        d.take(8).joinToString("") { "%02x".format(it) }
    } catch (t: Throwable) {
        // MessageDigest 不可用时退化成正文自身，保证去重/角标逻辑仍能跑
        text.replace("\n", "")
    }

    private fun readIds(): Set<String> =
        try { KV.get(K_READ, "").split('\n').filter { it.isNotEmpty() }.toSet() }
        catch (t: Throwable) { emptySet() }

    private fun saveReadIds(ids: Set<String>) {
        try { KV.put(K_READ, ids.sorted().joinToString("\n")) } catch (t: Throwable) { /* ignore */ }
    }

    private fun setOfLines(list: List<String>): String =
        if (list.isEmpty()) "" else list.joinToString("|") { idOf(it) }

    /** 登录态指纹：token + 账号；新用户登录必然变化。 */
    private fun sessionFingerprint(): String = try {
        idOf(UserSession.token() + ":" + UserSession.account())
    } catch (t: Throwable) {
        ""
    }

    /**
     * 登录 / 退出时调用：换账号后清空已读集与跑马灯播放记录，
     * 让新用户看到未读角标并重新滚动一次最新公告。
     */
    @JvmStatic
    @Synchronized
    fun onSessionChanged() {
        val fp = sessionFingerprint()
        if (fp == KV.get(K_SESSION, "")) return
        KV.put(K_SESSION, fp)
        KV.put(K_READ, "")
        KV.put(K_MARQUEE_PLAYED, "")
        KV.put(K_LAST_SIG, "")
        _unread.value = 0
        AppLog.i("$TAG session-changed fp=$fp")
    }

    /** 打开公告弹窗即标记全部已读，角标清零。 */
    @JvmStatic
    @Synchronized
    fun markAllRead() {
        saveReadIds(_items.value.map { idOf(it) }.toSet())
        _unread.value = 0
    }

    /**
     * 消费一次跑马灯播放权：同一 signature 全局只允许一次。
     * 用 KV 而不是 remember，保证切 tab / 旋转 / 冷启动也不会重复滚动。
     */
    @JvmStatic
    @Synchronized
    fun consumeMarqueeOnce(signature: String): Boolean {
        if (signature.isEmpty()) return false
        if (KV.get(K_MARQUEE_PLAYED, "") == signature) return false
        KV.put(K_MARQUEE_PLAYED, signature)
        return true
    }

    /**
     * 打开「公告条展示窗口」：由 sync() 调用，状态放在进程级而不是组合里。
     * 同一进程、同一公告集只开一次；冷启动（进程重建）会重新开，
     * 新公告或新登录改变 signature 会立刻重开并展示最新公告。
     * 关闭时间用绝对时刻记，启动广告 / 隐藏组合重组合不会提前把窗口关掉。
     */
    @JvmStatic
    @Synchronized
    fun openMarqueeWindow(signature: String, seconds: Int) {
        if (signature.isEmpty()) return
        if (marqueeWindowOwner == signature && marqueeDeadline != 0L) return
        marqueeWindowOwner = signature
        marqueeDeadline = if (seconds > 0) System.currentTimeMillis() + seconds * 1000L else 0L
        _marqueeVisible.value = true
    }

    /** 到时关闭公告条；只改全局可见状态，不影响 marquee 数据本身。 */
    @JvmStatic
    @Synchronized
    fun closeMarqueeWindow() {
        if (!_marqueeVisible.value) return
        _marqueeVisible.value = false
    }

    /** 拉公告、刷新未读与首页跑马灯数据。必须在 IO 线程调用。 */
    @JvmStatic
    @Synchronized
    fun sync(): List<String> {
        onSessionChanged()
        val r = BackendUser.notice()
        val fromApi = if (r != null && r.ok) lines(r.arr()) else emptyList()
        val fromIni = lines(BackConfig.noticeList())
        val list = when {
            fromApi.isNotEmpty() -> fromApi
            fromIni.isNotEmpty() -> fromIni
            else -> emptyList()
        }
        val sig = setOfLines(list)
        val last = KV.get(K_LAST_SIG, "")
        if (sig != last) {
            KV.put(K_LAST_SIG, sig)
            // 新公告：旧的跑马灯播放记录作废，允许再滚动一次
            KV.put(K_MARQUEE_PLAYED, "")
            AppLog.i("$TAG notice-set changed size=${list.size}")
        }
        val read = readIds()
        _items.value = list
        _unread.value = list.count { idOf(it) !in read }
        val signature = idOf(sessionFingerprint() + "|" + sig)
        _marquee.value = Marquee(
            // 跑马灯把全部公告串成一行循环滚动（notice.php 按 id desc，最新在前），
            // 分隔符留足空白，短公告也能看出滚动效果
            text = list.joinToString("　｜　"),
            signature = signature,
        )
        // 窗口由 sync() 统一开，不在 Composable 里领取：启动广告背后的隐藏组合
        // 会先消费一次播放权，导致首页真正可见时公告条已经关掉。
        openMarqueeWindow(signature, BackConfig.noticeMarqueeSeconds())
        return list
    }

    /** 弹窗文案：优先真实公告内容，网络异常时给可读中文提示。 */
    @JvmStatic
    fun dialogItems(): List<String> {
        val list = _items.value
        if (list.isNotEmpty()) return list
        return listOf("暂无公告")
    }
}
