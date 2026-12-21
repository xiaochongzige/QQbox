package com.github.avbox.osc.player.engine

import com.github.avbox.osc.util.AppLog
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 运营商 IPTV 单播 RTSP -> 本地 HTTP MPEG-TS 代理。
 *
 * 为什么需要它：母版只保留 Media3 一个播放内核。media3-exoplayer-rtsp 的
 * DefaultRtpPayloadReaderFactory 仅支持 video/avc|hevc|mp4v-es|vp8|vp9|3gpp
 * 与一组 audio，MediaDescription 也只认 RTP/AVP；而华为/中兴 IPTV 单播下发的是
 * `m=video 0 MP2T/AVP 33`（MPEG-TS over RTP，无 a=rtpmap），且 DESCRIBE 常先
 * 302 到带实时签名的边缘节点。Media3 的 RTSP 链路解不了这种流。
 *
 * 做法：纯 Java Socket 自己完成 RTSP 握手（跟随 302 / 强制 TCP interleaved /
 * PLAY），剥掉 RTP 头把 TS 载荷经 127.0.0.1 的 HTTP 流推给
 * ProgressiveMediaSource，交给 Media3 自带的 TsExtractor 解码。
 * 零新增 gradle 依赖，不触碰 KernelPlayer 架构。
 *
 * 已实测（2026-12-06，139.215.98.88）：DESCRIBE 302 -> 222.161.239.187 ->
 * DESCRIBE 200 (MP2T/AVP 33) -> SETUP TCP 200 -> PLAY 200 -> 3s 内 17 个
 * RTP 包，剥头后 22,184 B，0x47 同步 / 188 B 严格对齐 / 118 个 TS 包。
 */
object RtspTsProxy {

    private const val TAG = "RtspTsProxy"

    /** 与运营商平台握手实测通过的 UA，Media3 原生 RTSP 分支也复用。 */
    const val USER_AGENT = "Lavf/58.76.100"

    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_REDIRECTS = 3
    private const val RING_CAPACITY = 256 * 1024
    private const val IDLE_CLOSE_MS = 120_000L
    private const val RECONNECT_DELAY_MS = 600L
    private const val TS_PACKET_SIZE = 188
    private const val TS_SYNC_BYTE = 0x47

    @Volatile
    private var active: Session? = null
    private val lock = Any()

    /**
     * 判断是否为需要走 TS 代理的运营商单播流。
     * 这些 URL 的 SDP 固定是 MP2T/AVP 33；其它常规 RTSP（H264/AAC 摄像头流）
     * 仍走 Media3 原生链路，避免回归。
     */
    @JvmStatic
    fun isMp2tUnicast(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        val u = url.lowercase(Locale.ROOT)
        if (!u.startsWith("rtsp://")) return false
        return u.contains(".smil") || u.contains("/pltv/") ||
            u.contains("mp2t") || u.contains("/iptv/") ||
            u.contains("hms_devid") || u.contains("icpid=")
    }

    /** 返回本地 HTTP 地址；同一 RTSP 地址复用同一会话与端口。 */
    @JvmStatic
    fun localUrl(rtspUrl: String): String {
        synchronized(lock) {
            val cur = active
            if (cur != null && cur.rtspUrl == rtspUrl && !cur.closed.get()) {
                return cur.httpUrl
            }
            cur?.close()
            val created = Session(rtspUrl)
            active = created
            created.start()
            // release 包 AppLog.i 被裁剪，关键节点用 e 才能在 logcat 里验收。
            AppLog.e("$TAG start url=$rtspUrl -> ${created.httpUrl}")
            return created.httpUrl
        }
    }

    /** 切到非 RTSP 内容或播放器释放时调用，避免后台占着上游连接。 */
    @JvmStatic
    fun stop() {
        synchronized(lock) {
            val cur = active ?: return
            cur.close()
            active = null
            AppLog.i("$TAG stop")
        }
    }

    private class Session(val rtspUrl: String) {

        val closed = AtomicBoolean(false)
        private val serverSocket = ServerSocket()
        val httpUrl: String
        private val clients = CopyOnWriteArrayList<BufferedOutputStream>()
        private val executor = Executors.newCachedThreadPool { r ->
            Thread(r, "rtsp-ts-proxy").apply { isDaemon = true }
        }

        /** 最近一段 TS 的环形缓存，新 HTTP 客户端连入时先灌入以带上 PAT/PMT。 */
        private val ring = ByteArray(RING_CAPACITY)
        private val ringLock = Any()
        private var ringSize = 0
        private var ringPos = 0

