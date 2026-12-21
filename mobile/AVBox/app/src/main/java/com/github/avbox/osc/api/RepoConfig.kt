package com.github.avbox.osc.api

import com.github.avbox.osc.net.HttpClients
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.KVKeys
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Request

/**
 * 「仓库」页数据源。
 *
 * 线路清单完全来自后台「应用管理-编辑 → 多仓接口(app_jsonc)」下发的 URL：
 *   act=ini -> AdminConfigClient.applySubscriptionFromIni -> KEY_DEPOT -> BackConfig.depotUrl()
 * 不内置任何线路、不提供本地增删；用户只能从后台下发的线路里选择。
 *
 * 兼容两类真实格式：
 *   duo.txt       {"urls":[{"name":"…","url":"…"}]}       （首行可带 // 注释）
 *   duocang.json  {"storeHouse":[{"sourceName":"…","sourceUrl":"…"}]}
 * 以及 名称,地址 / 名称$地址 / 纯 URL 行的文本格式兜底。
 */
object RepoConfig {
    private const val TAG = "RepoConfig"
    const val KEY_REPO_SELECTED = "repo.selected_url"
    const val KEY_REPO_URL_CACHE = "repo.config_url"
    /** 聚合清单本地快照：网络抖动时不至于把后台其它规则下发的线路整批丢掉。 */
    const val KEY_REPO_LINES_CACHE = "repo.lines_cache"
    /** 「默认接口」线路名：对应后台「应用管理-编辑 → 聚合接口(app_json)」。 */
    const val DEFAULT_LINE_NAME = "默认接口"

    data class RepoLine(val name: String, val url: String)

    /**
     * 后台「聚合接口」app_json 规范化后的主接口，即软件启动默认载入的线路。
     * act=ini -> applySubscriptionFromIni -> KEY_PRIMARY(=BackConfig.primaryUrl()) -> API_URL。
     * 后台留空时 resolveUrl() 回落 {base}/app/api.json，这里保持同一回落口径。
     */
    @JvmStatic
    fun defaultUrl(): String {
        val p = BackConfig.primaryUrl().trim()
        // KEY_PRIMARY(admin.ini.app_json) 与 applyIniPayload 的 admin.ini.<k> 同名：
        // 单独一次 ini 落盘会把它写回后台「聚合接口」的原始相对值甚至清空。
        // 只有它是完整 URL 才可直接用；否则从整包 ini.msg 的 app_json 重新规范化，
        // 保证「默认接口」始终解析到后台聚合接口的完整地址（与 applySubscriptionFromIni 同口径）。
        if (p.contains("://")) return p
        val base = AdminConfigClient.endpoint().trim().trimEnd('/')
        if (base.isEmpty()) return ""
        return AdminConfigClient.resolveUrl(base, BackConfig.str("app_json"), "/app/api.json")
    }

    /** 仓库列表置顶的「默认接口」；主接口为空时不生成。 */
    @JvmStatic
    fun defaultLine(): RepoLine? {
        val u = defaultUrl()
        return if (u.isEmpty()) null else RepoLine(DEFAULT_LINE_NAME, u)
    }

    @JvmStatic
    fun isDefaultUrl(url: String): Boolean = url.isNotEmpty() && url == defaultUrl()

    /**
     * 选中「默认接口」：清掉用户仓库线路选择，把点播订阅切回后台主接口。
     * 不写 selected_url，保证冷启动始终按最新 app_json 载入默认接口。
     */
    @JvmStatic
    fun selectDefault() {
        clearSelection()
        val u = defaultUrl()
        if (u.isEmpty()) {
            AppLog.e("$TAG default url empty, keep current subscription")
            return
        }
        // 关键：不预先写 KVKeys.API_URL。
        // switchVodSubscription -> ConfigRepository.switchVodSource 以 oldApi != url 判定变更，
        // 预先写入会让 oldApi 已等于 u，从而短路 onApiUrlChanged()，点播配置不会被重新拉取 ——
        // 现象就是「换成别的仓库线路后再点默认接口，读不到后台聚合接口内容」。
        val before = KV.get(KVKeys.API_URL, "")
        AppBootstrap.switchVodSubscription(u)
        // 已是主接口（URL 未变化）时 switchVodSource 内部会跳过重载，这里补一次，
        // 保证「点击默认接口」这个动作始终重新载入后台聚合接口配置。
        if (before == u) AppBootstrap.onApiUrlChanged()
        AppLog.i("$TAG default selected=$u")
    }

