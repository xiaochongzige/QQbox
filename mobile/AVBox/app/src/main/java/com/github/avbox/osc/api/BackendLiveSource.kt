package com.github.avbox.osc.api

import com.github.avbox.osc.base.App
import com.github.avbox.osc.io.FileUtils
import com.github.avbox.osc.net.HttpClients
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.KVKeys
import com.github.avbox.osc.util.MD5
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * =============================================================================
 * 底部「直播」按钮的直播源优先级决策（用户指定）
 * -----------------------------------------------------------------------------
 * 优先级：
 *   1) 后台直播接口里的直播源（优先）：
 *      - ini.msg.liveUrl：后台「应用管理-编辑」里填的没加密直播地址
 *        （edit.php:202 原注：开则优先使用这里的地址）
 *      - 未配置时按后台 extend/api/ini.php:15-16 兜底为 {endpoint}/app/live.txt
 *      - ini.zblist[] 的 zbUrl（后台「直播线路」表 status=y 的项）
 *      判定「存在」= HTTP 200 且响应体是直播源（#genre# / #EXTM3U / lives JSON / 频道行）。
 *   2) 后台直播接口不存在（404 / 空 / 非直播内容）时回落「线路接口」：
 *      清空 KVKeys.LIVE_API_URL，ApiConfig.effectiveLiveUrl() 自然回落到
 *      KVKeys.API_URL（主线路 api.json 的 lives[]），由 ConfigLoader 常规解析。
 *
 * 命中时把响应体写进 ConfigLoader 同款缓存文件（filesDir/MD5(url)），
 * 后续 runLoadLiveConfig(useCache=true) 直接读缓存解析，不产生第二次请求。
 * 本模块只做「探测 + 决策 + 预取写缓存」，不参与解析，不改动 ApiConfig 契约。
 *
 * 依赖全部为项目已有组件（OkHttp / Gson / KV / MD5 / FileUtils / HttpClients），
 * 无新增 gradle 依赖。调用点：LiveChannelSourceLoader.loadLiveConfigOnEnter()
 * 的 Dispatchers.IO 协程（仅点击底部「直播」按钮进入时触发，不污染手动切源）。
 * =============================================================================
 */
object BackendLiveSource {

    private const val TAG = "BackendLiveSource"

    /** 后台默认直播接口路径，对齐 extend/api/ini.php:16 与 jkgl.php:105。 */
    private const val DEFAULT_LIVE_PATH = "/app/live.txt"

    /** 单次探测超时，避免后台不可达时卡住直播页进入。复杂度：每次点击 1 次 HTTP。 */
    private const val PROBE_TIMEOUT_SEC = 8L

    /** 记录本次命中的后台直播接口，便于日志与排障。 */
    private const val KEY_PREFERRED = "admin.live.preferred_url"

    /** 候选地址按优先级去重组装。 */
    private fun candidates(): LinkedHashSet<String> {
        val out = LinkedHashSet<String>()
        val base = AdminConfigClient.endpoint()
        // 1) 后台显式配置的直播地址（最高优先）
        val explicit = BackConfig.liveUrl().trim()
        if (explicit.isNotEmpty()) {
            out.add(AdminConfigClient.resolveUrl(base, explicit, DEFAULT_LIVE_PATH))
        }
        // 2) 后台默认直播接口（ini.php 空值兜底，实测 88406 B #genre# 文本）
        out.add(AdminConfigClient.resolveUrl(base, null, DEFAULT_LIVE_PATH))
        // 3) 后台「直播线路」表下发的 zbUrl（ini.php:305 生成 {zbName, zbUrl}）
        for (e in BackConfig.zblist()) {
            if (!e.isJsonObject) continue
            val v = e.asJsonObject.get("zbUrl") ?: continue
            if (!v.isJsonPrimitive) continue
            val u = v.asString.trim()
            if (u.isNotEmpty()) out.add(AdminConfigClient.resolveUrl(base, u, DEFAULT_LIVE_PATH))
        }
        return out
    }

    /**
     * 决策入口：命中后台直播接口返回该 URL，否则返回空串（回落到线路 lives[]）。
     * 必须在 IO / configLoadExecutor 线程调用；这里做的是同步 HTTP 探测。
     */
    @JvmStatic
    fun prepare(): String {
        val urls = candidates()
        for (url in urls) {
            val body = httpGet(url) ?: continue
            if (!looksLikeLive(body)) {
                AppLog.i("$TAG skip non-live content url=$url bytes=${body.length}")
                continue
            }
            // 命中：把内容写进 ConfigLoader 的缓存路径，让 effectiveLiveUrl() 指向它
            val app = App.getInstance()
            if (app != null) {
                val key = MD5.encode(url)
                if (key != null) {
                    FileUtils.saveCache(File(app.filesDir.absolutePath + "/" + key), body)
                }
            }
            KV.put(KVKeys.LIVE_API_URL, url)
            KV.put(KEY_PREFERRED, url)
            AppLog.i("$TAG HIT backend-live url=$url bytes=${body.length}")
            return url
        }
        // 后台直播接口不存在 → 回落线路接口（api.json 的 lives[]）
        KV.put(KVKeys.LIVE_API_URL, "")
        KV.put(KEY_PREFERRED, "")
        AppLog.i("$TAG MISS backend-live, fallback to line lives[] (API_URL=${KV.get(KVKeys.API_URL, "")})")
        return ""
    }

    /** 宽松但防误判：#genre# / #EXTM3U / 含 lives 的 JSON / 至少两行「名称,协议://地址」。 */
    private fun looksLikeLive(body: String): Boolean {
        if (body.length < 8) return false
        val head = body.substring(0, minOf(body.length, 4096))
        if (head.contains("#genre#") || head.contains("#EXTM3U")) return true
        val t = body.trim()
        if (t.startsWith("{") && t.contains("\"lives\"")) return true
        var hits = 0
        for (line in body.lineSequence()) {
            val comma = line.indexOf(',')
            if (comma > 0 && line.substring(comma + 1).trim().contains("://")) {
                if (++hits >= 2) return true
            }
        }
        return false
    }

    private fun httpGet(url: String): String? {
        var base = HttpClients.defaultClient
        if (base == null) base = com.github.catvod.net.OkHttp.client()
        if (base == null) {
            AppLog.e("$TAG no okhttp client available")
            return null
        }
        // 用短超时副本，不污染全局 client 配置；三个超时全版本兼容
        val client = base.newBuilder()
            .connectTimeout(PROBE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(PROBE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(PROBE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder().url(url)
            .header("User-Agent", "AVBox/BackendLiveSource")
            .build()
        var response: okhttp3.Response? = null
        return try {
            response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                AppLog.i("$TAG probe http ${response.code} $url")
                null
            } else {
                response.body?.string()
            }
        } catch (e: Throwable) {
            AppLog.i("$TAG probe failed $url ${e.message}")
            null
        } finally {
            response?.close()
        }
    }
}
