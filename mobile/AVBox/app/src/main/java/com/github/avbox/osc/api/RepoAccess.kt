package com.github.avbox.osc.api

import com.github.avbox.osc.util.AppLog

/**
 * =============================================================================
 * 「应用管理-编辑」四个多仓线路权限字段的落地判定（后台 ini 下发，BackConfig 读取）
 * -----------------------------------------------------------------------------
 *  edit.php:302  ui_vipdc          多仓线路里只有VIP才显示的线路【多个用|分开 多仓名称】
 *  edit.php:308  ui_vipdc_zdmc     多仓线路里只有指定账号才显示的线路【多个用|分开 多仓名称】
 *  edit.php:314  ui_vipdc_zdzh     只有指定账号才显示的线路【多个用|分开 账号名称】
 *  edit.php:320  ui_vipdc_zdzhpass 指定账号线路需要输入的密码
 *
 * 判定模型（按线路名称匹配，名称取自仓库配置 sourceName/name）：
 *   - NORMAL     普通线路：始终可见、可直接选择。
 *   - VIP_ONLY   名称命中 ui_vipdc：仅 UserSession.isVip() 为真时可见。
 *   - RESTRICTED 名称命中 ui_vipdc_zdmc：仅当
 *       (a) 当前登录账号命中 ui_vipdc_zdzh 白名单，或
 *       (b) 用户已输入 ui_vipdc_zdzhpass 正确密码解锁
 *     时可见；否则隐藏。未登录一律隐藏。
 *   - 四个字段为空时不做任何限制（后台当前实况），保持既有行为不破坏。
 *
 * 【配置门控】功能整体是否启用，只看后台是否填入了线路名称：
 *   isEnabled() = ui_vipdc 非空 或 ui_vipdc_zdmc 非空
 *   账号名单 / 解锁密码是附属参数，单独填写不构成启用——前端「线路权限」
 *   入口在 isEnabled() 为 false 时完全不渲染，也不做任何线路过滤。
 * 逐字段独立生效（未填的字段，其对应通路不启用）：
 *   ui_vipdc          → VIP 线路隐藏判定
 *   ui_vipdc_zdmc     → 指定账号线路隐藏判定
 *   ui_vipdc_zdzh     → 白名单账号直接放行
 *   ui_vipdc_zdzhpass → 输密码解锁；未配置时该通路不生效，且不自动放行
 *
 * 密码解锁状态为进程内会话态：logout / 后台配置变更后失效。
 * 纯判定函数（classify/isVisible/unlock）不依赖 Android，便于离线复刻验证。
 * =============================================================================
 */
object RepoAccess {

    private const val TAG = "RepoAccess"

    enum class Kind { NORMAL, VIP_ONLY, RESTRICTED }

    /** 会话级解锁标记：输入过正确密码后，本次会话内可见指定账号线路。 */
    @Volatile
    private var unlocked = false

    /** 后台字段名，供校验/报告引用。 */
    const val F_VIP = "ui_vipdc"
    const val F_ZDMC = "ui_vipdc_zdmc"
    const val F_ZDZH = "ui_vipdc_zdzh"
    const val F_PASS = "ui_vipdc_zdzhpass"

    @JvmStatic
    fun onSessionChanged() {
        unlocked = false
        AppLog.i("$TAG unlock reset")
    }

    /** 用 | 或全角｜分隔，去空白与空项；名称大小写不敏感匹配。 */
    @JvmStatic
    fun splitNames(raw: String): Set<String> = raw
        .split('|', '｜', ',', '，', '\n')
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .toSet()

    @JvmStatic fun vipNames(): Set<String> = splitNames(BackConfig.vipDepot())
    @JvmStatic fun restrictedNames(): Set<String> = splitNames(BackConfig.vipDepotName())
    @JvmStatic fun allowedAccounts(): Set<String> = splitNames(BackConfig.vipDepotAccount())
    @JvmStatic fun password(): String = BackConfig.vipDepotPass().trim()

