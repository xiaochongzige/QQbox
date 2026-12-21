package com.github.avbox.osc.api

import android.net.Uri
import android.os.Environment
import android.text.TextUtils

import com.github.avbox.osc.R
import com.github.avbox.osc.base.App
import com.github.avbox.osc.io.FileUtils
import com.github.avbox.osc.io.LocalSourceTree
import com.github.avbox.osc.net.HttpClients
import com.github.avbox.osc.util.ApiLineSignal
import com.github.avbox.osc.boot.BootGuard
import com.github.avbox.osc.data.PlaybackPorts
import com.github.avbox.osc.util.KVKeys
import com.github.avbox.osc.util.HistoryHelper
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.MD5
import com.github.avbox.osc.util.PermissionHelper
import com.github.avbox.osc.util.PySourcePack

import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.util.ArrayList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.function.Supplier

import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class ConfigLoader(private val owner: ApiConfig) {
    private val configLoadExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val activeFetches = ConcurrentHashMap<String, okhttp3.Call>()

    suspend fun loadConfig(useCache: Boolean): String? = suspendCancellableCoroutine { cont ->
        configLoadExecutor.execute(Runnable {
            runLoadConfig(useCache, object : ApiConfig.LoadConfigCallback {
                override fun success() {
                    cont.resume(null)
                }

                override fun error(msg: String?) {
                    cont.resume(msg)
                }
            })
        })
    }

    fun cancelVodFetches() {
        cancelFetch(KIND_VOD)
        cancelFetch(KIND_REFRESH)
    }

    private fun cancelFetch(kind: String) {
        val call = activeFetches.remove(kind) ?: return
        AppLog.debugI("echo-switch: cancel " + kind + " fetch")
        call.cancel()
    }

    private fun isStaleFetch(apiUrl: String): Boolean = apiUrl != KV.get(KVKeys.API_URL, "")

    private inline fun <T> guarded(callback: ApiConfig.LoadConfigCallback, messageRes: Int, block: () -> T): T? {
        return try {
            block()
        } catch (th: Throwable) {
            AppLog.e("ApiConfig", th)
            callback.error(ApiConfig.str(messageRes).ifEmpty { th.toString() })
            null
        }
    }

    private fun runLoadConfig(useCache: Boolean, callback: ApiConfig.LoadConfigCallback) {
        val apiUrl = guarded(callback, R.string.toast_config_parse_failed) { KV.get(KVKeys.API_URL, "") } ?: return
        if (apiUrl.isEmpty()) {
            callback.error("-1")
            return
        }
        val cache = guarded(callback, R.string.toast_config_parse_failed) {
            File(requireNotNull(App.getInstance()) { "app instance not ready" }.getFilesDir().getAbsolutePath() + "/" + MD5.encode(apiUrl))
        } ?: return
        if (useCache && cache.exists() && isRemoteSource(apiUrl)) {
            try {
                val json = readConfigFile(cache)
                // 旧包把 api.php 的 {code:400,msg:request rejected} 当配置存了缓存，
                // 冷启动直接读它会永远停在「尚未配置订阅接口」，这里丢掉重拉。
                if (!BackendEncryptedConfig.isVodConfig(json)) {
                    println("echo-config-cache-invalid drop=$apiUrl")
                    cache.delete()
                } else if (switchApiCollectionIfNeeded(apiUrl, json)) {
                    runLoadConfig(false, callback)
                    return
                } else {
                    clearApiLinesIfUnmatched(apiUrl)
                    owner.parseJson(apiUrl, json)
                    callback.success()
                    return
                }
            } catch (th: Throwable) {
                AppLog.e("ApiConfig", th)
            }
        }
        val resolved = guarded(callback, R.string.toast_config_parse_failed) {
            ConfigParser.configUrl(apiUrl, Supplier { ApiConfig.localFileBase() })
        } ?: return
        val configUrl = resolved.url
        val configKey = resolved.key

        fetchConfigAsync(apiUrl, configUrl, configKey, KIND_VOD, object : ConfigFetchCallback {
            override fun success(body: String) {
                if (isStaleFetch(apiUrl)) {
                    AppLog.debugI("echo-switch: drop stale config fetch")
                    callback.error("stale")
                    return
                }
                try {
                    if (switchApiCollectionIfNeeded(apiUrl, body)) {
                        FileUtils.saveCache(cache, body)
                        runLoadConfig(false, callback)
                        return
                    }
                    clearApiLinesIfUnmatched(apiUrl)
                    owner.parseJson(apiUrl, body)
                    FileUtils.saveCache(cache, body)
                    callback.success()
                } catch (th: Throwable) {
                    AppLog.e("ApiConfig", th)
                    callback.error(ApiConfig.str(R.string.toast_config_parse_failed))
                }
            }

            override fun error(error: String?) {
                if (isStaleFetch(apiUrl)) {
                    AppLog.debugI("echo-switch: drop stale config fetch")
                    callback.error("stale")
                    return
                }
                if (isLocalSourceUnreadable(apiUrl)) {
                    callback.error(localSourceUnreadableMsg())
                    return
                }
                if (isLocalSourceMissing(apiUrl)) {
                    callback.error(localSourceMissingMsg())
                    return
                }
                if (cache.exists()) {
                    try {
                        val json = readConfigFile(cache)
                        if (BackendEncryptedConfig.isVodConfig(json)) {
                            if (switchApiCollectionIfNeeded(apiUrl, json)) {
                                runLoadConfig(false, callback)
                                return
                            }
                            clearApiLinesIfUnmatched(apiUrl)
                            owner.parseJson(apiUrl, json)
                            callback.success()
                            return
                        }
                        cache.delete()
                    } catch (th: Throwable) {
                        AppLog.e("ApiConfig", th)
                    }
                }
                callback.error(ApiConfig.str(R.string.toast_config_fetch_failed, error))
            }
        })
    }

    fun refreshIfChanged(onChanged: (String, String) -> Unit) {
        configLoadExecutor.execute(Runnable {
            try {
                val apiUrl = KV.get(KVKeys.API_URL, "")
                if (!isRemoteSource(apiUrl)) {
                    AppLog.debugI("echo-config-refresh: skip local")
                    return@Runnable
                }
                val app = App.getInstance() ?: return@Runnable
                val cache = File(app.getFilesDir().getAbsolutePath() + "/" + MD5.encode(apiUrl))
                val previous = if (cache.exists()) readConfigFile(cache) else ""
                val resolved = ConfigParser.configUrl(apiUrl, Supplier { ApiConfig.localFileBase() })
                fetchConfigAsync(apiUrl, resolved.url, resolved.key, KIND_REFRESH, object : ConfigFetchCallback {
                    override fun success(body: String) {
                        if (isStaleFetch(apiUrl)) {
                            AppLog.debugI("echo-config-refresh: drop stale")
                            return
                        }
                        if (ConfigContentDiff.isSame(body, previous)) {
                            AppLog.debugI("echo-config-refresh: unchanged")
                            return
                        }
                        AppLog.debugI("echo-config-refresh: changed " + previous.length + "->" + body.length)
                        FileUtils.saveCache(cache, body)
                        onChanged(body, previous)
                    }

                    override fun error(error: String?) {
                        AppLog.debugI("echo-config-refresh: failed " + error)
                    }
                })
            } catch (th: Throwable) {
                AppLog.debugI("echo-config-refresh: error " + th.message)
            }
        })
    }

    fun refreshLiveIfChanged() {
        configLoadExecutor.execute(Runnable {
            try {
                val liveApiUrl = ApiConfig.effectiveLiveUrl()
                if (ApiConfig.isLiveFollowVod() || !isRemoteSource(liveApiUrl)) {
                    AppLog.debugI("echo-live-refresh: skip follow-vod-or-local")
                    return@Runnable
                }
                val app = App.getInstance() ?: return@Runnable
                val cache = File(app.getFilesDir().getAbsolutePath() + "/" + MD5.encode(liveApiUrl))
                val previous = if (cache.exists()) readConfigFile(cache) else ""
                val resolved = ConfigParser.configUrl(liveApiUrl, Supplier { ApiConfig.localFileBase() })
                fetchConfigAsync(liveApiUrl, resolved.url, resolved.key, KIND_LIVE_REFRESH, object : ConfigFetchCallback {
                    override fun success(body: String) {
                        try {
                            if (liveApiUrl != KV.get(KVKeys.LIVE_API_URL, "")) {
                                AppLog.debugI("echo-live-refresh: drop stale")
                                return
                            }
                            if (switchLiveApiCollectionIfNeeded(liveApiUrl, body)) {
                                FileUtils.saveCache(cache, body)
                                return
                            }
                            if (ConfigContentDiff.isSame(body, previous)) {
                                AppLog.debugI("echo-live-refresh: unchanged")
                                return
                            }
                            FileUtils.saveCache(cache, body)
                            if (PlaybackPorts.ports?.hasAttachedPage() == true) {
                                AppLog.debugI("echo-live-refresh: deferred, page attached")
                                return
                            }
                            try {
                                owner.parseLiveConfigContent(liveApiUrl, body)
                            } catch (th: Throwable) {
                                AppLog.e("ApiConfig", th)
                                AppLog.debugI("echo-live-refresh: parse failed, restore old cache")
                                if (previous.isNotEmpty()) FileUtils.saveCache(cache, previous)
                                return
                            }
                            if (!owner.hasLiveConfigResult()) {
                                AppLog.debugI("echo-live-refresh: parse empty, restore old cache")
                                if (previous.isNotEmpty()) FileUtils.saveCache(cache, previous)
                                return
                            }
                            AppLog.debugI("echo-live-refresh: changed " + previous.length + "->" + body.length)
                            owner.loadedLiveConfigUrl = liveApiUrl
                        } catch (th: Throwable) {
                            AppLog.e("ApiConfig", th)
                        }
                    }

                    override fun error(error: String?) {
                        AppLog.debugI("echo-live-refresh: failed " + error)
                    }
                })
            } catch (th: Throwable) {
                AppLog.debugI("echo-live-refresh: error " + th.message)
            }
        })
    }

    fun applyRefreshed(apiUrl: String, body: String) {
        clearApiLinesIfUnmatched(apiUrl)
        owner.parseJson(apiUrl, body)
    }

    fun restoreCache(apiUrl: String, body: String) {
        if (body.isEmpty()) return
        val app = App.getInstance() ?: return
        FileUtils.saveCache(File(app.getFilesDir().getAbsolutePath() + "/" + MD5.encode(apiUrl)), body)
    }

    suspend fun loadLiveConfig(useCache: Boolean): String? = suspendCancellableCoroutine { cont ->
        configLoadExecutor.execute(Runnable {
            runLoadLiveConfig(useCache, object : ApiConfig.LoadConfigCallback {
                override fun success() {
                    cont.resume(null)
                }

                override fun error(msg: String?) {
                    cont.resume(msg)
                }
            })
        })
    }

    private fun runLoadLiveConfig(useCache: Boolean, callback: ApiConfig.LoadConfigCallback) {
        val apiUrl = guarded(callback, R.string.toast_live_config_parse_failed) { ApiConfig.effectiveLiveUrl() } ?: return
        if (apiUrl.isEmpty()) {
            AppLog.e("echo-live-config-fail url=empty")
            callback.error("-1")
            return
        }
        val liveApiUrl = apiUrl
        val resolvedLive = guarded(callback, R.string.toast_live_config_parse_failed) {
            ConfigParser.configUrl(liveApiUrl, Supplier { ApiConfig.localFileBase() })
        } ?: return
        val liveApiConfigUrl = resolvedLive.url
        val liveConfigKey = resolvedLive.key
        val live_cache = guarded(callback, R.string.toast_live_config_parse_failed) {
            File(requireNotNull(App.getInstance()) { "app instance not ready" }.getFilesDir().getAbsolutePath() + "/" + MD5.encode(liveApiUrl))
        } ?: return
        AppLog.i("echo-load live config " + liveApiUrl)
        if (useCache && live_cache.exists() && isRemoteSource(liveApiUrl)) {
            try {
                val json = readConfigFile(live_cache)
                if (switchLiveApiCollectionIfNeeded(liveApiUrl, json)) {
                    runLoadLiveConfig(false, callback)
                    return
                }
                clearLiveApiLinesIfUnmatched(liveApiUrl)
                owner.parseLiveConfigContent(liveApiUrl, json)
                if (owner.hasLiveConfigResult()) {
                    owner.loadedLiveConfigUrl = liveApiUrl
                    callback.success()
                    return
                }
            } catch (th: Throwable) {
                AppLog.e("ApiConfig", th)
            }
        }
        fetchConfigAsync(liveApiUrl, liveApiConfigUrl, liveConfigKey, KIND_LIVE, object : ConfigFetchCallback {
            override fun success(body: String) {
                try {
                    if (switchLiveApiCollectionIfNeeded(liveApiUrl, body)) {
                        FileUtils.saveCache(live_cache, body)
                        runLoadLiveConfig(false, callback)
                        return
                    }
                    clearLiveApiLinesIfUnmatched(liveApiUrl)
                    owner.parseLiveConfigContent(liveApiUrl, body)
                    if (!owner.hasLiveConfigResult()) {
                        AppLog.e("echo-live-config-empty url=$liveApiUrl")
                        callback.error(ApiConfig.str(R.string.toast_live_config_parse_failed))
                        return
                    }
                    owner.loadedLiveConfigUrl = liveApiUrl
                    FileUtils.saveCache(live_cache, body)
                    callback.success()
                } catch (th: Throwable) {
                    AppLog.e("ApiConfig", th)
                    callback.error(ApiConfig.str(R.string.toast_live_config_parse_failed))
                }
            }

            override fun error(error: String?) {
                if (isLocalSourceUnreadable(liveApiUrl)) {
                    callback.error(localSourceUnreadableMsg())
                    return
                }
                if (isLocalSourceMissing(liveApiUrl)) {
                    callback.error(localSourceMissingMsg())
                    return
                }
                if (live_cache.exists()) {
                    try {
                        val json = readConfigFile(live_cache)
                        if (switchLiveApiCollectionIfNeeded(liveApiUrl, json)) {
                            runLoadLiveConfig(false, callback)
                            return
                        }
                        clearLiveApiLinesIfUnmatched(liveApiUrl)
                        owner.parseLiveConfigContent(liveApiUrl, json)
                        if (owner.hasLiveConfigResult()) {
                            owner.loadedLiveConfigUrl = liveApiUrl
                            callback.success()
                            return
                        }
                    } catch (th: Throwable) {
                        AppLog.e("ApiConfig", th)
                    }
                }
                AppLog.e("echo-live-config-fail url=$liveApiUrl err=$error")
                callback.error(ApiConfig.str(R.string.toast_live_config_fetch_failed))
            }
        })
    }

    private fun localSourceUnreadableMsg(): String {
        return ApiConfig.str(R.string.toast_local_source_unreadable)
    }

    private fun localSourceMissingMsg(): String {
        return ApiConfig.str(R.string.toast_local_source_missing)
    }

    private fun isLocalSourceUnreadable(apiUrl: String): Boolean {
        val path = localSourcePath(apiUrl)
        if (path == null) return false
        val app = requireNotNull(App.getInstance()) { "app instance not ready" }
        if (LocalSourceTree.serves(app, path)) return false
        return !PermissionHelper.isStorageGranted(app) && !File(path).canRead()
    }

    private fun isLocalSourceMissing(apiUrl: String): Boolean {
        val path = localSourcePath(apiUrl)
        if (path == null) return false
        val app = requireNotNull(App.getInstance()) { "app instance not ready" }
        if (LocalSourceTree.serves(app, path)) return false
        return !File(path).exists()
    }

    private fun isRemoteSource(apiUrl: String?): Boolean {
        return apiUrl != null && (apiUrl.startsWith("http://") || apiUrl.startsWith("https://"))
    }

    private fun localSourcePath(apiUrl: String?): String? {
        if (apiUrl == null) return null
        var url = apiUrl
        val pk = url.indexOf(";pk;")
        if (pk >= 0) url = url.substring(0, pk)
        val query = url.indexOf('?')
        if (query >= 0) url = url.substring(0, query)
        if (url.startsWith("clan://localhost/")) {
            return Environment.getExternalStorageDirectory().getAbsolutePath() +
                    "/" + Uri.decode(url.substring("clan://localhost/".length))
        }
        if (url.startsWith("file://")) {
            return Uri.decode(url.substring("file://".length))
        }
        return null
    }

    private fun firstUsableApiLine(apiLines: ArrayList<String>): String {
        for (line in apiLines) {
            val url = HistoryHelper.apiLineUrl(line)
            if (!TextUtils.isEmpty(url) && !BootGuard.isDisabledSource(url)) {
                return url
            }
        }
        return ""
    }

    private fun switchApiCollectionIfNeeded(apiUrl: String, jsonStr: String): Boolean {
        val apiLines = ConfigParser.parseApiCollection(jsonStr)
        if (apiLines.isEmpty()) {
            return false
        }
        val firstApi = firstUsableApiLine(apiLines)
        if (TextUtils.isEmpty(firstApi) || firstApi == apiUrl) {
            return false
        }
        KV.put(KVKeys.API_LINE_LIST, apiLines)
        KV.put(KVKeys.API_LINE_SOURCE, apiUrl)
        KV.put(KVKeys.API_URL, firstApi)
        HistoryHelper.setApiHistory(apiUrl)
        owner.invalidateVodConfig()
        val liveApiUrl = KV.get(KVKeys.LIVE_API_URL, "")
        if (TextUtils.isEmpty(liveApiUrl) || liveApiUrl == apiUrl) {
            KV.put(KVKeys.LIVE_API_URL, firstApi)
            HistoryHelper.setLiveApiHistory(firstApi)
            HistoryHelper.clearLiveApiLineList()
        }
        ApiLineSignal.notifyChanged()
        return true
    }

    private fun switchLiveApiCollectionIfNeeded(apiUrl: String, jsonStr: String): Boolean {
        val apiLines = ConfigParser.parseApiCollection(jsonStr)
        if (apiLines.isEmpty()) {
            return false
        }
        val firstApi = firstUsableApiLine(apiLines)
        if (TextUtils.isEmpty(firstApi) || firstApi == apiUrl) {
            return false
        }
        KV.put(KVKeys.LIVE_API_LINE_LIST, apiLines)
        KV.put(KVKeys.LIVE_API_LINE_SOURCE, apiUrl)
        val followLive = ApiConfig.isLiveFollowVod()
        KV.put(KVKeys.LIVE_API_URL, firstApi)
        if (followLive) {
            KV.put(KVKeys.API_URL, firstApi)
            HistoryHelper.setApiHistory(firstApi)
        }
        HistoryHelper.setLiveApiHistory(apiUrl)
        owner.loadedLiveConfigUrl = ""
        owner.clearLiveConfigResult()
        owner.clearLiveHosts()
        ApiLineSignal.notifyChanged()
        return true
    }

    private fun clearLiveApiLinesIfUnmatched(apiUrl: String) {
        if (TextUtils.isEmpty(apiUrl)) return
        if (!HistoryHelper.isLiveApiLineUrl(apiUrl) && !HistoryHelper.isLiveApiLineSource(apiUrl)) {
            HistoryHelper.clearLiveApiLineList()
        }
    }

    private fun clearApiLinesIfUnmatched(apiUrl: String) {
        val apiLines: ArrayList<String> = KV.get(KVKeys.API_LINE_LIST, ArrayList<String>())
        if (apiLines.isEmpty()) {
            return
        }
        for (apiLine in apiLines) {
            if (apiUrl == HistoryHelper.apiLineUrl(apiLine)) {
                return
            }
        }
        HistoryHelper.clearApiLineList()
    }

    private interface ConfigFetchCallback {
        fun success(body: String)

        fun error(error: String?)
    }

    private data class ConfigCandidate(val url: String, val key: String?)
    private data class FetchOutcome(val body: String?, val error: String?)

    /** 后台主接口（「聚合接口」）就是当前订阅地址时，才允许走备用接口回落。 */
    private fun isBackendPrimary(apiUrl: String): Boolean {
        val p = BackConfig.primaryUrl().trim()
        return p.isNotEmpty() && p == apiUrl
    }

    /**
     * 取配置：聚合接口优先，失效时继续访问后台「备用接口【主接口无法访问时调用】」
     * (app_jsonb -> BackConfig.backupUrl()) 定义的内容。
     *
     * 候选链只在点播冷加载(KIND_VOD)且当前订阅就是后台主接口时启用，
     * 用户手动选的仓库线路不参与回落，避免覆盖用户选择。
     * 复杂度 O(c)，c 为候选数（最多 2）；瓶颈是每次网络请求各自的超时。
     */
    private fun fetchConfigAsync(apiUrl: String, requestUrl: String, configKey: String?, kind: String, callback: ConfigFetchCallback) {
        configLoadExecutor.execute(Runnable {
            val candidates = ArrayList<ConfigCandidate>()
            candidates.add(ConfigCandidate(requestUrl, configKey))
            if (kind == KIND_VOD && isBackendPrimary(apiUrl)) {
                val backup = BackConfig.backupUrl().trim()
                if (backup.isNotEmpty() && backup != apiUrl && isRemoteSource(backup)) {
                    val r = try {
                        ConfigParser.configUrl(backup, Supplier { ApiConfig.localFileBase() })
                    } catch (t: Throwable) { null }
                    if (r != null && r.url.isNotEmpty() && r.url != requestUrl) {
                        candidates.add(ConfigCandidate(r.url, r.key))
                    }
                }
            }
            var result = ""
            var error: String? = ""
            for ((idx, cand) in candidates.withIndex()) {
                val outcome = fetchOnce(apiUrl, cand.url, cand.key, kind)
                if (outcome.body != null) {
                    if (idx > 0) println("echo-config-fallback ok: $apiUrl -> ${cand.url}")
                    result = outcome.body
                    error = null
                    break
                }
                error = outcome.error
                if (candidates.size > 1) println("echo-config-candidate fail[$idx]: ${cand.url} err=${outcome.error}")
            }
            val finalResult = result
            val finalError = error
            if (TextUtils.isEmpty(finalError) && finalResult.isNotEmpty()) {
                callback.success(finalResult)
            } else {
                callback.error(finalError)
            }
        })
    }

    /** 单个候选：优先识别后台加密端点，否则普通 HTTP GET；统一做解密/解包/路径修正。 */
    private fun fetchOnce(apiUrl: String, requestUrl: String, configKey: String?, kind: String): FetchOutcome {
        var response: okhttp3.Response? = null
        var call: okhttp3.Call? = null
        return try {
            val act = BackendEncryptedConfig.encryptedAct(requestUrl)
            val raw: String
            if (act != null) {
                // ui_state_jk=y 时 ini 下发 api.php?act=jkjm；普通 GET 只会被 secv2 门禁拒绝
                println("echo-config-v2 act=$act url=$requestUrl")
                raw = BackendEncryptedConfig.fetchPlain(act)
                    ?: return FetchOutcome(null, "v2-encrypted-config-unavailable")
            } else {
                val request = okhttp3.Request.Builder().url(requestUrl).build()
                var client: okhttp3.OkHttpClient? = HttpClients.defaultClient
                if (client == null) client = com.github.catvod.net.OkHttp.client()
                if (client == null) return FetchOutcome(null, "no-http-client")
                val configCall = client.newCall(request)
                call = configCall
                activeFetches[kind] = configCall
                response = configCall.execute()
                if (!response.isSuccessful) return FetchOutcome(null, "HTTP " + response.code)
                raw = response.body?.string() ?: return FetchOutcome(null, "empty body")
            }
            var body = requireNotNull(ApiConfig.FindResult(raw, configKey)) { "find result failed" }
            // 门禁错误信封 / 空串不算成功，让候选链继续往后走
            if (kind == KIND_VOD && !BackendEncryptedConfig.isVodConfig(body)) {
                return FetchOutcome(null, "invalid config body")
            }
            val packedPy = PySourcePack.packUrl(requestUrl, body)
            if (packedPy != null) body = packedPy
            if (apiUrl.startsWith("clan")) {
                body = ConfigParser.clanContentFix(ConfigParser.clanToAddress(apiUrl, Supplier { ApiConfig.localFileBase() }), body)
            }
            body = ConfigParser.fixContentPath(requestUrl, body, Supplier { ApiConfig.localFileBase() })
            FetchOutcome(body, null)
        } catch (th: Throwable) {
            val e = th.message?.takeIf { it.isNotEmpty() } ?: th.toString()
            FetchOutcome(null, e)
        } finally {
            if (call != null && activeFetches[kind] === call) activeFetches.remove(kind)
            if (response != null) SpiderLoader.closeQuietly(response.body)
        }
    }

    private fun readConfigFile(f: File): String {
        BufferedReader(InputStreamReader(FileInputStream(f), "UTF-8")).use { bReader ->
            val sb = StringBuilder()
            var s: String? = bReader.readLine()
            while (s != null) {
                sb.append(s + "\n")
                s = bReader.readLine()
            }
            return sb.toString()
        }
    }

    private companion object {
        private const val KIND_VOD = "vod"
        private const val KIND_REFRESH = "refresh"
        private const val KIND_LIVE = "live"
        private const val KIND_LIVE_REFRESH = "live_refresh"
    }
}