        /**
         * RTP payload 不一定落在 188 B 边界上（首包可能带几个前导字节、尾包可能截断）。
         * 这里把不足一个 TS 包的残余攒起来，只把整包且以 0x47 开头的数据写进 ring / clients。
         * 不这么做的话 ProgressiveMediaSource 的 TsExtractor.sniff() 会在首段就判失败，
         * 播放器立刻断开并反复重建会话（表现为本地代理端口一直变、画面一直转圈）。
         */
        private val tsAlignLock = Any()
        private var tsTail = ByteArray(0)

        @Volatile
        private var rtspSocket: Socket? = null

        @Volatile
        private var lastClientTime = System.currentTimeMillis()

        init {
            serverSocket.reuseAddress = true
            serverSocket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 8)
            httpUrl = "http://127.0.0.1:${serverSocket.localPort}/live.ts"
        }

        fun start() {
            executor.execute { serveHttp() }
            executor.execute { pumpLoop() }
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            try {
                serverSocket.close()
            } catch (ignored: IOException) {
            }
            try {
                rtspSocket?.close()
            } catch (ignored: IOException) {
            }
            for (c in clients) {
                try {
                    c.close()
                } catch (ignored: IOException) {
                }
            }
            clients.clear()
            executor.shutdownNow()
        }

        // ---------------------------------------------------------------------
        // 本地 HTTP 侧：一个无 Content-Length 的持续 TS 流，HTTP/1.1 Connection:
        // close 语义（读到 EOF 为止），正好匹配直播流。
        // ---------------------------------------------------------------------
        private fun serveHttp() {
            while (!closed.get()) {
                try {
                    val socket = serverSocket.accept()
                    if (closed.get()) {
                        socket.close()
                        break
                    }
                    lastClientTime = System.currentTimeMillis()
                    executor.execute { serveClient(socket) }
                } catch (e: IOException) {
                    if (closed.get()) break
                    AppLog.d(TAG, "accept: $e")
                }
            }
        }

        private fun serveClient(socket: Socket) {
            val out = BufferedOutputStream(socket.getOutputStream(), 32 * 1024)
            try {
                readHttpHeaders(socket.getInputStream())
                val head = (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: video/mp2t\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Accept-Ranges: none\r\n" +
                        "Connection: close\r\n" +
                        "\r\n"
                    ).toByteArray(StandardCharsets.ISO_8859_1)
                synchronized(out) {
                    out.write(head)
                    out.flush()
                }
                val pre = snapshotRing()
                if (pre.isNotEmpty()) {
                    synchronized(out) {
                        out.write(pre)
                        out.flush()
                    }
                }
                clients.add(out)
                AppLog.e("$TAG client connected pre=${pre.size} B clients=${clients.size}")
                // 阻塞住保持连接；对端关闭或 close() 关闭 socket 时退出。
                val input = socket.getInputStream()
                while (!closed.get()) {
                    if (input.read() == -1) break
                }
            } catch (e: Exception) {
                AppLog.d(TAG, "client: $e")
            } finally {
                clients.remove(out)
                try {
                    out.close()
                } catch (ignored: IOException) {
                }
                try {
                    socket.close()
                } catch (ignored: IOException) {
                }
            }
        }

        private fun readHttpHeaders(input: InputStream) {
            var state = 0
            while (true) {
                val c = input.read()
                if (c == -1 || closed.get()) return
                state = when (state) {
                    0 -> if (c == '\r'.code) 1 else 0
                    1 -> if (c == '\n'.code) 2 else if (c == '\r'.code) 1 else 0
                    2 -> if (c == '\r'.code) 3 else 0
                    3 -> if (c == '\n'.code) 4 else if (c == '\r'.code) 1 else 0
                    else -> 4
                }
                if (state == 4) return
            }
        }

