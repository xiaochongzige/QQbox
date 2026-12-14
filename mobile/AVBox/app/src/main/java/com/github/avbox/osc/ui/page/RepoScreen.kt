@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.github.avbox.osc.ui.page

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.github.avbox.osc.R
import com.github.avbox.osc.api.RepoAccess
import com.github.avbox.osc.api.RepoConfig
import com.github.avbox.osc.api.UserSession
import com.github.avbox.osc.ui.LoginActivity
import com.github.avbox.osc.ui.components.AppTopBarScaffold
import com.github.avbox.osc.ui.components.SettingsCard
import com.github.avbox.osc.ui.components.SettingsCardPosition
import com.github.avbox.osc.ui.components.SettingsGroup
import com.github.avbox.osc.ui.components.SettingsSwitchRow
import com.github.avbox.osc.ui.components.TopBarActionBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「仓库」页（原版「点播」入口改名为仓库后保留）。
 * 线路名称来自后台仓库配置 URL，用户只能从中选择一条，不提供本地增删。
 * 列表只显示线路名称，不展示任何接口/配置地址。置顶「默认接口」为后台「聚合接口 app_json」，
 * 即软件启动默认载入的线路；未选择任何线路时它显示为选中。
 */
@Composable
fun RepoScreen(onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    // 登录态 / 解锁态变化时重新过滤线路清单（VIP 线路、指定账号线路随之出现）
    val session by UserSession.state.collectAsState()
    var lines by remember { mutableStateOf<List<RepoConfig.RepoLine>>(emptyList()) }
    var hidden by remember { mutableStateOf(0) }
    var selected by remember { mutableStateOf(RepoConfig.selectedUrl()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var reloadKey by remember { mutableStateOf(0) }
    var showUnlock by remember { mutableStateOf(false) }
    var unlockPwd by remember { mutableStateOf("") }
    var unlockErr by remember { mutableStateOf("") }

    LaunchedEffect(reloadKey, session.token, RepoAccess.isUnlocked()) {
        loading = true
        error = ""
        val result = withContext(Dispatchers.IO) {
            try {
                // 单次请求取原始清单，本地按四字段权限过滤并统计被隐藏条数；
                // 再把「默认接口」置顶（不参与权限过滤，始终可见）。
                val raw = RepoConfig.fetchRawLines()
                val visible = RepoAccess.filter(raw)
                Pair(RepoConfig.prependDefault(visible), raw.size - visible.size)
            } catch (e: Throwable) {
                Pair(emptyList<RepoConfig.RepoLine>(), 0)
            }
        }
        lines = result.first
        hidden = result.second.coerceAtLeast(0)
        val sel = RepoConfig.selectedUrl()
        // 后台换了仓库清单时，旧选择不在新清单里则清除，回落到默认接口
        if (sel.isNotEmpty() && lines.none { it.url == sel }) {
            RepoConfig.clearSelection()
            selected = ""
        } else {
            selected = sel
        }
        loading = false
    }

    AppTopBarScaffold(
        titleContent = {
            Text(
                text = stringResource(R.string.settings_repo),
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
            TextButton(onClick = { reloadKey = reloadKey + 1 }) {
                Text("刷新", style = MaterialTheme.typography.labelLarge)
            }
        },
    ) { topPad, _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topPad + 8.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            // [四字段权限] 后台未配置线路名时不显示该入口；配置后且存在隐藏线路才出现
            if (hidden > 0 && !loading && RepoAccess.isEnabled()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                        .clickable {
                            if (!UserSession.isLoggedIn()) {
                                LoginActivity.start(context)
                            } else {
                                unlockErr = ""
                                unlockPwd = ""
                                showUnlock = true
                            }
                        }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painterResource(R.drawable.icon_lock), null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = if (!UserSession.isLoggedIn())
                            "有 $hidden 条会员/指定账号线路，登录后查看"
                        else "有 $hidden 条受限线路，点击输入解锁密码",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            when {
                loading -> {
                    Text(
                        text = "正在读取仓库配置…",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(24.dp),
                    )
                }
                error.isNotEmpty() -> {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(24.dp),
                    )
                }
                lines.isEmpty() -> {
                    Text(
                        text = "仓库配置里没有可用线路",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(24.dp),
                    )
                }
                else -> {
                    SettingsGroup(title = null) {
                        lines.forEachIndexed { index, line ->
                            val position = when {
                                lines.size == 1 -> SettingsCardPosition.SINGLE
                                index == 0 -> SettingsCardPosition.FIRST
                                index == lines.size - 1 -> SettingsCardPosition.LAST
                                else -> SettingsCardPosition.MIDDLE
                            }
                            // 只显示线路名称：不再把接口/配置地址作为副标题暴露给前端
                            val isDefault = RepoConfig.isDefaultUrl(line.url)
                            SettingsCard(position) {
                                SettingsSwitchRow(
                                    title = line.name,
                                    checked = if (isDefault) {
                                        // 未选择任何仓库线路时，默认接口即当前载入线路
                                        selected.isEmpty() || selected == line.url
                                    } else {
                                        selected == line.url
                                    },
                                    onCheckedChange = { on ->
                                        if (on) {
                                            if (isDefault) {
                                                // 切回后台主接口并清掉历史选择，冷启动始终从这里载入
                                                RepoConfig.selectDefault()
                                                selected = ""
                                            } else {
                                                RepoConfig.select(line.url)
                                                selected = line.url
                                            }
                                            Toast.makeText(
                                                context,
                                                "已切换到：${line.name}",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    // [四字段权限] 输入后台 ui_vipdc_zdzhpass 解锁指定账号线路；未启用时不弹框
    if (showUnlock && RepoAccess.isEnabled()) {
        AlertDialog(
            onDismissRequest = { showUnlock = false },
            title = { Text("解锁受限线路") },
            text = {
                Column {
                    Text(
                        "后台「应用管理」配置了 VIP 线路 / 指定账号线路。输入后台设置的解锁密码可查看指定账号线路。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = unlockPwd,
                        onValueChange = { unlockPwd = it; unlockErr = "" },
                        placeholder = { Text("输入线路解锁密码") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (unlockErr.isNotEmpty()) {
                        Text(unlockErr, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!RepoAccess.passwordConfigured()) {
                        // 密码字段未填 → 该通路未启用，不能自动放行
                        unlockErr = "后台未配置解锁密码，仅指定账号可见"
                    } else if (RepoAccess.unlock(unlockPwd)) {
                        showUnlock = false
                        reloadKey = reloadKey + 1
                        Toast.makeText(context, "解锁成功", Toast.LENGTH_SHORT).show()
                    } else {
                        unlockErr = "密码不正确"
                    }
                }) { Text("解锁") }
            },
            dismissButton = { TextButton(onClick = { showUnlock = false }) { Text("取消") } },
        )
    }
}
