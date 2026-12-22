@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.github.avbox.osc.ui.page

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.github.avbox.osc.R
import com.github.avbox.osc.api.AdminBootstrap
import com.github.avbox.osc.api.AdminConfigClient
import com.github.avbox.osc.api.BackConfig
import com.github.avbox.osc.ui.components.AVBoxAlertDialog
import com.github.avbox.osc.ui.components.AppTopBarScaffold
import com.github.avbox.osc.ui.components.SettingsCard
import com.github.avbox.osc.ui.components.SettingsCardPosition
import com.github.avbox.osc.ui.components.SettingsGroup
import com.github.avbox.osc.ui.components.SettingsRow
import com.github.avbox.osc.ui.components.SettingsSwitchRow
import com.github.avbox.osc.ui.components.TopBarActionBox

/**
 * =============================================================================
 * 「后台托管」配置视图（连接参数由分片加密通道提供）
 * -----------------------------------------------------------------------------
 * 用户要求：去掉 App 里点播/直播的手动管理选项，所有点播/直播线路全部由后台控制。
 * 因此本页不再渲染 Vod/Tmdb/Live 分段与订阅增删/切换，改为：
 *   1. 只读展示后台下发的线路（app_json / app_jsonb / app_jsonc）
 *   2. 把「应用管理-编辑」页 91 字段按功能分组实时回显（后台改 -> 同步 -> 前端可见）
 *   3. 提供「立即同步」「更换后台地址」两个操作
 *   4. 提供「临时关闭后台托管」开关，便于后台不可达时回退到本地线路（工程兜底）
 *
 * 数据来源：BackConfig（act=ini 解密后缓存的 ini.msg）。
 * 依赖：全部为项目已有组件，无新增资源/依赖。
 * =============================================================================
 */
