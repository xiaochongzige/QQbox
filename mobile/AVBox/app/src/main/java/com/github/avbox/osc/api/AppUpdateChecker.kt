package com.github.avbox.osc.api

import com.github.avbox.osc.util.AppLog
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * =============================================================================
 * 检查更新：读取 GitHub 仓库 xiaochongzige/QQbox 的 Releases
 * -----------------------------------------------------------------------------
 * - 目标仓库就是每次同步源码 / 更新日志的那个仓库，不是上游 AVBox 仓库。
 * - GET /repos/{owner}/{repo}/releases?per_page=10，跳过 draft / prerelease /
 *   纯更新日志 tag（*-changelog），取语义版本最高的一个。
 * - 版本比较：从 tag_name 里抽数字段（v1.3.1-secv2 -> [1,3,1]），按段比较；
 *   高于本地 versionName 即视为有新版本。
 * - 跳转地址：优先取该 Release 里第一个 .apk 附件的 browser_download_url，
 *   没有附件则回落到 html_url（Release 页面）。
 * - 全程同步阻塞，调用方须放 IO 线程；异常统一收敛成 ERROR，不抛到 UI。
 * =============================================================================
 */
object AppUpdateChecker {

    private const val TAG = "AppUpdateChecker"
    private const val OWNER = "xiaochongzige"
    private const val REPO = "QQbox"
    const val REPO_URL = "https://github.com/$OWNER/$REPO"
    private const val RELEASES_API = "https://api.github.com/repos/$OWNER/$REPO/releases?per_page=10"

    enum class State { UP_TO_DATE, AVAILABLE, ERROR }

    data class Result(
        val state: State = State.ERROR,
        val version: String = "",
        val notes: String = "",
        val url: String = REPO_URL,
        val message: String = "",
    )

    private val client: OkHttpClient by lazy {
        // 默认 ProxySelector 是 LoopbackProxySelector 包装后的系统代理，
        // 非 loopback 主机沿用系统代理，GitHub 域名可达性最好
        OkHttpClient.Builder()
            .callTimeout(12, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    @JvmStatic
    fun check(currentVersion: String): Result = try {
        val req = Request.Builder()
            .url(RELEASES_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "AVBox-UpdateChecker")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                AppLog.e("$TAG http=${resp.code}")
                return Result(State.ERROR, message = "检查失败（HTTP ${resp.code}）")
            }
            val body = resp.body?.string().orEmpty()
            val arr = JsonParser.parseString(body).let { if (it.isJsonArray) it.asJsonArray else JsonArray() }
            val best = pickLatest(arr)
            if (best == null) {
                Result(State.UP_TO_DATE, message = "已是最新版本")
            } else {
                val remote = versionParts(best.tag)
                val local = versionParts(currentVersion)
                if (!newerThan(remote, local)) {
                    Result(State.UP_TO_DATE, version = best.tag, message = "已是最新版本")
                } else {
                    Result(
                        State.AVAILABLE,
                        version = best.tag,
                        notes = best.notes,
                        url = best.url,
                        message = "发现新版本 ${best.tag}",
                    )
                }
            }
        }
    } catch (t: Throwable) {
        AppLog.e("$TAG failed ${t.javaClass.simpleName} ${t.message}")
        Result(State.ERROR, message = "无法连接 GitHub，请稍后重试")
    }

    private data class Candidate(val tag: String, val notes: String, val url: String, val published: String)

    private fun pickLatest(arr: JsonArray): Candidate? {
        var best: Candidate? = null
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
            if (current == null || newerThan(parts, versionParts(current.tag)) ||
                (parts == versionParts(current.tag) && published > current.published)
            ) {
                var apk = ""
                val assets = o.getAsJsonArray("assets")
                if (assets != null) {
                    for (a in assets) {
                        if (!a.isJsonObject) continue
                        val ao = a.asJsonObject
                        val name = str(ao, "name")
                        val link = str(ao, "browser_download_url")
                        if (name.endsWith(".apk", true) && link.isNotEmpty()) {
                            apk = link
                            break
                        }
                    }
                }
                best = Candidate(
                    tag = tag,
                    notes = str(o, "body").take(1200),
                    url = apk.ifEmpty { str(o, "html_url").ifEmpty { REPO_URL } },
                    published = published,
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

    private fun str(o: com.google.gson.JsonObject, key: String): String {
        if (!o.has(key)) return ""
        val e = o.get(key) ?: return ""
        if (e.isJsonNull || !e.isJsonPrimitive) return ""
        return runCatching { e.asString }.getOrDefault("")
    }

    private fun bool(o: com.google.gson.JsonObject, key: String): Boolean {
        if (!o.has(key)) return false
        val e = o.get(key) ?: return false
        if (!e.isJsonPrimitive) return false
        return runCatching { e.asBoolean }.getOrDefault(false)
    }
}