    /** 仓库配置 URL：完全取自后台下发；尚未同步时用后台基址回落。 */
    @JvmStatic
    fun repoUrl(): String {
        val fromBackend = BackConfig.depotUrl()
        if (fromBackend.isNotBlank()) return fromBackend
        val base = AdminConfigClient.endpoint().trim().trimEnd('/')
        return if (base.isEmpty()) "" else "$base/app/duocang.json"
    }

    @JvmStatic
    fun selectedUrl(): String = KV.get(KEY_REPO_SELECTED, "")

    @JvmStatic
    fun configUrlCached(): String = KV.get(KEY_REPO_URL_CACHE, "")

    @JvmStatic
    fun clearSelection() {
        KV.put(KEY_REPO_SELECTED, "")
        KV.put(KEY_REPO_URL_CACHE, "")
    }

    /** 用户选一条线路：持久化 + 立即切换点播源（复用项目既有切换链路）。 */
    @JvmStatic
    fun select(url: String) {
        val u = url.trim()
        if (u.isEmpty()) return
        KV.put(KEY_REPO_SELECTED, u)
        KV.put(KEY_REPO_URL_CACHE, repoUrl())
        AppBootstrap.switchVodSubscription(u)
        AppLog.i("$TAG selected=$u")
    }

    /**
     * 同步后恢复用户选择：act=ini 会把 API_URL 强制写成 app_json(primary)，
     * 这里把用户选的仓库线路写回，保证冷启动也按用户选择加载。
     * 后台换了仓库配置 URL 时丢弃旧选择（纯 KV 比较，无额外网络请求）。
     */
    @JvmStatic
    fun restoreSelectionIfNeeded(): Boolean {
        val sel = selectedUrl()
        if (sel.isEmpty()) return false
        val cached = configUrlCached()
        val cur = repoUrl()
        if (cached.isNotEmpty() && cur.isNotEmpty() && cached != cur) {
            clearSelection()
            AppLog.i("$TAG repo changed ($cached -> $cur), stale selection dropped")
            return false
        }
        if (KV.get(KVKeys.API_URL, "") != sel) {
            KV.put(KVKeys.API_URL, sel)
            AppLog.i("$TAG restored=$sel")
        }
        return true
    }

    /** 当前可见清单：置顶「默认接口」，其余按四字段权限过滤；默认接口不参与权限过滤。 */
    @JvmStatic
    fun fetchLines(): List<RepoLine> = prependDefault(RepoAccess.filter(fetchRawLines()))

    /**
     * 原始清单（未过滤、不含默认接口），供「仓库」页统计被隐藏的受限线路条数。
     *
     * 两个来源合并，按 URL 去重：
     *  1) 后台「添加多仓」表：act=ini 的 ini.msg.storeHouse[]（sourceName/sourceUrl）。
     *     这四字段线路权限（ui_vipdc_zdmc 等）匹配的就是这里的 sourceName。
     *  2) 「应用管理-编辑 → 多仓接口 app_jsonc」指向的聚合清单（duo.txt / duocang.json）。
     *     即后台其它规则下发的线路，非指定账号时仍然可用。
     *
     * 严谨性：来源 2 走多候选 + 本地快照回落，单次网络失败不会让「后台其它规则
     * 下发的线路」整批消失；只有两个来源都为空才判定配置不可用。
     */
    @JvmStatic
    fun fetchRawLines(): List<RepoLine> {
        val out = mutableListOf<RepoLine>()
        val seen = HashSet<String>()
        for (line in storeHouseLines()) {
            if (seen.add(line.url)) out.add(line)
        }
        for (line in aggregateLines()) {
            if (seen.add(line.url)) out.add(line)
        }
        if (out.isEmpty()) throw IllegalStateException("后台仓库配置为空")
        return out
    }

