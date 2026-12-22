package com.github.avbox.osc.api

import com.github.avbox.osc.util.KV
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * =============================================================================
 * 后台配置门面（真实后台「应用管理-编辑」页 91 字段 / ini.msg 70 字段）
 * -----------------------------------------------------------------------------
 * 唯一数据源：AdminConfigClient.sync() 解密 ini 后缓存的 admin.ini.msg JSON。
 * 所有前端功能（广告 / 试看 / 更新 / 公告 / 客服 / 屏蔽 / 线路 / 账号体系）
 * 统一从这里读取，不再散落硬编码。字段中文语义见 _fetch/live/field_map_full.json。
 *
 * 「生成 APK 时注入对接信息」的承接点：
 *   打包流程把后台地址/appid/appkey/应用名写进 assets/admin_defaults.json，
 *   defaultsEndpoint()/defaultsAppid() 在首次运行读取，实现"信息直接注入 apk"。
 * =============================================================================
 */
object BackConfig {

    private var cached: JsonObject? = null
    private var defaultsLoaded = false
    private var defEndpoint = ""
    private var defAppid = 0
    private var defAppkey = ""
    private var defName = ""

    /** 每次同步后调用，丢弃缓存。 */
    @JvmStatic
    fun invalidate() { cached = null }

    private fun msg(): JsonObject {
        cached?.let { return it }
        val raw = KV.get(AdminConfigClient.KEY_INI_MSG, "")
        val obj = if (raw.isEmpty()) JsonObject() else try {
            JsonParser.parseString(raw).asJsonObject
        } catch (e: Throwable) { JsonObject() }
        cached = obj
        return obj
    }

    // ------------------------------------------------------------ 通用读取
    @JvmStatic fun has(key: String): Boolean = msg().has(key) && !msg().get(key).isJsonNull

    @JvmStatic fun str(key: String, def: String = ""): String {
        if (!msg().has(key)) return def
        val v = msg().get(key) ?: return def
        if (v.isJsonNull) return def
        return try { v.asString } catch (e: Throwable) { def }
    }

    @JvmStatic fun int(key: String, def: Int = 0): Int =
        str(key).trim().toIntOrNull() ?: def

    @JvmStatic fun float(key: String, def: Float = 0f): Float =
        str(key).trim().toFloatOrNull() ?: def

    /** 兼容 y/1/true/on 与 n/0/false/off。 */
    @JvmStatic fun bool(key: String, def: Boolean = false): Boolean {
        val s = str(key).trim().lowercase()
        if (s.isEmpty()) return def
        return s == "y" || s == "1" || s == "true" || s == "on" || s == "yes"
    }

    @JvmStatic fun arr(key: String): JsonArray {
        if (!msg().has(key)) return JsonArray()
        val v = msg().get(key)
        return if (v != null && v.isJsonArray) v.asJsonArray else JsonArray()
    }

    @JvmStatic fun rawJson(): String = msg().toString()

    // ------------------------------------------------------------ 应用身份 / 运营
    // 注入值需先 loadDefaults() 才会填充，否则 defName/defAppkey 永远为空
    @JvmStatic fun appName(): String { loadDefaults(); return if (defName.isNotEmpty()) defName else "AVBox" }
    @JvmStatic fun appkey(): String { loadDefaults(); return str("appkey").ifEmpty { defAppkey } }
    @JvmStatic fun modePaid(): Boolean = str("mode", "y") == "y"       // 收费/免费运营模式
    @JvmStatic fun appEnabled(): Boolean = str("ui_state", "y") != "n"  // 应用总开关
    @JvmStatic fun appCloseNotice(): String = str("notice")             // 应用关闭通知