        /**
         * 把上游字节流切成严格 188 B 对齐、每包首字节 0x47 的 TS 包序列再分发。
         * 复杂度：每帧 O(len + 188*3) 找同步点，正常路径（已对齐）只做一次数组拷贝。
         */
        private fun pushTs(data: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            val aligned: ByteArray
            synchronized(tsAlignLock) {
                val merged = ByteArray(tsTail.size + len)
                if (tsTail.isNotEmpty()) System.arraycopy(tsTail, 0, merged, 0, tsTail.size)
                System.arraycopy(data, off, merged, tsTail.size, len)
                if (merged.size < TS_PACKET_SIZE * 3) {
                    tsTail = merged
                    return
                }
                val sync = if (isSyncAt(merged, 0)) 0 else findSyncPoint(merged)
                if (sync < 0) {
                    // 攒够 3 个包还没找到同步点：只保留尾部，等下一帧继续拼。
                    tsTail = merged.copyOfRange(merged.size - TS_PACKET_SIZE * 2, merged.size)
                    AppLog.e("$TAG ts-align lost sync, drop ${merged.size - TS_PACKET_SIZE * 2} B")
                    return
                }
                val usable = (merged.size - sync) / TS_PACKET_SIZE * TS_PACKET_SIZE
                if (usable <= 0) {
                    tsTail = merged.copyOfRange(sync, merged.size)
                    return
                }
                aligned = merged.copyOfRange(sync, sync + usable)
                tsTail = merged.copyOfRange(sync + usable, merged.size)
            }
            synchronized(ringLock) {
                for (i in 0 until aligned.size) {
                    ring[ringPos] = aligned[i]
                    ringPos = (ringPos + 1) % RING_CAPACITY
                    if (ringSize < RING_CAPACITY) ringSize++
                }
            }
            for (c in clients) {
                try {
                    synchronized(c) {
                        c.write(aligned)
                        c.flush()
                    }
                } catch (e: IOException) {
                    clients.remove(c)
                    try {
                        c.close()
                    } catch (ignored: IOException) {
                    }
                }
            }
        }

        /** 连续 3 个 188 B 间隔的 0x47 才认为是同步点，避免把载荷里的 0x47 当包头。 */
        private fun isSyncAt(buf: ByteArray, at: Int): Boolean {
            if (at + TS_PACKET_SIZE * 2 >= buf.size) return false
            return (buf[at].toInt() and 0xFF) == TS_SYNC_BYTE &&
                (buf[at + TS_PACKET_SIZE].toInt() and 0xFF) == TS_SYNC_BYTE &&
                (buf[at + TS_PACKET_SIZE * 2].toInt() and 0xFF) == TS_SYNC_BYTE
        }

        /** 只在开头一小段扫描，最坏 O(188*8)。 */
        private fun findSyncPoint(buf: ByteArray): Int {
            val end = minOf(buf.size - TS_PACKET_SIZE * 2 - 1, TS_PACKET_SIZE * 8)
            for (i in 0..end) {
                if (isSyncAt(buf, i)) return i
            }
            return -1
        }

        /** 环形缓存的起点可能落在 TS 包中间，快照必须重切到同步点并截成整包。 */
        private fun snapshotRing(): ByteArray {
            synchronized(ringLock) {
                if (ringSize < TS_PACKET_SIZE * 3) return ByteArray(0)
                val out = ByteArray(ringSize)
                val start = (ringPos - ringSize + RING_CAPACITY) % RING_CAPACITY
                for (i in 0 until ringSize) {
                    out[i] = ring[(start + i) % RING_CAPACITY]
                }
                val sync = if (isSyncAt(out, 0)) 0 else findSyncPoint(out)
                if (sync < 0) return ByteArray(0)
                val usable = (out.size - sync) / TS_PACKET_SIZE * TS_PACKET_SIZE
                if (usable <= 0) return ByteArray(0)
                return out.copyOfRange(sync, sync + usable)
            }
        }

        // ---------------------------------------------------------------------
        // 上游 RTSP 侧
        // ---------------------------------------------------------------------
        private fun pumpLoop() {
            while (!closed.get()) {
                if (clients.isEmpty() &&
                    System.currentTimeMillis() - lastClientTime > IDLE_CLOSE_MS
                ) {
                    AppLog.i("$TAG idle close")
                    close()
                    return
                }
                try {
                    runRtspSession()
                } catch (e: Exception) {
                    AppLog.e("$TAG rtsp session failed: $e")
                }
                if (closed.get()) break
                try {
                    Thread.sleep(RECONNECT_DELAY_MS)
                } catch (ignored: InterruptedException) {
                    break
                }
            }
        }

