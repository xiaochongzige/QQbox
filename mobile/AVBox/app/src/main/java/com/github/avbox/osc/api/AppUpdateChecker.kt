package com.github.avbox.osc.api

import com.github.avbox.osc.util.AppLog
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * =============================================================================
 * 检查更新：读取 GitHub 仓库 xiaochongzige/QQbox 的版本信息
 * -----------------------------------------------------------------------------
 * 目标仓库就是每次同步源码 / 更新日志的那个仓库，不是上游 AVBox 仓库。
 *
 * 三级回落（GitHub API 未认证时频繁 403，模拟器实测 api=403 / atom=200 / raw=200）：
 *   1) raw.githubusercontent.com/.../main/docs/version.json —— 版本清单，无频率限制；
 *   2) api.github.com/repos/.../releases —— 取最新 Release 的 body 与 .apk 附件；
 *   3) github.com/.../releases.atom —— 无频率限制的 Atom feed，解析 tag / link。
 *
 * 版本比较：从 version / tag_name 里抽数字段（v1.3.1-secv2 -> [1,3,1]），按段比较；
 * 高于本地 versionName 即有新版本，弹「立即更新 / 稍后更新」；
 * 跳转地址优先 .apk 附件，其次清单里的 download_url，最后 Release 页面。
 *
 * 全程同步阻塞，调用方须放 IO 线程；异常统一收敛成 ERROR，不抛到 UI。
 * =============================================================================
 */
object AppUpdateChecker {

    private const val TAG = "AppUpdateChecker"
    private const val OWNER = "xiaochongzige"
    private const val REPO = "QQbox"
    const val REPO_URL = "https://github.com/$OWNER/$REPO"
    private const val VERSION_JSON = "https://raw.githubusercontent.com/$OWNER/$REPO/main/docs/version.json"
    private const val RELEASES_API = "https://api.github.com/repos/$OWNER/$REPO/releases?per_page=10"
    private const val RELEASES_ATOM = "$REPO_URL/releases.atom"
    private const val RELEASES_PAGE = "$REPO_URL/releases"

    enum class State { UP_TO_DATE, AVAILABLE, ERROR }

    data class Result(
        val state: State = State.ERROR,
        val version: String = "",
        val notes: String = "",
        val url: String = RELEASES_PAGE,
        val message: String = "",
    )

    private data class Candidate(
        val tag: String,
        val version: String,
        val notes: String,
        val url: String,
        val published: String = "",
    )

    private val client: OkHttpClient by lazy {
        // 默认 ProxySelector 是 LoopbackProxySelector 包装后的系统代理，
        // 非 loopback 主机沿用系统代理，GitHub 域名可达性最好
        OkHttpClient.Builder()
            .callTimeout(10, TimeUnit.SECONDS)
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .build()
    }

    @JvmStatic
    fun check(currentVersion: String): Result {
        // 版本清单是权威源；失败再依次回落到 Releases API 和 Atom feed
        val candidate = fromVersionJson() ?: fromReleasesApi() ?: fromAtomFeed()
        if (candidate == null) {
            return Result(State.ERROR, message = "无法连接 GitHub，请稍后重试")
        }
        return if (newerThan(versionParts(candidate.version), versionParts(currentVersion))) {
            Result(
                State.AVAILABLE,
                version = candidate.version.ifEmpty { candidate.tag },
                notes = candidate.notes,
                url = candidate.url.ifEmpty { RELEASES_PAGE },
                message = "发现新版本 ${candidate.version.ifEmpty { candidate.tag }}",
            )
        } else {
            Result(State.UP_TO_DATE, version = candidate.version, message = "已是最新版本")
        }
    }