    /**
     * 线路权限功能是否启用：只有后台在 ui_vipdc / ui_vipdc_zdmc 填入了线路名称才算。
     * 只填密码或账号名单（线上当前实况：密码=123456、其余为空）不构成启用，
     * 前端入口与线路过滤都不会出现，避免在界面上暴露无意义的模块。
     */
    @JvmStatic
    fun isEnabled(): Boolean = vipNames().isNotEmpty() || restrictedNames().isNotEmpty()

    /** ui_vipdc_zdzhpass 非空，密码解锁通路才生效。 */
    @JvmStatic
    fun passwordConfigured(): Boolean = password().isNotEmpty()

    /** ui_vipdc_zdzh 非空，白名单账号直接放行通路才生效。 */
    @JvmStatic
    fun accountsConfigured(): Boolean = allowedAccounts().isNotEmpty()

    @JvmStatic
    fun classify(name: String): Kind {
        val n = name.trim().lowercase()
        if (restrictedNames().contains(n)) return Kind.RESTRICTED
        if (vipNames().contains(n)) return Kind.VIP_ONLY
        return Kind.NORMAL
    }

    /**
     * 单条线路对当前用户是否可见。
     * 参数显式传入，便于离线验证脚本用真实后台数据复刻。
     */
    @JvmStatic
    fun isVisible(
        name: String,
        loggedIn: Boolean,
        isVip: Boolean,
        account: String,
        vipSet: Set<String>,
        restrictedSet: Set<String>,
        accountSet: Set<String>,
        isUnlocked: Boolean,
    ): Boolean {
        val n = name.trim().lowercase()
        if (restrictedSet.contains(n)) {
            if (!loggedIn) return false
            val acc = account.trim().lowercase()
            if (accountSet.isNotEmpty() && accountSet.contains(acc)) return true
            return isUnlocked
        }
        if (vipSet.contains(n)) return isVip
        return true
    }

    /** 当前会话下该名称是否可见（读 UserSession + BackConfig）。 */
    @JvmStatic
    fun visibleNow(name: String): Boolean {
        // 后台未配置 VIP / 指定账号线路名 → 功能未启用，所有线路原样可见
        if (!isEnabled()) return true
        return isVisible(
            name = name,
            loggedIn = UserSession.isLoggedIn(),
            isVip = UserSession.isVip(),
            account = UserSession.account(),
            vipSet = vipNames(),
            restrictedSet = restrictedNames(),
            accountSet = allowedAccounts(),
            // 密码字段未配置时，密码解锁通路不生效，不自动放行
            isUnlocked = unlocked && passwordConfigured(),
        )
    }

    /** 过滤仓库线路清单，返回当前用户可见的线路。 */
    @JvmStatic
    fun filter(lines: List<RepoConfig.RepoLine>): List<RepoConfig.RepoLine> {
        if (!isEnabled()) return lines
        return lines.filter { visibleNow(it.name) }
    }

    @JvmStatic
    fun hiddenCount(lines: List<RepoConfig.RepoLine>): Int {
        if (!isEnabled()) return 0
        return lines.count { !visibleNow(it.name) }
    }

    /** 是否存在需要密码/账号才能看到的线路（决定是否展示解锁入口）。 */
    @JvmStatic
    fun hasRestricted(lines: List<RepoConfig.RepoLine>): Boolean =
        lines.any { classify(it.name) == Kind.RESTRICTED }

    @JvmStatic
    fun isUnlocked(): Boolean = unlocked

    /** 校验密码；只有后台配置了 ui_vipdc_zdzhpass 时该通路才生效。 */
    @JvmStatic
    fun unlock(input: String): Boolean {
        val p = password()
        // 密码未配置 → 密码解锁通路未启用，不置位、不自动放行
        if (p.isEmpty()) return false
        return if (input.trim() == p) {
            unlocked = true
            AppLog.i("$TAG unlock ok")
            true
        } else false
    }
}