    // ------------------------------------------------------------ 线路 / 直播（后台全控）
    @JvmStatic fun primaryUrl(): String = KV.get(AdminConfigClient.KEY_PRIMARY, "")
    @JvmStatic fun backupUrl(): String = KV.get(AdminConfigClient.KEY_BACKUP, "")
    @JvmStatic fun depotUrl(): String = KV.get(AdminConfigClient.KEY_DEPOT, "")
    @JvmStatic fun liveEnabled(): Boolean = str("ui_state_live", "n") == "y"
    @JvmStatic fun livePassword(): String = str("livePass")             // 站点通用密码 key|iv
    @JvmStatic fun liveUrl(): String = str("liveUrl")
    @JvmStatic fun interfaceEncrypt(): Boolean = str("ui_state_jkjxkg", "n") == "y"
    @JvmStatic fun depotEncrypt(): Boolean = str("ui_state_dcjm", "n") == "y"
    @JvmStatic fun liveVipOnly(): Boolean = str("ui_state_livevip", "n") == "y"

    // ------------------------------------------------------------ 启动广告 / 轮播
    @JvmStatic fun startAdBj(): String = str("ui_startad_bj")            // 全局背景图 TV
    @JvmStatic fun startAdTv(): String = str("ui_startad")                // 启动第二屏 TV
    @JvmStatic fun startAdMobile(): String = str("ui_startad_mobile")     // 启动第二屏 mobile
    @JvmStatic fun startAdSeconds(): Int = int("ui_startad_time", 5)
    @JvmStatic fun slideInterval(): Int = int("ui_startad_hdptime", 5)
    @JvmStatic fun slideEnabled(): Boolean = int("ad_slide", 1) != 0
    @JvmStatic fun slideVolume(): Float = float("ad_slide_soundkg", 0.5f)
    @JvmStatic fun appBanner(): String = str("ui_app_banner")            // 播放页 logo 地址
    /** 播放页 logo 位置：格式「竖屏位置|横屏位置」，见 PlayerCornerLogo.bannerAlignment()。 */
    @JvmStatic fun bannerPos(): String = str("ui_app_banner_pos")
    @JvmStatic fun appLogo(): String = str("ui_logo")                     // 关于页右上角图片
    @JvmStatic fun payBackg(): String = str("ui_paybackg")                // 解析前背景

    // ------------------------------------------------------------ 试看 / 播放
    @JvmStatic fun freeTime(): Int = int("free_time", 360)                // 非会员试看秒数
    @JvmStatic fun freeTimeTip(): Int = int("free_time_tip", 60)
    @JvmStatic fun jumpPayOnEnd(): Boolean = bool("isToPay", false)       // 试看结束跳转
    @JvmStatic fun playTips(): String = str("play_tips")                  // 播放提示(5s 消失)

    // ------------------------------------------------------------ 版本更新（TV / mobile）
    @JvmStatic fun versionTv(): String = str("app_bb", "1.0.0")
    @JvmStatic fun updateUrlTv(): String = str("app_nurl")
    @JvmStatic fun updateNoteTv(): String = str("app_nshow")
    @JvmStatic fun versionMobile(): String = str("app_bb_mobile", "1.0")
    @JvmStatic fun updateUrlMobile(): String = str("app_nurl_mobile")
    @JvmStatic fun updateNoteMobile(): String = str("app_nshow_mobile")
    @JvmStatic fun hasUpdate(): Boolean = updateUrlTv().isNotEmpty() || updateUrlMobile().isNotEmpty()

    // ------------------------------------------------------------ 公告 / 通知
    @JvmStatic fun noticeMode(): Int = int("isNoticeShow", 1)             // 1=多条垂直轮播
    @JvmStatic fun noticeList(): JsonArray = arr("notice")
    /**
     * 首页公告跑马灯显示秒数，后台「最新公告显示方式」下方自定义。
     * 空 / 非法值 / 负数一律回落 10 秒；0 = 常驻不自动关闭；上限 3600 秒防止误填。
     */
    @JvmStatic fun noticeMarqueeSeconds(): Int {
        val v = int("ui_app_notice_marquee_time", 10)
        return when {
            v == 0 -> 0
            v < 0 -> 10
            else -> v.coerceAtMost(3600)
        }
    }

