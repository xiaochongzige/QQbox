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
import com.github.avbox.osc.api.AppUpdateChecker
import com.github.avbox.osc.api.BackConfig
import com.github.avbox.osc.api.BackendUser
import com.github.avbox.osc.api.NoticeCenter
import com.github.avbox.osc.api.UserSession
import com.github.avbox.osc.ui.LoginActivity
import com.github.avbox.osc.ui.RepoActivity
import com.github.avbox.osc.ui.components.AVBoxAlertDialog
import com.github.avbox.osc.ui.components.AppTopBarScaffold
import com.github.avbox.osc.ui.components.SettingsCard
import com.github.avbox.osc.ui.components.SettingsCardPosition
import com.github.avbox.osc.ui.components.SettingsGroup
import com.github.avbox.osc.ui.components.SettingsRow
import com.github.avbox.osc.ui.components.TopBarActionBox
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
 *   消息公告 / 角标    NoticeCenter（act=notice 的 content 字段 + 未读集 + 首页跑马灯）
 *   检查更新           AppUpdateChecker（xiaochongzige/QQbox Releases）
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
    var showAbout by remember { mutableStateOf(false) }
    var showOther by remember { mutableStateOf(false) }
    var showUpdate by remember { mutableStateOf(false) }
    var updateBusy by remember { mutableStateOf(false) }
    var updateResult by remember { mutableStateOf(AppUpdateChecker.Result()) }
    // 消息公告未读数由 NoticeCenter 统一维护，登录后 / 新公告到达时自动刷新
    val unread by NoticeCenter.unread.collectAsState()
    // 关于弹层用真实版本名；检查更新也用同一版本号与 GitHub Release tag 比较。
    val versionName = remember { com.github.avbox.osc.util.DefaultConfig.appVersionName(context) ?: "" }
    val deviceCode = remember { UserSession.deviceCode(context) }

    // 进入页面 / 登录后拉一次最新积分与会员状态
    LaunchedEffect(profile.token) {
        if (profile.loggedIn) withContext(Dispatchers.IO) { UserSession.refresh() }
    }

    // 每次 ON_RESUME（进页面、切回 tab、从仓库页返回）重拉 act=ini 与公告：
    // 后台四字段即时生效 + 未读角标 / 首页公告条用同一份最新数据。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        scope.launch {
            withContext(Dispatchers.IO) {
                AdminBootstrap.syncNow()
                NoticeCenter.sync()
            }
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
            // 顶部只保留设备码 / 消息公告（设置按钮已删除，入口在菜单第一行）
            TopBarActionBox(
                R.drawable.ic_settings_api,
                "设备码",
                onClick = { showDevice = true },
            )
            TopBarActionBox(
                R.drawable.ic_settings_github,
                "消息公告",
                badge = unread,
                onClick = {
                    scope.launch {
                        noticeItems = withContext(Dispatchers.IO) {
                            NoticeCenter.sync()
                            NoticeCenter.dialogItems()
                        }
                        // 打开即视为已读，未读角标清零
                        NoticeCenter.markAllRead()
                        showNotice = true
                    }
                },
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
            // 菜单整理后只保留 4 行：设置 / 积分中心 / 关于 / 其他选项。
            // 「线路权限」「我的积分」「主题中心」已删除，其余入口收进「其他选项」二级菜单。
            SettingsGroup(title = null) {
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
                        title = "积分中心",
                        subtitle = "卡密兑换 · 每日签到 · 积分兑换",
                        iconRes = R.drawable.ic_settings_start,
                        onClick = { showPoints = true },
                    )
                }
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
                        title = stringResource(R.string.other_options),
                        subtitle = stringResource(R.string.other_options_subtitle),
                        iconRes = R.drawable.ic_settings_github,
                        onClick = { showOther = true },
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
    if (showAbout) {
        AboutSheet(versionName = versionName, onDismiss = { showAbout = false })
    }
    if (showOther) {
        OtherOptionsDialog(
            onDismiss = { showOther = false },
            onOpenRecords = { showOther = false; onOpenRecords() },
            onShare = { shareApp(context) },
            onFeedback = {
                openUrl(context, BackConfig.kefuMobile().ifEmpty { BackConfig.kefuTv() }, "后台未配置客服地址")
            },
            onGroup = {
                openUrl(context, BackConfig.groupMobile().ifEmpty { BackConfig.groupTv() }, "后台未配置官方群")
            },
            onSite = {
                openUrl(
                    context,
                    BackConfig.activityUrl().ifEmpty { BackConfig.kamiUrl().ifEmpty { BackConfig.defaultsEndpoint() } },
                    "后台未配置官网地址",
                )
            },
            onCheckUpdate = {
                if (!updateBusy) {
                    updateBusy = true
                    scope.launch {
                        updateResult = withContext(Dispatchers.IO) {
                            AppUpdateChecker.check(versionName)
                        }
                        updateBusy = false
                        showUpdate = true
                    }
                }
            },
            checking = updateBusy,
        )
    }
    if (showUpdate) {
        UpdateResultDialog(
            result = updateResult,
            onDismiss = { showUpdate = false },
            onUpdateNow = {
                showUpdate = false
                openUrl(context, updateResult.url, "没有可打开该链接的应用")
            },
        )
    }
}

private fun shareApp(context: android.content.Context) {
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

/**
 * 「其他选项」二级菜单：观看历史 / 分享好友 / 意见反馈 / 官方群 / 官网 / 检查更新。
 * 点任意项先关弹层再执行动作，避免 Activity 启动后弹层残留在返回栈视觉上。
 */
@Composable
private fun OtherOptionsDialog(
    onDismiss: () -> Unit,
    onOpenRecords: () -> Unit,
    onShare: () -> Unit,
    onFeedback: () -> Unit,
    onGroup: () -> Unit,
    onSite: () -> Unit,
    onCheckUpdate: () -> Unit,
    checking: Boolean,
) {
    val rows = listOf(
        Triple("观看历史", "查看最近播放与收藏记录", onOpenRecords),
        Triple("分享好友", "把应用分享给好友", onShare),
        Triple("意见反馈", "联系客服", onFeedback),
        Triple("官方群", "加入官方交流群", onGroup),
        Triple("官网", "访问官方站点", onSite),
        Triple(stringResource(R.string.settings_check_update), stringResource(R.string.settings_check_update_subtitle), onCheckUpdate),
    )
    AVBoxAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.other_options)) },
        text = {
            Column {
                rows.forEach { (title, subtitle, action) ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onDismiss(); action() }
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                    ) {
                        Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (checking) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "正在检查更新…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

/** 检查结果：有新版本时给「立即更新 / 稍后更新」，否则只给关闭。 */
@Composable
private fun UpdateResultDialog(
    result: AppUpdateChecker.Result,
    onDismiss: () -> Unit,
    onUpdateNow: () -> Unit,
) {
    val available = result.state == AppUpdateChecker.State.AVAILABLE
    AVBoxAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_check_update)) },
        text = {
            Column {
                Text(result.message, style = MaterialTheme.typography.bodyMedium)
                if (available && result.version.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "新版本 ${result.version}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (available && result.notes.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        result.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = if (available) onUpdateNow else onDismiss) {
                Text(stringResource(if (available) R.string.update_immediately else R.string.common_confirm))
            }
        },
        dismissButton = if (available) {
            { TextButton(onClick = onDismiss) { Text(stringResource(R.string.update_later)) } }
        } else null,
    )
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