@Composable
fun BackendManagedScreen(
    vm: ConfigManageViewModel,
    onNavigateBack: () -> Unit,
) {
    val context = LocalContext.current
    val toastEvent by vm.toastEvent.collectAsState()
    var adminDialogOpen by remember { mutableStateOf(false) }
    var adminEndpointText by remember {
        mutableStateOf(vm.adminEndpoint().ifEmpty { AdminConfigClient.DEFAULT_ENDPOINT })
    }
    // 每次同步后 lastSync 变化，触发字段重读（BackConfig 缓存由 AdminBootstrap 失效）
    val lastSync = vm.adminLastSync()

    LaunchedEffect(toastEvent) {
        toastEvent?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.clearToast()
        }
    }

    if (adminDialogOpen) {
        AVBoxAlertDialog(
            onDismissRequest = { adminDialogOpen = false },
            title = { Text("更换后台地址") },
            text = {
                Column {
                    Text("后台基址（易如意网络验证系统）", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = adminEndpointText,
                        onValueChange = { adminEndpointText = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "AppID: ${vm.adminAppid()}  ·  上次同步: $lastSync",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    adminDialogOpen = false
                    vm.applyAdmin(adminEndpointText.trim())
                }) { Text("保存并同步") }
            },
            dismissButton = {
                TextButton(onClick = { adminDialogOpen = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    AppTopBarScaffold(
        titleContent = {
            Text(
                text = "后台托管 · 线路管理",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        navigationIcon = {
            TopBarActionBox(
                R.drawable.ic_arrow_left,
                stringResource(R.string.common_back),
                onClick = onNavigateBack,
            )
        },
        actions = {
            TextButton(onClick = { vm.syncFromAdmin() }) {
                Text("立即同步", style = MaterialTheme.typography.labelLarge)
            }
        },
    ) { topPad, _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = topPad + 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // 顶部：托管状态 + 线路来源（后台全控，只读）
            SettingsGroup(title = "线路来源（后台统一下发）") {
                val rows = backendLineRows()
                rows.forEachIndexed { idx, (label, value) ->
                    SettingsCard(
                        position = cardPos(idx, rows.size),
                    ) {
                        SettingsRow(
                            title = label,
                            subtitle = value,
                            valueText = "",
                            onClick = {},
                        )
                    }
                }
            }

            // 「应用管理-编辑」页 91 字段分组回显
            backendFieldGroups().forEach { (group, rows) ->
                SettingsGroup(title = group) {
                    rows.forEachIndexed { idx, (label, value) ->
                        SettingsCard(position = cardPos(idx, rows.size)) {
                            SettingsRow(
                                title = label,
                                subtitle = value,
                                valueText = "",
                                onClick = {},
                            )
                        }
                    }
                }
            }

            // 操作：更换地址 + 兜底开关
            SettingsGroup(title = "对接操作") {
                SettingsCard(position = SettingsCardPosition.FIRST) {
                    SettingsRow(
                        title = "后台地址",
                        subtitle = AdminBootstrap.endpoint().ifEmpty { "未启用" },
                        iconRes = R.drawable.ic_settings_api,
                        onClick = { adminDialogOpen = true },
                    )
                }
                SettingsCard(position = SettingsCardPosition.MIDDLE) {
                    SettingsRow(
                        title = "上次同步",
                        subtitle = lastSync,
                        iconRes = R.drawable.ic_settings_start,
                        onClick = { vm.syncFromAdmin() },
                    )
                }
                SettingsCard(position = SettingsCardPosition.LAST) {
                    SettingsSwitchRow(
                        title = "后台托管",
                        subtitle = "关闭后临时使用本地线路（后台不可达时兜底）",
                        leadingIconRes = R.drawable.ic_settings_preference,
                        checked = AdminBootstrap.isBackendManaged(),
                        onCheckedChange = { on ->
                            AdminConfigClient.setEnabled(on)
                            if (on) vm.syncFromAdmin()
                        },
                    )
                }
            }
        }
    }
}

private fun cardPos(idx: Int, size: Int): SettingsCardPosition = when {
    size <= 1 -> SettingsCardPosition.SINGLE
    idx == 0 -> SettingsCardPosition.FIRST
    idx == size - 1 -> SettingsCardPosition.LAST
    else -> SettingsCardPosition.MIDDLE
}

private fun yn(b: Boolean) = if (b) "开启" else "关闭"
private fun show(s: String) = if (s.isEmpty()) "未配置" else s
private fun mask(s: String) = if (s.length <= 8) s else s.take(6) + "***" + s.takeLast(4)

/** 后台下发的线路（只读）。点播 sites[] / 直播 lives[] 均来自同一 app/api.json。 */
private fun backendLineRows(): List<Pair<String, String>> = listOf(
    "应用" to "${BackConfig.appName()}（AppID ${AdminConfigClient.appid()}）",
    "点播+直播主接口" to show(BackConfig.primaryUrl()),
    "备用接口" to show(BackConfig.backupUrl()),
    "多仓接口" to show(BackConfig.depotUrl()),
    "直播功能" to yn(BackConfig.liveEnabled()),
    "接口加密" to yn(BackConfig.interfaceEncrypt()),
)

/** 把「应用管理-编辑」页 91 字段按功能分组回显——后端有、前端原本没有的功能在此可见。 */
private fun backendFieldGroups(): List<Pair<String, List<Pair<String, String>>>> = listOf(
    "应用身份 / 运营" to listOf(
        "应用名称" to show(BackConfig.appName()),
        "AppKey" to mask(BackConfig.appkey()),
        "APPID/APPKEY 校验" to show(com.github.avbox.osc.api.IdentityGuard.stateText()),
        "应用版本(TV)" to show(BackConfig.versionTv()),
        "应用版本(手机)" to show(BackConfig.versionMobile()),
        "运营模式" to if (BackConfig.modePaid()) "收费" else "免费",
        "应用总开关" to yn(BackConfig.appEnabled()),
    ),
    "启动广告 / UI" to listOf(
        "全局背景图" to show(BackConfig.startAdBj()),
        "启动广告(TV)" to show(BackConfig.startAdTv()),
        "启动广告(手机)" to show(BackConfig.startAdMobile()),
        "广告显示秒数" to "${BackConfig.startAdSeconds()}s",
        "轮播间隔" to "${BackConfig.slideInterval()}s",
        "轮播开关" to yn(BackConfig.slideEnabled()),
        "轮播音量" to BackConfig.slideVolume().toString(),
        "播放页 Logo" to show(BackConfig.appBanner()),
    ),
    "试看 / 播放" to listOf(
        "免费试看" to "${BackConfig.freeTime()}s",
        "试看提示关闭" to "${BackConfig.freeTimeTip()}s",
        "试看结束跳支付" to yn(BackConfig.jumpPayOnEnd()),
        "播放提示" to show(BackConfig.playTips()),
    ),
    "版本更新" to listOf(
        "TV 更新地址" to show(BackConfig.updateUrlTv()),
        "TV 更新内容" to show(BackConfig.updateNoteTv()),
        "手机更新地址" to show(BackConfig.updateUrlMobile()),
        "手机更新内容" to show(BackConfig.updateNoteMobile()),
    ),
    "客服 / 公告 / 关于" to listOf(
        "公告显示方式" to if (BackConfig.noticeMode() == 1) "多条垂直轮播" else "原始跑马灯",
        "客服(TV)" to show(BackConfig.kefuTv()),
        "客服(手机)" to show(BackConfig.kefuMobile()),
        "官方群" to show(BackConfig.groupMobile()),
        "活动地址" to show(BackConfig.activityUrl()),
        "发卡平台" to show(BackConfig.kamiUrl()),
        "关于内容" to show(BackConfig.about()),
    ),
    "屏蔽 / 过滤" to listOf(
        "屏蔽广告" to show(BackConfig.removeSc()),
        "屏蔽解析" to show(BackConfig.removeParses()),
        "屏蔽分类" to show(BackConfig.removeClass()),
        "播放器名称替换" to show(BackConfig.parseNameMap()),
    ),
    "VIP 多仓 / 直播鉴权" to listOf(
        "多仓可见名单" to show(BackConfig.vipDepot()),
        "多仓指定账号" to show(BackConfig.vipDepotAccount()),
        "多仓鉴权密码" to show(BackConfig.vipDepotPass()),
        "直播可见名单" to show(BackConfig.vipLive()),
    ),
    "后台业务数据（ini 内联）" to listOf(
        "首页轮播" to "${BackConfig.homeAds().size()} 条",
        "公告" to "${BackConfig.noticeList().size()} 条",
        "站点" to "${BackConfig.sites().size()} 条",
        "等级" to "${BackConfig.levels().size()} 条",
        "多仓" to "${BackConfig.storeHouse().size()} 条",
        "直播源" to "${BackConfig.zblist().size()} 条",
        "解析" to "${BackConfig.analysis().size()} 条",
    ),
)