    // ------------------------------------------------------------ 客服 / 关于 / 活动
    @JvmStatic fun kefuTv(): String = str("ui_kefu")
    @JvmStatic fun kefuMobile(): String = str("ui_kefu_mobile")
    @JvmStatic fun kefu2(): String = str("ui_kefu2")
    @JvmStatic fun groupTv(): String = str("ui_group")
    @JvmStatic fun groupMobile(): String = str("ui_group_mobile")
    @JvmStatic fun activityUrl(): String = str("app_huodong")
    @JvmStatic fun about(): String = str("app_about")
    @JvmStatic fun kamiUrl(): String = str("kami_url")                    // 发卡平台地址

    // ------------------------------------------------------------ 个人中心图片位
    @JvmStatic fun buttonBg(i: Int): String = str(if (i == 1) "ui_button3backg" else "ui_button3backg$i")
    @JvmStatic fun buttonAd(i: Int): String = str(if (i == 1) "ui_buttonadimg" else "ui_buttonadimg$i")

    // ------------------------------------------------------------ VIP 多仓 / 直播鉴权
    @JvmStatic fun vipDepot(): String = str("ui_vipdc")
    @JvmStatic fun vipDepotName(): String = str("ui_vipdc_zdmc")
    @JvmStatic fun vipDepotAccount(): String = str("ui_vipdc_zdzh")
    @JvmStatic fun vipDepotPass(): String = str("ui_vipdc_zdzhpass")
    @JvmStatic fun vipLive(): String = str("ui_vipzb")
    @JvmStatic fun vipLivePass(): String = str("ui_vipzb_zdzhpass")

    // ------------------------------------------------------------ 屏蔽 / 过滤
    @JvmStatic fun removeSc(): String = str("ui_removersc")               // 屏蔽广告
    @JvmStatic fun removeParses(): String = str("ui_remove_parses")       // 屏蔽解析
    @JvmStatic fun removeClass(): String = str("ui_remove_class")         // 屏蔽分类
    @JvmStatic fun removeAdjx(): String = str("ui_remove_adjx")           // 禁用播放
    @JvmStatic fun parseNameMap(): String = str("ui_parse_name")          // 播放器名称替换

    // ------------------------------------------------------------ 登录 / 账号体系
    @JvmStatic fun logonWay(): Int = int("logon_way", 0)                  // 登录方式
    @JvmStatic fun smtpEnabled(): Boolean = str("smtp_state", "n") == "y"

    // ------------------------------------------------------------ 业务数组（ini 内联）
    @JvmStatic fun homeAds(): JsonArray = arr("home_ad")
    @JvmStatic fun analysis(): JsonArray = arr("analysis")
    @JvmStatic fun sites(): JsonArray = arr("site")
    @JvmStatic fun levels(): JsonArray = arr("level")
    @JvmStatic fun storeHouse(): JsonArray = arr("storeHouse")
    @JvmStatic fun zblist(): JsonArray = arr("zblist")

    // ------------------------------------------------------------ 分片加密通道默认值
    /**
     * secv2：默认对接值全部来自 SecureConfig 的运行时解密结果（只驻留内存）。
     * 明文注入文件 assets/admin_defaults.json 已清空，不再作为数据源。
     */
    @Synchronized
    @JvmStatic
    private fun loadDefaults() {
        // secv2：不再读取 assets/admin_defaults.json（已清空敏感字段）。
        // 所有对接信息只来自 SecureConfig 的内存解密结果，永不落盘。
        defEndpoint = SecureConfig.str("ep_http")
        defAppkey = SecureConfig.str("appkey")
        defAppid = SecureConfig.appid()
        defName = "AVBox"
        defaultsLoaded = SecureConfig.ready()
    }

    @JvmStatic fun defaultsEndpoint(): String { loadDefaults(); return defEndpoint }
    @JvmStatic fun defaultsAppkey(): String { loadDefaults(); return defAppkey }
    @JvmStatic fun defaultsAppName(): String { loadDefaults(); return defName }
    @JvmStatic fun defaultsAppid(): Int { loadDefaults(); return defAppid }
    @JvmStatic fun hasInjectedDefaults(): Boolean { loadDefaults(); return defEndpoint.isNotEmpty() }
}