    private fun fetch(url: String): String? = try {
        val req = Request.Builder()
            .url(url)
            .header("Accept", if (url.contains("api.github.com")) "application/vnd.github+json" else "*/*")
            .header("User-Agent", "AVBox-UpdateChecker")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                AppLog.e("$TAG http=${resp.code} url=$url")
                return null
            }
            resp.body.string().takeIf { it.isNotEmpty() }
        }
    } catch (t: Throwable) {
        AppLog.e("$TAG fetch failed ${t.javaClass.simpleName} url=$url")
        null
    }

    /** 一级：仓库内版本清单。version 字段与本地 versionName 直接比较。 */
    private fun fromVersionJson(): Candidate? {
        val body = fetch(VERSION_JSON) ?: return null
        return try {
            val o = JsonParser.parseString(body).asJsonObject
            val version = str(o, "version")
            if (version.isEmpty()) return null
            Candidate(
                tag = str(o, "tag"),
                version = version,
                notes = str(o, "notes").take(1200),
                url = str(o, "download_url").ifEmpty {
                    str(o, "changelog_url").ifEmpty { RELEASES_PAGE }
                },
                published = str(o, "updated_at"),
            )
        } catch (t: Throwable) {
            AppLog.e("$TAG version.json bad json ${t.javaClass.simpleName}")
            null
        }
    }

    /** 二级：Releases API，跳过 draft / prerelease / 纯更新日志 tag。 */
    private fun fromReleasesApi(): Candidate? {
        val body = fetch(RELEASES_API) ?: return null
        var best: Candidate? = null
        return try {
            val arr = JsonParser.parseString(body).let { if (it.isJsonArray) it.asJsonArray else JsonArray() }
            for (e in arr) {
                if (!e.isJsonObject) continue
                val o = e.asJsonObject
                val tag = str(o, "tag_name")
                if (tag.isEmpty() || tag.contains("changelog", true)) continue
                if (bool(o, "draft") || bool(o, "prerelease")) continue
                val parts = versionParts(tag)
                if (parts.isEmpty()) continue
                val published = str(o, "published_at")
                val current = best
                if (current == null || newerThan(parts, versionParts(current.version)) ||
                    (parts == versionParts(current.version) && published > current.published)
                ) {
                    var apk = ""
                    val assets = o.getAsJsonArray("assets")
                    if (assets != null) {
                        for (a in assets) {
                            if (!a.isJsonObject) continue
                            val ao = a.asJsonObject
                            if (str(ao, "name").endsWith(".apk", true)) {
                                apk = str(ao, "browser_download_url")
                                if (apk.isNotEmpty()) break
                            }
                        }
                    }
                    best = Candidate(
                        tag = tag,
                        version = tag.trimStart('v', 'V'),
                        notes = str(o, "body").take(1200),
                        url = apk.ifEmpty { str(o, "html_url").ifEmpty { RELEASES_PAGE } },
                        published = published,
                    )
                }
            }
            best
        } catch (t: Throwable) {
            AppLog.e("$TAG releases api bad json ${t.javaClass.simpleName}")
            best
        }
    }

    /** 三级：Atom feed，纯字符串解析，不引第三方 XML 依赖。 */
    private fun fromAtomFeed(): Candidate? {
        val body = fetch(RELEASES_ATOM) ?: return null
        val entries = Regex("<entry>([\\s\\S]*?)</entry>").findAll(body)
        var best: Candidate? = null
        for (m in entries) {
            val e = m.groupValues[1]
            val tag = Regex("<id>[^<]*/([^/<]+)</id>").find(e)?.groupValues?.get(1).orEmpty()
            if (tag.isEmpty() || tag.contains("changelog", true)) continue
            val parts = versionParts(tag)
            if (parts.isEmpty()) continue
            val link = Regex("<link[^>]*rel=\"alternate\"[^>]*href=\"([^\"]+)\"").find(e)
                ?.groupValues?.get(1).orEmpty()
            val updated = Regex("<updated>([^<]+)</updated>").find(e)?.groupValues?.get(1).orEmpty()
            val current = best
            if (current == null || newerThan(parts, versionParts(current.version)) ||
                (parts == versionParts(current.version) && updated > current.published)
            ) {
                val title = Regex("<title>([^<]*)</title>").find(e)?.groupValues?.get(1).orEmpty()
                best = Candidate(
                    tag = tag,
                    version = tag.trimStart('v', 'V'),
                    notes = title,
                    url = link.ifEmpty { RELEASES_PAGE },
                    published = updated,
                )
            }
        }
        return best
    }

    /** 从版本串抽数字段，忽略 v 前缀与 -xxx 后缀里的非数字部分。 */
    private fun versionParts(v: String): List<Int> {
        val core = v.trim().trimStart('v', 'V').substringBefore('-')
        return core.split('.').mapNotNull { it.toIntOrNull() }
    }

    private fun newerThan(a: List<Int>, b: List<Int>): Boolean {
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun str(o: JsonObject, key: String): String {
        if (!o.has(key)) return ""
        val e = o.get(key) ?: return ""
        if (e.isJsonNull || !e.isJsonPrimitive) return ""
        return runCatching { e.asString }.getOrDefault("")
    }

    private fun bool(o: JsonObject, key: String): Boolean {
        if (!o.has(key)) return false
        val e = o.get(key) ?: return false
        if (!e.isJsonPrimitive) return false
        return runCatching { e.asBoolean }.getOrDefault(false)
    }
}
