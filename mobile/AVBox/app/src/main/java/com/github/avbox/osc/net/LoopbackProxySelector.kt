package com.github.avbox.osc.net

import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/**
 * 进程级 ProxySelector 包装：回环地址一律直连，其余委托给系统默认选择器。
 *
 * 为什么需要进程级而不是只改 OkHttp client：
 * 动态 spider（csp jar / js / py）在自己的 DexClassLoader 里创建 HttpURLConnection
 * 或默认 OkHttpClient，它们读的是 java.net.ProxySelector.getDefault()，宿主
 * HttpClients.proxySelector() 只对宿主自己的 client 生效，覆盖不到 jar 内部。
 * 雷电/部分 ROM 设了 global http_proxy=192.168.88.240:8888 时，jar 里
 * GoProxyManager.waitHealth 对 http://127.0.0.1:<port>/ 的探活会被送到外部代理，
 * 6 次全 false -> "Go proxy health check failed" -> 判定 Go 代理启动失败
 * -> csp 站点退化成 SpiderNull -> 首页「加载失败，请检查网络」。
 *
 * 复杂度：select() 为 O(1) 字符串判断 + 一次委托，无锁、无 IO。
 */
class LoopbackProxySelector private constructor(private val delegate: ProxySelector?) : ProxySelector() {

    override fun select(uri: URI?): List<Proxy> {
        if (uri != null && isLoopback(uri.host)) return listOf(Proxy.NO_PROXY)
        // 宿主后台端点必须继续委托系统代理：部分 ROM 的系统代理同时承担 DNS，
        // 直连会让 SecureLinkV2 握手卡在「正在连接服务器...」。
        // 端点由分片解密得到，在 SecureLinkV2.handshake() 里注册到这里。
        val host = uri?.host
        if (host != null && usesSystemProxy(host)) return delegateSelect(uri)
        // 系统 global http_proxy 是 ROM/抓包环境设置，不属于 APP 契约：
        // csp jar 的 Go 代理链路（sign / site / ext / 探活）被它改成走中间人后，
        // homeContent 在 BoundedCall 的 15s 上限内拿不到数据 -> loadFailed -> 首页
        // 「加载失败，请检查网络」。APP 内自定义代理规则走 OkProxySelector.proxy，
        // 不依赖这里，所以除后台端点外进程内一律直连，不改系统设置、不影响别的应用。
        if (!SYSTEM_PROXY_PASSTHROUGH_ENABLED) return listOf(Proxy.NO_PROXY)
        return delegateSelect(uri)
    }

    private fun delegateSelect(uri: URI?): List<Proxy> {
        if (delegate == null) return listOf(Proxy.NO_PROXY)
        // 系统选择器在某些 ROM 上会对畸形 URI 抛异常，异常时退回直连而不是让探活线程死掉
        return try {
            val proxies = delegate.select(uri)
            if (proxies == null || proxies.isEmpty()) listOf(Proxy.NO_PROXY) else proxies
        } catch (th: Throwable) {
            listOf(Proxy.NO_PROXY)
        }
    }

    override fun connectFailed(uri: URI, sa: SocketAddress, e: IOException) {
        if (delegate == null) return
        try {
            delegate.connectFailed(uri, sa, e)
        } catch (th: Throwable) {
            // 第三方 jar 的失败回调不参与宿主状态机，吞掉即可
        }
    }

    companion object {

        @Volatile
        private var installed: LoopbackProxySelector? = null

        /** 置 true 可恢复「非回环请求委托系统代理」的旧行为，用于单变量回滚对照。 */
        private const val SYSTEM_PROXY_PASSTHROUGH_ENABLED = false

        /** 必须保留系统代理的 host（宿主后台端点，随分片解密结果动态注册）。 */
        @Volatile
        private var systemProxyHosts: Set<String> = emptySet()

        @JvmStatic
        @Synchronized
        fun preferSystemProxy(hosts: Collection<String>) {
            val valid = hosts.map { it.lowercase() }.filter { it.isNotEmpty() }
            if (valid.isEmpty()) return
            systemProxyHosts = systemProxyHosts + valid
        }

        @JvmStatic
        fun usesSystemProxy(host: String): Boolean {
            val h = host.lowercase()
            val set = systemProxyHosts
            if (set.isEmpty()) return false
            if (h in set) return true
            return set.any { h.endsWith("." + it) }
        }

        /** 幂等安装；必须在 Application.onCreate 最早处调用，早于任何网络 client 构造。 */
        @JvmStatic
        @Synchronized
        fun install() {
            val current = ProxySelector.getDefault()
            if (current is LoopbackProxySelector) {
                installed = current
                return
            }
            val wrapper = LoopbackProxySelector(current)
            ProxySelector.setDefault(wrapper)
            installed = wrapper
            // 双保险：部分实现直接读 http.nonProxyHosts，不经过 ProxySelector
            try {
                System.setProperty("http.nonProxyHosts", "localhost|127.*|::1|[::1]")
            } catch (th: Throwable) {
                // 属性不可写时仍由 wrapper 生效
            }
        }

        @JvmStatic
        fun isLoopback(host: String?): Boolean {
            if (host.isNullOrEmpty()) return false
            val h = if (host.startsWith("[") && host.endsWith("]")) host.substring(1, host.length - 1) else host
            return "localhost".equals(h, ignoreCase = true) ||
                "::1" == h ||
                h == "127.0.0.1" ||
                h.startsWith("127.")
        }
    }
}