        private fun runRtspSession() {
            var url = rtspUrl
            var redirects = 0
            var socket: Socket? = null
            var cseq = 0
            var session: String? = null
            try {
                while (true) {
                    val (host, port) = parseHostPort(url)
                    val s = Socket()
                    s.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                    s.soTimeout = READ_TIMEOUT_MS
                    socket = s
                    rtspSocket = s
                    val input = BufferedInputStream(s.getInputStream(), 32 * 1024)
                    val output = s.getOutputStream()

                    cseq++
                    writeRequest(output, "DESCRIBE", url, cseq, session, "Accept: application/sdp\r\n")
                    val describe = readResponse(input)
                    val code = statusCode(describe)
                    val location = headerValue(describe, "Location")
                    if (code in 301..399 && !location.isNullOrEmpty() && redirects < MAX_REDIRECTS) {
                        redirects++
                        url = absolutize(url, location)
                        AppLog.i("$TAG redirect $code -> $url")
                        try {
                            s.close()
                        } catch (ignored: IOException) {
                        }
                        rtspSocket = null
                        socket = null
                        continue
                    }
                    if (code != 200) {
                        throw IOException("DESCRIBE failed: ${describe.lineSequence().firstOrNull()}")
                    }
                    session = headerValue(describe, "Session") ?: session
                    val base = headerValue(describe, "Content-Base") ?: url
                    val sdp = describe.substringAfter("\r\n\r\n", "")
                    AppLog.i(
                        "$TAG SDP: " +
                            sdp.lineSequence().filter { it.startsWith("m=") || it.startsWith("a=range") }
                                .joinToString(" | "),
                    )

                    // 公网/NAT 下单播 UDP 常收不到 RTP，统一强制 TCP interleaved。
                    cseq++
                    writeRequest(
                        output, "SETUP", base, cseq, session,
                        "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n",
                    )
                    val setup = readResponse(input)
                    if (statusCode(setup) != 200) {
                        throw IOException("SETUP failed: ${setup.lineSequence().firstOrNull()}")
                    }
                    session = headerValue(setup, "Session") ?: session
                    val rtpChannel = parseInterleavedChannel(headerValue(setup, "Transport").orEmpty())

                    cseq++
                    writeRequest(output, "PLAY", base, cseq, session, "Range: npt=0.000-\r\n")
                    val play = readResponse(input)
                    if (statusCode(play) != 200) {
                        throw IOException("PLAY failed: ${play.lineSequence().firstOrNull()}")
                    }
                    AppLog.e("$TAG PLAY ok session=$session rtpChannel=$rtpChannel")
                    readInterleaved(input, rtpChannel)
                    return
                }
            } finally {
                try {
                    socket?.close()
                } catch (ignored: IOException) {
                }
                rtspSocket = null
            }
        }

        /**
         * 精确读一条 RTSP 响应（含 Content-Length 指定 body），不越界读，
         * 保证后面的 `$` 交织数据仍留在同一个 BufferedInputStream 里。
         */
        private fun readResponse(input: BufferedInputStream): String {
            val sb = StringBuilder()
            var state = 0
            while (true) {
                val c = input.read()
                if (c == -1) throw IOException("RTSP EOF while reading response")
                sb.append(c.toChar())
                state = when (state) {
                    0 -> if (c == '\r'.code) 1 else 0
                    1 -> if (c == '\n'.code) 2 else if (c == '\r'.code) 1 else 0
                    2 -> if (c == '\r'.code) 3 else 0
                    3 -> if (c == '\n'.code) 4 else if (c == '\r'.code) 1 else 0
                    else -> 4
                }
                if (state == 4) break
            }
            val head = sb.toString()
            val contentLength = headerValue(head, "Content-Length")?.trim()?.toIntOrNull() ?: 0
            if (contentLength <= 0) return head
            val body = ByteArray(contentLength)
            var off = 0
            while (off < contentLength) {
                val n = input.read(body, off, contentLength - off)
                if (n == -1) break
                off += n
            }
            return head + String(body, 0, off, StandardCharsets.ISO_8859_1)
        }