    /**
     * 聚合清单：优先 ini.msg 里的 app_jsonc 绝对值，其次 repoUrl()（可能是
     * /app/duocang.json 回落，线上返回 404）；都拿不到时读上次成功解析的快照。
     */
    private fun aggregateLines(): List<RepoLine> {
        val candidates = LinkedHashSet<String>()
        val fromIni = BackConfig.str("app_jsonc").trim()
        if (isHttpUrl(fromIni)) candidates.add(fromIni)
        val cur = repoUrl()
        if (isHttpUrl(cur)) candidates.add(cur)
        for (u in candidates) {
            // 多仓加密开启时后台把 app_jsonc 改写成 api.php?act=dcjm，
            // 该端点走 V2 门禁且直出 AES 密文，不能当普通 URL 拉。
            val body = if (u.contains("act=dcjm")) fetchDcjmBody() else httpGet(u)
            if (body == null) continue
            val lines = parse(body)
            if (lines.isEmpty()) continue
            saveLinesCache(lines)
            return lines
        }
        return readLinesCache()
    }

    private fun isHttpUrl(s: String): Boolean =
        s.startsWith("http://") || s.startsWith("https://")

    /**
     * 后台「多仓加密」开启时的聚合清单：extend/api/dcjm.php 把 app_jsonc 指向的
     * 清单用 livePass 的 key|iv 做 AES-128-CBC 后 base64 直出。
     * 该 act 受 api.php 的 V2 门禁保护，必须走 callRawV2 而不是普通 httpGet。
     */
    private fun fetchDcjmBody(): String? =
        // 与 ConfigLoader 的 jkjm 通道共用同一套 V2 签名 + AES 解密实现
        BackendEncryptedConfig.fetchPlain("dcjm")

    /** 快照只存名称与地址，不存接口地址以外的后台敏感字段。 */
    private fun saveLinesCache(lines: List<RepoLine>) {
        val arr = JsonArray()
        for (l in lines) {
            val o = JsonObject()
            o.addProperty("name", l.name)
            o.addProperty("url", l.url)
            arr.add(o)
        }
        KV.put(KEY_REPO_LINES_CACHE, arr.toString())
    }

    private fun readLinesCache(): List<RepoLine> {
        val raw = KV.get(KEY_REPO_LINES_CACHE, "")
        if (raw.isEmpty()) return emptyList()
        return try {
            val root = JsonParser.parseString(raw)
            if (!root.isJsonArray) return emptyList()
            val out = mutableListOf<RepoLine>()
            for (e in root.asJsonArray) {
                if (!e.isJsonObject) continue
                val o = e.asJsonObject
                val u = firstString(o, "url")?.trim().orEmpty()
                if (!isHttpUrl(u)) continue
                val n = firstString(o, "name")?.trim().orEmpty().ifEmpty {
                    u.substringAfter("://").substringBefore('/').ifEmpty { u }
                }
                out.add(RepoLine(n, u))
            }
            out
        } catch (e: Throwable) {
            AppLog.e("$TAG lines cache broken: ${e.message}")
            emptyList()
        }
    }

    /** ini.msg.storeHouse[] -> 线路；sourceUrl 非 http(s)（如历史脏值 "123456"）直接丢弃。 */
    private fun storeHouseLines(): List<RepoLine> {
        val arr = BackConfig.storeHouse()
        val out = mutableListOf<RepoLine>()
        for (e in arr) {
            if (!e.isJsonObject) continue
            val o = e.asJsonObject
            val name = firstString(o, "sourceName", "name", "title", "label")
            val url = firstString(o, "sourceUrl", "url", "api", "apiUrl", "link")?.trim()
            if (url == null || !isHttpUrl(url)) continue
            out.add(RepoLine((name ?: "").trim().ifEmpty {
                url.substringAfter("://").substringBefore('/').ifEmpty { url }
            }, url))
        }
        return out
    }

