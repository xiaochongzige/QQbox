package com.github.avbox.osc.ui.page

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.avbox.osc.R
import com.github.avbox.osc.api.AdminBootstrap
import com.github.avbox.osc.api.BackConfig
import com.github.avbox.osc.api.BackendUser
import com.github.avbox.osc.api.RepoAccess
import com.github.avbox.osc.api.UserSession
import com.github.avbox.osc.ui.LoginActivity
import com.github.avbox.osc.ui.RepoActivity
import com.github.avbox.osc.ui.ThemeSettingsActivity
import com.github.avbox.osc.ui.components.AVBoxAlertDialog
import com.github.avbox.osc.ui.components.AppTopBarScaffold
import com.github.avbox.osc.ui.components.SettingsCard
import com.github.avbox.osc.ui.components.SettingsCardPosition
import com.github.avbox.osc.ui.components.SettingsGroup
import com.github.avbox.osc.ui.components.SettingsRow
import com.github.avbox.osc.ui.components.TopBarActionBox
import com.google.gson.JsonArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「我的」页 —— 与其他 tab 页保持同一套组件与主题：
 *   AppTopBarScaffold + SettingsGroup / SettingsCard / SettingsRow + MaterialTheme.colorScheme。
 * 不使用硬编码品牌色、渐变或自定义圆角卡片；配色随系统主题。
 *
 * 与后台「用户管理」的对接点（保持不变）：
 *   登录/注册/退出     LoginActivity + UserSession(user_logon / user_reg)
 *   我的积分 / VIP     UserSession(get_info) -> fen / vip
 *   去兑换 / 积分中心   card(卡密) + get_fenAll / get_fen(积分商品) + clock(签到)
 *   设备码图标          markcode（后台登录/注册校验用）
 *   消息图标           notice(公告)
 *   意见反馈/官方群/官网 ui_kefu / ui_group / app_huodong / kami_url
 *   线路权限           RepoAccess 的 VIP 线路 / 指定账号线路 / 解锁密码（后台配置门控）
 *
 * 观看历史复用「记录」tab；设置由 MineHost 在本 tab 内原地切换（底部已无设置 tab）。
 */
@Composable
fun MineHost(
    contentPadding: PaddingValues,
    onOpenRecords: () -> Unit,
) {
    // rememberSaveable：旋转 / 页面回收后仍保留「是否进入设置」，避免设置页被还原成用户中心。
    var showSettings by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showSettings) { showSettings = false }
    if (showSettings) {
        SettingsPage(
            contentPadding = contentPadding,
            onBack = { showSettings = false },
        )
    } else {
        UserCenterPage(
            contentPadding = contentPadding,
            onOpenSettings = { showSettings = true },
            onOpenRecords = onOpenRecords,
        )
    }
}