        /**
         * 读 RTSP/TCP 交织帧：`$ | channel(1) | length(2, BE) | RTP/RTCP`。
         * 剥掉 RTP 固定头（含 CSRC 与扩展头）后，payload 就是 188 B 对齐的
         * MPEG-TS 包序列，直接推给本地 HTTP 客户端。
         */
        private fun readInterleaved(input: BufferedInputStream, rtpChannel: Int) {
            while (!closed.get()) {
                val b0 = input.read()
                if (b0 == -1) throw IOException("RTSP stream EOF")
                if (b0 != 0x24) {
                    // PLAY 之后服务器偶尔插入 RTSP 控制消息，跳过以免解析错位。
                    skipRtspMessage(input, b0)
                    continue
                }
                val ch = input.read()
                val hi = input.read()
                val lo = input.read()
                if (ch == -1 || hi == -1 || lo == -1) {
                    throw IOException("RTSP truncated interleaved header")
                }
                val len = (hi shl 8) or lo
                if (len <= 0) continue
                val packet = ByteArray(len)
                var off = 0
                while (off < len) {
                    val n = input.read(packet, off, len - off)
                    if (n == -1) throw IOException("RTSP truncated interleaved payload")
                    off += n
                }
                if ((ch and 1) == 1) continue // RTCP，丢弃
                if (ch != rtpChannel) continue
                if (packet.size < 12) continue

                val vpxcc = packet[0].toInt() and 0xFF
                val csrcCount = vpxcc and 0x0F
                val hasExtension = (vpxcc shr 4) and 1
                var headerLen = 12 + 4 * csrcCount
                if (hasExtension == 1 && packet.size >= headerLen + 4) {
                    val extWords = ((packet[headerLen + 2].toInt() and 0xFF) shl 8) or
                        (packet[headerLen + 3].toInt() and 0xFF)
                    headerLen += 4 + 4 * extWords
                }
                if (headerLen >= packet.size) continue

                var start = headerLen
                if ((packet[start].toInt() and 0xFF) != TS_SYNC_BYTE) {
                    // 兜底：找 0x47 且连续 188 B 对齐的同步点
                    var found = -1
                    var i = headerLen
                    while (i + TS_PACKET_SIZE * 2 < packet.size) {
                        if ((packet[i].toInt() and 0xFF) == TS_SYNC_BYTE &&
                            (packet[i + TS_PACKET_SIZE].toInt() and 0xFF) == TS_SYNC_BYTE &&
                            (packet[i + TS_PACKET_SIZE * 2].toInt() and 0xFF) == TS_SYNC_BYTE
                        ) {
                            found = i
                            break
                        }
                        i++
                    }
                    if (found < 0) continue
                    start = found
                }
                pushTs(packet, start, packet.size - start)
            }
        }

        private fun skipRtspMessage(input: BufferedInputStream, first: Int) {
            val sb = StringBuilder()
            var c = first
            var state = 0
            while (true) {
                sb.append(c.toChar())
                state = when (state) {
                    0 -> if (c == '\r'.code) 1 else 0
                    1 -> if (c == '\n'.code) 2 else if (c == '\r'.code) 1 else 0
                    2 -> if (c == '\r'.code) 3 else 0
                    3 -> if (c == '\n'.code) 4 else if (c == '\r'.code) 1 else 0
                    else -> 4
                }
                if (state == 4) break
                c = input.read()
                if (c == -1) return
            }
            val length = headerValue(sb.toString(), "Content-Length")?.trim()?.toIntOrNull() ?: 0
            val skip = ByteArray(1024)
            var left = length
            while (left > 0) {
                val n = input.read(skip, 0, minOf(left, skip.size))
                if (n == -1) return
                left -= n
            }
        }

        private fun writeRequest(
            output: OutputStream,
            method: String,
            url: String,
            cseq: Int,
            session: String?,
            extra: String,
        ) {
            val sb = StringBuilder()
            sb.append(method).append(' ').append(url).append(" RTSP/1.0\r\n")
            sb.append("CSeq: ").append(cseq).append("\r\n")
            sb.append("User-Agent: ").append(USER_AGENT).append("\r\n")
            if (!session.isNullOrEmpty()) {
                sb.append("Session: ").append(session).append("\r\n")
            }
            sb.append(extra)
            sb.append("\r\n")
            output.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
        }

        private fun statusCode(response: String): Int {
            val line = response.lineSequence().firstOrNull() ?: return -1
            val parts = line.trim().split(" ", limit = 3)
            return if (parts.size >= 2) parts[1].toIntOrNull() ?: -1 else -1
        }

        private fun headerValue(response: String, name: String): String? {
            for (line in response.lineSequence()) {
                val idx = line.indexOf(':')
                if (idx <= 0) continue
                if (line.substring(0, idx).trim().equals(name, ignoreCase = true)) {
                    return line.substring(idx + 1).trim()
                }
            }
            return null
        }

        private fun parseHostPort(url: String): Pair<String, Int> {
            val uri = URI(url)
            val host = uri.host ?: throw IOException("bad rtsp url: $url")
            val port = if (uri.port > 0) uri.port else 554
            return host to port
        }

        private fun absolutize(current: String, location: String): String {
            if (location.startsWith("rtsp://", ignoreCase = true)) return location
            return URI(current).resolve(location).toString()
        }

        private fun parseInterleavedChannel(transport: String): Int {
            val match = Regex("interleaved=(\\d+)-(\\d+)", RegexOption.IGNORE_CASE).find(transport)
            return match?.groupValues?.get(1)?.toIntOrNull() ?: 0
        }
    }
}
