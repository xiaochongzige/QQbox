package com.github.avbox.osc.api

import android.content.Context
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.KV
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * =============================================================================
 * 启动画面本地缓存
 * -----------------------------------------------------------------------------
 * 需求：后台下发的启动画面只在第一次去取图片地址并落盘；之后每次冷启动检查本地
 * 缓存，命中就直接渲染缓存文件，握手（「正在连接服务器…」）阶段不再出现空白；
 * 缓存缺失才继续走后台地址。
 *
 * 为什么独立落盘而不依赖 Coil 磁盘缓存：
 *   SecureGate 握手阶段 ini 尚未同步、网络也未就绪，连「图片地址」都拿不到，
 *   只认本地文件。Coil 的 disk cache 以 URL 为 key，无法在此阶段命中。
 *
 * 缓存位置：filesDir/splash_cache/start_splash.bin（app 内部存储，系统不会自动回收）
 * URL 记录：KV["splash.cache.url"]，用于后台换图时触发更新；下载原子写，失败保留旧缓存。
 * 调用约定：sync()/syncFromBackend() 必须在 IO 线程；cachedFile()/resolve() 可在主线程。
 * =============================================================================
 */
object StartSplashCache {

    private const val TAG = "echo-start-splash"
    private const val KEY_URL = "splash.cache.url"
    private const val DIR = "splash_cache"
    private const val NAME = "start_splash.bin"
    private const val MAX_BYTES = 30 * 1024 * 1024
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 15000

    private val VIDEO_SUFFIX = listOf(".mp4", ".m3u8", ".m3u", ".ts", ".mkv", ".mov", ".webm")

    /** 视频类启动画面不进图片缓存（体积不可控），仍走 StartAdGate 的 ExoPlayer。 */
    @JvmStatic
    fun isVideo(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        return VIDEO_SUFFIX.any { path.endsWith(it) }
    }

    @JvmStatic
    fun backendUrl(): String = BackConfig.startAdMobile().trim().ifEmpty { BackConfig.startAdTv().trim() }

    private fun file(context: Context): File = File(context.filesDir, "$DIR/$NAME")

    /** 握手阶段唯一入口：只看本地文件，不访问后台、不读 ini、不发网络请求。 */
    @JvmStatic
    fun cachedFile(context: Context): File? {
        return try {
            val f = file(context.applicationContext)
            if (f.isFile && f.length() > 0 && isImageBytes(f)) f else null
        } catch (t: Throwable) {
            AppLog.e("$TAG cachedFile failed ${t.message}")
            null
        }
    }

    /**
     * 展示层模型：缓存命中且 URL 未变 -> 本地 File；否则回落后台地址。
     * 复杂度 O(1)，只做一次小文件头读取，不阻塞组合。
     */
    @JvmStatic
    fun resolve(context: Context, url: String): Any {
        if (url.isEmpty() || isVideo(url)) return url
        val f = cachedFile(context) ?: return url
        val cachedUrl = try { KV.get(KEY_URL, "") } catch (t: Throwable) { "" }
        return if (cachedUrl == url) f else url
    }

    /**
     * 首次加载后（或后台换图后）把图片落盘。IO 线程调用。
     * 地址未变 + 文件有效 -> 直接返回，实现「只有第一次去从后台取地址」。
     */
    @JvmStatic
    @Synchronized
    fun sync(context: Context, url: String) {
        val app = context.applicationContext
        if (url.isEmpty() || isVideo(url)) {
            clear(app)
            return
        }
        val f = file(app)
        val cachedUrl = try { KV.get(KEY_URL, "") } catch (t: Throwable) { "" }
        if (cachedUrl == url && f.isFile && f.length() > 0 && isImageBytes(f)) {
            AppLog.i("$TAG hit url=$url size=${f.length()}")
            return
        }
        download(app, url, f)
    }

    /** ini 同步后的编排入口：从 BackConfig 取当前后台地址，异步线程调用。 */
    @JvmStatic
    fun syncFromBackend(context: Context) {
        sync(context, backendUrl())
    }

    private fun download(app: Context, url: String, dst: File) {
        var conn: HttpURLConnection? = null
        val tmp = File(dst.parentFile, "$NAME.tmp")
        try {
            val dir = dst.parentFile ?: return
            if (!dir.exists() && !dir.mkdirs()) {
                AppLog.e("$TAG mkdir failed ${dir.absolutePath}")
                return
            }
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AVBox")
                setRequestProperty("Accept", "image/*,*/*;q=0.8")
            }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                AppLog.e("$TAG http code=$code url=$url")
                return
            }
            val declared = conn.contentLength
            if (declared > MAX_BYTES) {
                AppLog.e("$TAG too large declared=$declared url=$url")
                return
            }
            var total = 0
            conn.inputStream.use { ins ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) {
                            AppLog.e("$TAG stream exceeded limit url=$url")
                            return
                        }
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            }
            if (total == 0 || !isImageBytes(tmp)) {
                AppLog.e("$TAG not an image bytes=$total url=$url")
                tmp.delete()
                return
            }
            // 原子替换：先写 tmp 再 rename，写坏不影响旧缓存，保证「有就直接用缓存的」
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                AppLog.e("$TAG rename failed")
                tmp.delete()
                return
            }
            KV.put(KEY_URL, url)
            AppLog.i("$TAG cached bytes=$total url=$url path=${dst.absolutePath}")
        } catch (t: Throwable) {
            AppLog.e("$TAG download failed ${t.message}")
            tmp.delete()   // 失败保留旧缓存，下次启动仍可用
        } finally {
            try { conn?.disconnect() } catch (t: Throwable) { /* ignore */ }
        }
    }

    /** 后台把启动画面地址清空时，同步清掉缓存，避免继续显示旧图。 */
    private fun clear(app: Context) {
        try {
            file(app).delete()
            KV.delete(KEY_URL)
            AppLog.i("$TAG cleared")
        } catch (t: Throwable) {
            AppLog.e("$TAG clear failed ${t.message}")
        }
    }

    /** 只看文件头魔数，防止把 HTML 错误页当图片缓存下来。O(1)，读 12 字节。 */
    private fun isImageBytes(f: File): Boolean {
        if (!f.isFile || f.length() < 4) return false
        val head = ByteArray(12)
        val n = try {
            f.inputStream().use { it.read(head) }
        } catch (t: Throwable) { -1 }
        if (n < 4) return false
        fun starts(sig: ByteArray): Boolean {
            if (n < sig.size) return false
            for (i in sig.indices) if (head[i] != sig[i]) return false
            return true
        }
        return starts(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())) ||   // JPEG
            starts(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) || // PNG
            starts("GIF87a".toByteArray(Charsets.US_ASCII)) ||
            starts("GIF89a".toByteArray(Charsets.US_ASCII)) ||
            (starts("RIFF".toByteArray(Charsets.US_ASCII)) &&
                n >= 12 && head[8] == 'W'.code.toByte() && head[9] == 'E'.code.toByte() &&
                head[10] == 'B'.code.toByte() && head[11] == 'P'.code.toByte())
    }
}