    /** 把「默认接口」置顶插到可见清单最前，并剔除与它同 URL 的重复项。 */
    @JvmStatic
    fun prependDefault(visible: List<RepoLine>): List<RepoLine> {
        val def = defaultLine() ?: return visible
        return listOf(def) + visible.filter { it.url != def.url }
    }

    /** 纯解析函数：JSON 优先，失败回落文本行；同址去重。 */
    @JvmStatic
    fun parse(body: String): List<RepoLine> {
        val out = mutableListOf<RepoLine>()
        val seen = HashSet<String>()
        fun add(name: String?, url: String?) {
            val u = (url ?: "").trim().trim('"')
            if (u.isEmpty() || !u.contains("://") || !seen.add(u)) return
            val n = (name ?: "").trim().trim('"').ifEmpty {
                u.substringAfter("://").substringBefore('/').ifEmpty { u }
            }
            out.add(RepoLine(n, u))
        }
        // duo.txt 首行是 // 注释，逐行剔除行首注释后再交给 JSON 解析
        val cleaned = body.lineSequence()
            .filter { !it.trimStart().startsWith("//") }
            .joinToString("\n")
        try {
            val root = JsonParser.parseString(cleaned)
            if (root.isJsonArray) {
                collectArray(root.asJsonArray) { n, u -> add(n, u) }
            } else if (root.isJsonObject) {
                val obj = root.asJsonObject
                for (key in listOf("urls", "storeHouse", "list", "data", "sites")) {
                    if (obj.has(key) && obj.get(key).isJsonArray) {
                        collectArray(obj.getAsJsonArray(key)) { n, u -> add(n, u) }
                    }
                }
                if (out.isEmpty()) {
                    for ((_, v) in obj.entrySet()) {
                        if (v.isJsonArray) collectArray(v.asJsonArray) { n, u -> add(n, u) }
                    }
                }
            }
        } catch (e: Throwable) {
            AppLog.e("$TAG json parse fallback to text: ${e.message}")
        }
        if (out.isEmpty()) parseText(body) { n, u -> add(n, u) }
        return out
    }

    private fun collectArray(arr: JsonArray, add: (String?, String?) -> Unit) {
        for (e in arr) {
            if (e.isJsonPrimitive && e.asJsonPrimitive.isString) {
                add(null, e.asString)
                continue
            }
            if (!e.isJsonObject) continue
            val o = e.asJsonObject
            val url = firstString(o, "url", "sourceUrl", "api", "apiUrl", "link", "address")
            val name = firstString(o, "name", "sourceName", "title", "label", "remark")
            add(name, url)
        }
    }

    private fun firstString(o: JsonObject, vararg keys: String): String? {
        for (k in keys) {
            if (!o.has(k)) continue
            val v = o.get(k) ?: continue
            if (v.isJsonPrimitive) return v.asString
        }
        return null
    }

    /** 文本格式兜底：名称,地址 / 名称$地址 / 名称|地址 / 纯 URL 行。 */
    private fun parseText(body: String, add: (String?, String?) -> Unit) {
        for (raw in body.lineSequence()) {
            var line = raw.trim()
            if (line.isEmpty() || line.startsWith("//") || line.startsWith("#")) continue
            line = line.trimEnd(',')
            val sep = line.indexOfFirst { it == ',' || it == '$' || it == '|' }
            if (sep < 0) {
                val v = line.trim('"')
                if (v.contains("://")) add(null, v)
            } else {
                val a = line.substring(0, sep).trim().trim('"')
                val b = line.substring(sep + 1).trim().trim('"')
                if (a.contains("://")) add(b, a) else add(a, b)
            }
        }
    }

    private fun httpGet(url: String): String? {
        var client = HttpClients.defaultClient
        if (client == null) client = com.github.catvod.net.OkHttp.client()
        if (client == null) {
            AppLog.e("$TAG no okhttp client")
            return null
        }
        val request = Request.Builder().url(url)
            .header("User-Agent", "AVBox/RepoConfig")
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
}
