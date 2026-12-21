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
 *   - RESTRICTED 名称命中 ui_vipdc_zdmc：仅当前登录账号命中 ui_vipdc_zdzh
 *     白名单时可见；否则隐藏（此时按后台其它规则下发的线路使用）。未登录一律隐藏。
 *     密码不参与「是否显示」：ui_vipdc_zdzhpass 只在该线路被点击时弹出输入框校验，
 *     为空则点击直接应用。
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
 *   ui_vipdc_zdzhpass → 点击指定账号线路时弹窗校验；未配置则点击直接应用
 *
 * 密码为点击时一次性校验，无会话级解锁态；logout 不改变后台四字段。
 * 纯判定函数（classify/isVisible/verifyPassword）不依赖 Android，便于离线复刻验证。
 * =============================================================================
 */
object RepoAccess {

    private const val TAG = "RepoAccess"

    enum class Kind { NORMAL, VIP_ONLY, RESTRICTED }

    /** 后台字段名，供校验/报告引用。 */
    const val F_VIP = "ui_vipdc"
    const val F_ZDMC = "ui_vipdc_zdmc"
    const val F_ZDZH = "ui_vipdc_zdzh"
    const val F_PASS = "ui_vipdc_zdzhpass"

    /** 登录态变化时调用；密码为点击时一次性校验，不再有会话级解锁态。 */
    @JvmStatic
    fun onSessionChanged() {
        AppLog.i("$TAG session changed")
    }

    /**
     * 「多个用|分开」的归一：去首尾空白与成对引号、压掉内部空白、大小写不敏感。
     * 线路名（sourceName/name）与账号名共用同一个归一函数，保证两边口径一致。
     */
    @JvmStatic
    fun normalize(value: String): String = value.trim()
        .trim('"', '\'', '“', '”', '‘', '’')
        .replace(Regex("\\s+"), "")
        .lowercase()

    /**
     * 「多个用|分开」：后台原生分隔符是 `|`，同时兼容全角｜、逗号、分号、
     * 换行/制表与常见误输入；去空项并归一后去重。
     * 复杂度 O(n)，n 为字段长度；四个字段都很短，无性能瓶颈。
     */
    @JvmStatic
    fun splitNames(raw: String): Set<String> = raw
        .split('|', '｜', ',', '，', ';', '；', '\n', '\r', '\t')
        .map { normalize(it) }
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
        val n = normalize(name)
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
    ): Boolean {
        val n = normalize(name)
        val restricted = restrictedSet.mapTo(HashSet()) { normalize(it) }
        val vip = vipSet.mapTo(HashSet()) { normalize(it) }
        val accounts = accountSet.mapTo(HashSet()) { normalize(it) }
        if (restricted.contains(n)) {
            // 指定账号线路：只看白名单账号（多个用|分开逐个命中），密码解锁不影响可见性
            if (!loggedIn || accounts.isEmpty()) return false
            return accounts.contains(normalize(account))
        }
        if (vip.contains(n)) return isVip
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

    /** 清单里是否存在「指定账号线路」（供只读状态摘要使用，不控制任何交互入口）。 */
    @JvmStatic
    fun hasRestricted(lines: List<RepoConfig.RepoLine>): Boolean =
        lines.any { classify(it.name) == Kind.RESTRICTED }

    /** 后台是否给「指定账号线路」配了点击密码；与线路是否显示无关。 */
    @JvmStatic
    fun requiresPassword(name: String): Boolean =
        isEnabled() && classify(name) == Kind.RESTRICTED && passwordConfigured()

    /** 点击时校验密码；只有后台配置了 ui_vipdc_zdzhpass 才可能通过。 */
    @JvmStatic
    fun verifyPassword(input: String): Boolean {
        val p = password()
        if (p.isEmpty()) return false
        return input.trim() == p
    }
}