@Composable
fun UserCenterPage(
    contentPadding: PaddingValues,
    onOpenSettings: () -> Unit,
    onOpenRecords: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profile by UserSession.state.collectAsState()

    val navStart = contentPadding.calculateStartPadding(LocalLayoutDirection.current)
    val navBottom = contentPadding.calculateBottomPadding()

    var showPoints by remember { mutableStateOf(false) }
    var showProfile by remember { mutableStateOf(false) }
    var showNotice by remember { mutableStateOf(false) }
    // isNoticeShow=1 时按条垂直轮播，其他值为原始跑马灯，故保留列表而非拼接文本
    var noticeItems by remember { mutableStateOf(emptyList<String>()) }
    var showDevice by remember { mutableStateOf(false) }
    var showPermission by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    // 关于弹层用真实版本名；与设置页同源，去掉顶部信息卡后版本信息仍可在「关于」查看。
    val versionName = remember { com.github.avbox.osc.util.DefaultConfig.appVersionName(context) ?: "" }
    val deviceCode = remember { UserSession.deviceCode(context) }

    // 进入页面 / 登录后拉一次最新积分与会员状态
    LaunchedEffect(profile.token) {
        if (profile.loggedIn) withContext(Dispatchers.IO) { UserSession.refresh() }
    }

    // 后台四字段（「多个用|分开」）改动后不重启也要即时生效：
    // 每次 ON_RESUME（进页面、切回 tab、从仓库页返回）都重拉 act=ini，
    // 用 permEpoch 驱动权限入口与摘要重算；LaunchedEffect(Unit) 只在首次进入触发，不够。
    var permEpoch by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        scope.launch {
            withContext(Dispatchers.IO) { AdminBootstrap.syncNow() }
            permEpoch++
        }
    }

    AppTopBarScaffold(
        topBarStartInset = navStart,
        titleContent = {
            Text(
                text = stringResource(R.string.tab_mine),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        actions = {
            // 设备码 / 消息公告 / 设置，与其他页面顶栏动作同一组件
            TopBarActionBox(
                R.drawable.ic_settings_api,
                "设备码",
                onClick = { showDevice = true },
            )
            TopBarActionBox(
                R.drawable.ic_settings_github,
                "消息公告",
                onClick = {
                    scope.launch {
                        noticeItems = withContext(Dispatchers.IO) {
                            val r = BackendUser.notice()
                            val fromApi = if (r != null && r.ok) noticeLines(r.arr()) else emptyList()
                            // 后台 ini 内联的 notice[] 作为离线/空响应回退
                            val fromIni = noticeLines(BackConfig.noticeList())
                            when {
                                fromApi.isNotEmpty() -> fromApi
                                fromIni.isNotEmpty() -> fromIni
                                r == null -> listOf("无法连接服务器")
                                else -> listOf(r.msgText.ifEmpty { "暂无公告（${r.code}）" })
                            }
                        }
                        showNotice = true
                    }
                },
            )
            TopBarActionBox(
                R.drawable.ic_settings_preference,
                stringResource(R.string.tab_settings),
                onClick = onOpenSettings,
            )
        },
    ) { topPad, _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(start = navStart, bottom = 8.dp + navBottom),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Spacer(Modifier.height(topPad - 20.dp))

            // 登录 / 注册卡置顶：截图红框模块移到页面最上方。
            UserHeaderCard(
                loggedIn = profile.loggedIn,
                displayName = profile.displayName,
                summary = if (profile.loggedIn)
                    "${UserSession.vipLabel()} · 积分 ${profile.fen.ifEmpty { "0" }}"
                else "登录后享受更多内容",
                onClick = {
                    if (profile.loggedIn) showProfile = true else LoginActivity.start(context)
                },
            )

            // 仓库项从设置页迁入：用户卡下方独立卡片（对应迁移前设置页的入口）。
            SettingsGroup(title = null) {
                SettingsCard(SettingsCardPosition.SINGLE) {
                    SettingsRow(
                        title = stringResource(R.string.settings_repo),
                        subtitle = stringResource(R.string.settings_repo_subtitle),
                        iconRes = R.drawable.ic_config_vod,
                        onClick = { RepoActivity.start(context) },
                    )
                }
            }

            // 设置下移，与其余功能项合并为一个连续组：
            // 组内由 SettingsGroup 的 spacedBy(2.dp) 连成一片，不再有 28dp 分块间隔。
            // 圆角按 FIRST / MIDDLE / LAST 分配：上下端大圆角、中间小圆角。
            val permissionEnabled = remember(permEpoch) { RepoAccess.isEnabled() }
            SettingsGroup(title = null) {
                // 设置（原独立顶部入口，下移为连续组第一行）
                SettingsCard(SettingsCardPosition.FIRST) {
                    SettingsRow(
                        title = stringResource(R.string.tab_settings),
                        subtitle = "播放、解码、仓库与外观设置",
                        iconRes = R.drawable.ic_settings_preference,
                        onClick = onOpenSettings,
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsRow(
                        title = "我的积分",
                        subtitle = if (profile.loggedIn) profile.fen.ifEmpty { "0" } else "登录后查看",
                        iconRes = R.drawable.ic_settings_start,
                        onClick = { showPoints = true },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsRow(
                        title = "观看历史",
                        subtitle = "查看最近播放与收藏记录",
                        iconRes = R.drawable.ic_settings_history,
                        onClick = onOpenRecords,
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsRow(
                        title = "分享好友",
                        subtitle = "把应用分享给好友",
                        iconRes = R.drawable.ic_settings_github,
                        onClick = {
                            val text = "${BackConfig.appName()} · ${BackConfig.kamiUrl().ifEmpty { BackConfig.defaultsEndpoint() }}"
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            try {
                                context.startActivity(Intent.createChooser(send, "分享给好友"))
                            } catch (e: Throwable) {
                                Toast.makeText(context, "没有可用的分享应用", Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsRow(
                        title = "意见反馈",
                        subtitle = "联系客服",
                        iconRes = R.drawable.ic_settings_about,
                        onClick = { openUrl(context, BackConfig.kefuMobile().ifEmpty { BackConfig.kefuTv() }, "后台未配置客服地址") },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsRow(
                        title = "主题中心",
                        subtitle = "外观与主题设置",
                        iconRes = R.drawable.ic_settings_theme,
                        onClick = { ThemeSettingsActivity.start(context) },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsRow(
                        title = "积分中心",
                        subtitle = "卡密兑换 · 每日签到 · 积分兑换",
                        iconRes = R.drawable.ic_settings_start,
                        onClick = { showPoints = true },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsRow(
                        title = "官方群",
                        subtitle = "加入官方交流群",
                        iconRes = R.drawable.ic_settings_doh,
                        onClick = { openUrl(context, BackConfig.groupMobile().ifEmpty { BackConfig.groupTv() }, "后台未配置官方群") },
                    )
                }
                // 官网：下方还有「线路权限 / 关于 / GitHub」，固定为 MIDDLE。
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsRow(
                        title = "官网",
                        subtitle = "访问官方站点",
                        iconRes = R.drawable.ic_settings_api,
                        onClick = {
                            openUrl(
                                context,
                                BackConfig.activityUrl().ifEmpty { BackConfig.kamiUrl().ifEmpty { BackConfig.defaultsEndpoint() } },
                                "后台未配置官网地址",
                            )
                        },
                    )
                }
                // 线路权限：后台未配置 VIP / 指定账号线路名时整行不参与组合（前端完全不显示）
                if (permissionEnabled) {
                    SettingsCard(SettingsCardPosition.MIDDLE) {
                        SettingsRow(
                            title = "线路权限",
                            subtitle = remember(permEpoch, profile.token) { permissionSummary() },
                            iconRes = R.drawable.icon_lock,
                            onClick = { showPermission = true },
                        )
                    }
                }
                // 关于 / 访问 GitHub：从设置页迁入，作为「我的」菜单最下方两项。
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsRow(
                        title = stringResource(R.string.settings_about),
                        subtitle = stringResource(R.string.settings_about_subtitle),
                        iconRes = R.drawable.ic_settings_about,
                        onClick = { showAbout = true },
                    )
                }
                SettingsCard(SettingsCardPosition.LAST) {
                    SettingsRow(
                        title = stringResource(R.string.settings_github),
                        subtitle = stringResource(R.string.settings_github_subtitle),
                        iconRes = R.drawable.ic_settings_github,
                        onClick = { openUrl(context, GITHUB_REPO_URL, "后台未配置仓库地址") },
                    )
                }
            }
        }
    }

    // ---------------- 对话框（统一 AVBoxAlertDialog） ----------------
    if (showPoints) {
        PointsDialog(onDismiss = { showPoints = false })
    }
    if (showProfile) {
        AVBoxAlertDialog(
            onDismissRequest = { showProfile = false },
            title = { Text(profile.displayName) },
            text = {
                Column {
                    Text("账号：${profile.user}")
                    Text("会员状态：${UserSession.vipLabel()}")
                    Text("积分：${profile.fen.ifEmpty { "0" }}")
                    if (profile.email.isNotEmpty()) Text("邮箱：${profile.email}")
                    if (profile.phone.isNotEmpty()) Text("手机：${profile.phone}")
                }
            },
            confirmButton = { TextButton(onClick = { showProfile = false }) { Text("关闭") } },
            dismissButton = {
                TextButton(onClick = {
                    UserSession.logout()
                    showProfile = false
                    Toast.makeText(context, "已退出登录", Toast.LENGTH_SHORT).show()
                }) { Text("退出登录") }
            },
        )
    }
    if (showNotice) {
        NoticeDisplayDialog(items = noticeItems, onDismiss = { showNotice = false })
    }
    if (showDevice) {
        AVBoxAlertDialog(
            onDismissRequest = { showDevice = false },
            title = { Text("设备码") },
            text = { Text("后台登录 / 注册校验使用的机器码：\n\n$deviceCode\n\n注册后可到后台「用户管理」绑定该设备。") },
            confirmButton = { TextButton(onClick = { showDevice = false }) { Text("关闭") } },
        )
    }
    // 只读规则说明：密码校验发生在「仓库」页点击线路时，个人中心不再提供解锁入口
    if (showPermission && RepoAccess.isEnabled()) {
        LinePermissionDialog(onDismiss = { showPermission = false })
    }
    if (showAbout) {
        AboutSheet(versionName = versionName, onDismiss = { showAbout = false })
    }
}

/** 用户头部卡：与 SettingsPage.AppInfoHeaderCard 同款 primaryContainer + Cookie 徽章 + 主题色文字。 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UserHeaderCard(
    loggedIn: Boolean,
    displayName: String,
    summary: String,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val contentColor = scheme.onPrimaryContainer
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(32.dp))
            .background(scheme.primaryContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(MaterialShapes.Cookie12Sided.toShape())
                .background(scheme.surfaceBright),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_launcher_foreground), null,
                tint = contentColor,
                modifier = Modifier.size(56.dp),
            )
        }
        Spacer(Modifier.width(20.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (loggedIn) displayName else "登录 / 注册",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = contentColor,
            )
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor.copy(alpha = 0.75f),
            )
        }
    }
}

/** 四字段权限的可读摘要：只展示后台实际填了值的字段，未配置的通路不出现。 */
private fun permissionSummary(): String {
    val vip = RepoAccess.vipNames().size
    val restricted = RepoAccess.restrictedNames().size
    val accounts = RepoAccess.allowedAccounts().size
    val parts = mutableListOf<String>()
    if (vip > 0) parts.add("VIP线路 $vip")
    if (restricted > 0) parts.add("指定账号线路 $restricted")
    if (accounts > 0) parts.add("白名单 $accounts")
    if (RepoAccess.passwordConfigured()) parts.add("点击密码校验")
    return when {
        !RepoAccess.isEnabled() -> "后台未配置受限线路，当前全部可见"
        !UserSession.isLoggedIn() -> "登录后可查看 " + parts.joinToString(" / ")
        else -> parts.joinToString(" · ")
    }
}

/** 积分中心：卡密兑换 + 签到 + 积分商品兑换（全部走真实后台）。 */
@Composable
private fun PointsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profile by UserSession.state.collectAsState()
    var kami by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var goods by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }

    LaunchedEffect(Unit) {
        // 后台 get_fenAll 返回结构不可控：字段可能是数字、对象、数组或 null。
        // 裸 asString 对非 primitive 会抛 IllegalStateException，协程未捕获异常直接闪退。
        // 这里全程 runCatching + 安全取值，任何异常都降级为空商品列表。
        withContext(Dispatchers.IO) {
            runCatching {
                UserSession.refresh()
                val arr = BackendUser.fenAll()?.arr()
                goods = if (arr != null) arr.mapNotNull { e ->
                    if (!e.isJsonObject) return@mapNotNull null
                    val o = e.asJsonObject
                    val id = jsonStr(o, "id") ?: return@mapNotNull null
                    val name = listOf("name", "title").firstNotNullOfOrNull { k -> jsonStr(o, k) }
                        ?: "积分事件"
                    val fen = jsonStr(o, "fen_num").orEmpty()
                    Pair(id, "$name（$fen 积分）")
                } else emptyList()
            }.onFailure { goods = emptyList() }
        }
    }

    fun run(label: String, block: () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            result = withContext(Dispatchers.IO) {
                runCatching { "$label：${block()}" }.getOrElse { "$label：请求失败，请稍后重试" }
            }
            busy = false
        }
    }

    AVBoxAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("积分中心") },
        text = {
            // 外层 AVBoxAlertDialog 已带可滚动容器；内层再套 verticalScroll 会形成
            // 嵌套滚动，OutlinedTextField 在无限高度约束下测量会崩溃，这里改普通 Column。
            Column {
                Text("当前积分：${profile.fen.ifEmpty { "0" }} · ${UserSession.vipLabel()}")
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = kami,
                    onValueChange = { kami = it },
                    placeholder = { Text("输入卡密") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { run("卡密兑换") { UserSession.redeemCard(kami) } },
                        enabled = !busy && kami.isNotBlank(),
                    ) { Text("卡密兑换") }
                    Button(
                        onClick = { run("签到") { UserSession.clock() } },
                        enabled = !busy,
                    ) { Text("每日签到") }
                }
                if (goods.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text("积分兑换", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                    goods.forEach { (id, label) ->
                        TextButton(onClick = { run("兑换") { UserSession.exchangeFen(id) } }) {
                            Text(label)
                        }
                    }
                }
                if (result.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(result, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/** 线路权限只读说明：四字段语义与「点击线路时校验密码」的现行规则。 */
@Composable
private fun LinePermissionDialog(onDismiss: () -> Unit) {
    AVBoxAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("线路权限") },
        text = {
            Column {
                Text(
                    "VIP 线路仅会员账号可见；指定账号线路仅后台白名单账号登录时显示，未命中则使用后台其它规则下发的线路。" +
                        "密码不控制线路显示：点击指定账号线路时，后台配置了密码才弹出输入框，密码为空点击直接应用。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    permissionSummary(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/** 安全读取 JSON 字符串字段：非 primitive / JsonNull 一律返回 null，避免 asString 抛异常。 */
/** 把后台 notice[]（act=notice 或 ini 内联）统一抽成文本列表，供轮播 / 跑马灯消费。 */
private fun noticeLines(arr: JsonArray?): List<String> {
    if (arr == null || arr.size() == 0) return emptyList()
    return arr.mapNotNull { e ->
        val s = if (e.isJsonObject) {
            val o = e.asJsonObject
            listOf("title", "name", "msg", "content", "text")
                .firstNotNullOfOrNull { k -> jsonStr(o, k) }
                ?: e.toString()
        } else {
            runCatching { e.asString }.getOrNull() ?: e.toString()
        }
        s.trim().takeIf { it.isNotEmpty() }
    }
}

/**
 * 后台「最新公告显示方式」isNoticeShow：
 *   1        -> 多条消息垂直轮播（按 ui_startad_hdptime 轮播间隔切换，显示 当前/总数）
 *   其他数字 -> 原始跑马灯（单行水平滚动）
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoticeDisplayDialog(items: List<String>, onDismiss: () -> Unit) {
    val mode = BackConfig.noticeMode()
    val interval = BackConfig.slideInterval().coerceIn(1, 60)
    var idx by remember { mutableIntStateOf(0) }
    if (mode == 1 && items.size > 1) {
        LaunchedEffect(items, interval) {
            while (true) {
                delay(interval * 1000L)
                idx = (idx + 1) % items.size
            }
        }
    }
    AVBoxAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("消息公告") },
        text = {
            if (mode == 1) {
                Column {
                    Text(items.getOrElse(idx) { "" })
                    if (items.size > 1) {
                        Text(
                            "${idx + 1} / ${items.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            } else {
                Text(
                    items.joinToString("   ·   "),
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } },
    )
}

private fun jsonStr(o: com.google.gson.JsonObject, key: String): String? {
    if (!o.has(key)) return null
    val e = o.get(key) ?: return null
    if (e.isJsonNull || !e.isJsonPrimitive) return null
    return runCatching { e.asString }.getOrNull()
}

private fun openUrl(context: android.content.Context, url: String, emptyTip: String) {
    if (url.isEmpty()) {
        Toast.makeText(context, emptyTip, Toast.LENGTH_SHORT).show()
        return
    }
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: Throwable) {
        Toast.makeText(context, "没有可打开该链接的应用", Toast.LENGTH_SHORT).show()
    }
}
