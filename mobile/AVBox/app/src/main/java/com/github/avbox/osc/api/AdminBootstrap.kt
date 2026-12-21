package com.github.avbox.osc.api

import com.github.avbox.osc.ui.settings.UiSettingsState
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.KV
import com.github.avbox.osc.util.KVKeys

/**
 * =============================================================================
 * AVBox <-> 真实后台「启动引导 / 编排层」
 * 目标仓库: github.com/xiaochongzige/AVBox (fork)
 * -----------------------------------------------------------------------------
 * 职责切分：
 *   AdminConfigClient —— 协议层：HTTP / RC4 / act=ini 解密 / 全字段落 KV / 订阅注入
 *   BackConfig        —— 配置门面：ini.msg 70 字段的语义化读取
 *   本文件           —— 编排层：何时同步、超时、把后台开关作用到 AVBox 原生状态
 *
 * 接入点（端点由分片加密通道在运行时解密获得，源码不含明文）：
 *   AppBootstrap.start()                 冷启动，在 startInit() 读 API_URL 之前同步
 *   ConfigManageViewModel.applyAdmin()   配置管理页手动同步 / 改后台地址
 *   ConfigManagePage                    「对接后台」入口（只读展示 + 同步）
 *
 * 线路全控：sync() 把 app_json 写入 KVKeys.API_URL，点播 sites[]/直播 lives[]
 * 全部来自后台 /app/api.json；前端配置管理页不再提供手动增删/切换入口。
 *
 * 依赖：全部为项目已有依赖（KV / KVKeys / UiSettingsState / AppLog），无新增 gradle 依赖。
 * =============================================================================
 */
object AdminBootstrap {

    private const val TAG = "AdminBootstrap"

    /**
     * 冷启动 / 手动同步统一入口。
     * 默认启用（内置真实后台端点）；用户显式禁用后才跳过。
     * 用独立线程 + join 做硬超时：后台不可达时最多阻塞 timeoutMs，
     * 保证 AppBootstrap.startInit() 不会被无限拖住。调用方应处于 IO 线程。
     */
    @JvmStatic
    @JvmOverloads
    fun syncIfEnabled(timeoutMs: Long = 5000L): Boolean {
        if (!AdminConfigClient.isEnabled()) {
            AppLog.i("$TAG disabled, skip")
            return false
        }
        // 局部 var 被线程捕获后是普通 ObjectRef 字段，join 后主线程不一定看得到写入；
        // 用 AtomicBoolean 保证跨线程可见，避免明明同步成功却返回 false。
        val result = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = Thread({
            result.set(try {
                val ok = AdminConfigClient.sync(applySubscription = true)
                if (ok) {
                    BackConfig.invalidate()
                    applyBackendSwitches()
                    // 用户选过仓库线路时，同步后写回，避免 act=ini 把 API_URL 覆盖成主接口
                    RepoConfig.restoreSelectionIfNeeded()
                }
                ok
            } catch (t: Throwable) {
                AppLog.e("$TAG sync failed ${t.message}")
                false
            })
        }, "admin-sync")
        worker.isDaemon = true
        worker.start()
        try {
            worker.join(timeoutMs)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (worker.isAlive) {
            AppLog.e("$TAG sync timeout ${timeoutMs}ms, continue with local config")
            worker.interrupt()
        }
        return result.get()
    }

    /**
     * 后台「多个用|分开」等配置改动后即时生效入口：重新拉 act=ini 并刷新 BackConfig 缓存。
     * 冷启动之外，「仓库」页 / 线路权限摘要进入时也调用，避免改完后台必须重启 App。
     * 应在 IO 线程调用；内部有 timeoutMs 硬超时，失败时保留本地缓存不影响页面。
     */
    @JvmStatic
    fun syncNow(timeoutMs: Long = 5000L): Boolean {
        val ok = syncIfEnabled(timeoutMs)
        BackConfig.invalidate()
        return ok
    }

    /** 设置页启用/更换后台：写地址 -> 立即同步 -> 由调用方触发 AppBootstrap.onApiUrlChanged()。 */
    @JvmStatic
    fun enable(endpoint: String, appid: Int): Boolean {
        val url = endpoint.trim().trimEnd('/')
        if (url.isEmpty()) return false
        AdminConfigClient.setEndpoint(url)
        AdminConfigClient.setAppid(appid)
        AppLog.i("$TAG enabled endpoint=$url app=$appid")
        return syncIfEnabled()
    }

    /**
     * 把后台开关作用到 AVBox 原生状态（只写类型确定的键，避免 KV 解码兜底）。
     * 其余 60+ 字段由 BackConfig 按需读取，前端各功能自行消费。
     */
    @JvmStatic
    fun applyBackendSwitches(): Int {
        var applied = 0
        // 底部「直播」按钮常驻（保留原版），不再由后台 ui_state_live 隐藏。
        // 点击后的直播源由 BackendLiveSource 按
        //   「后台直播接口优先 -> 不存在则回落线路 api.json 的 lives[]」决策，
        // 因此后台开关不再决定按钮显隐，只保留用户偏好设置里的手动隐藏能力。
        KV.put(KVKeys.NAV_LIVE_HIDDEN, false)
        UiSettingsState.reload()
        applied++
        AppLog.i("$TAG backend switches applied=$applied liveButtonVisible=true")
        return applied
    }

    // ------------------------------------------------------------ 回显 / 状态
    @JvmStatic
    fun endpoint(): String = if (AdminConfigClient.isEnabled()) AdminConfigClient.endpoint() else ""

    @JvmStatic
    fun appid(): Int = AdminConfigClient.appid()

    @JvmStatic
    fun isEnabled(): Boolean = AdminConfigClient.isEnabled()

    @JvmStatic
    fun lastSyncText(): String = AdminConfigClient.lastSyncText()

    /** 后台托管模式：启用后台即锁定线路，前端不提供手动线路管理。 */
    @JvmStatic
    fun isBackendManaged(): Boolean = AdminConfigClient.isEnabled()

    /** 供配置管理页只读展示的后台线路摘要。 */
    @JvmStatic
    fun lineSummary(): String {
        val primary = BackConfig.primaryUrl()
        return when {
            primary.isEmpty() -> "尚未同步后台线路"
            else -> "点播/直播：${BackConfig.appName()}（后台下发）\n$primary"
        }
    }
}
