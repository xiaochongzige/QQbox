@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.github.avbox.osc.ui.page

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import com.github.avbox.osc.api.RepoAccess
import com.github.avbox.osc.api.RepoConfig
import com.github.avbox.osc.api.UserSession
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
 * 线路名称来自后台两个来源：ini.msg.storeHouse[]（「添加多仓」表）与 app_jsonc 聚合清单；
 * 用户只能从可见清单里选一条，不提供本地增删。
 *
 * 四字段权限（ui_vipdc / ui_vipdc_zdmc / ui_vipdc_zdzh / ui_vipdc_zdzhpass）：
 *  - 指定账号线路只有白名单账号登录时才出现在列表里；
 *  - 点击该线路时若后台配了 ui_vipdc_zdzhpass，先弹密码框，正确才应用；
 *    密码为空则点击直接应用。
 * 列表只显示线路名称，不展示任何接口/配置地址。置顶「默认接口」为后台「聚合接口 app_json」。
 */
@Composable
fun RepoScreen(onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    // 登录态变化时重新过滤线路清单（指定账号线路随之出现/消失）
    val session by UserSession.state.collectAsState()
    var lines by remember { mutableStateOf<List<RepoConfig.RepoLine>>(emptyList()) }
    var selected by remember { mutableStateOf(RepoConfig.selectedUrl()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var reloadKey by remember { mutableStateOf(0) }
    // 点击受限线路时挂起，等密码校验通过再真正应用
    var pendingLine by remember { mutableStateOf<RepoConfig.RepoLine?>(null) }
    var linePwd by remember { mutableStateOf("") }
    var linePwdErr by remember { mutableStateOf("") }

    /** 应用一条线路：默认接口走专属回落，其余持久化选择并切换点播源。 */
    fun applyLine(line: RepoConfig.RepoLine) {
        if (RepoConfig.isDefaultUrl(line.url)) {
            RepoConfig.selectDefault()
            selected = ""
        } else {
            RepoConfig.select(line.url)
            selected = line.url
        }
        Toast.makeText(context, "已切换到：${line.name}", Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(reloadKey, session.token) {
        loading = true
        error = ""
        val result = withContext(Dispatchers.IO) {
            // 后台四字段随时可改（「多个用|分开」）；进页面 / 点刷新都先重拉 act=ini，
            // 否则只有冷启动同步一次，改完后台不重启 App 就一直按旧白名单/线路名过滤。
            AdminBootstrap.syncNow()
            try {
                // 单次请求取原始清单，本地按四字段权限过滤，再把「默认接口」置顶
                Pair(RepoConfig.fetchLines(), "")
            } catch (e: Throwable) {
                Pair(emptyList<RepoConfig.RepoLine>(), "仓库配置读取失败：" + (e.message ?: "未知错误"))
            }
        }
        lines = result.first
        error = result.second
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
                                        if (!on) return@SettingsSwitchRow
                                        // 指定账号线路：后台配了密码才弹窗，空则直接应用
                                        if (RepoAccess.requiresPassword(line.name)) {
                                            pendingLine = line
                                            linePwd = ""
                                            linePwdErr = ""
                                        } else {
                                            applyLine(line)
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

    // ui_vipdc_zdzhpass 非空时，点击指定账号线路先校验密码
    val target = pendingLine
    if (target != null) {
        AlertDialog(
            onDismissRequest = { pendingLine = null },
            title = { Text("请输入线路密码") },
            text = {
                Column {
                    Text(
                        "线路「${target.name}」需要密码才能使用。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = linePwd,
                        onValueChange = { linePwd = it; linePwdErr = "" },
                        placeholder = { Text("输入线路密码") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (linePwdErr.isNotEmpty()) {
                        Text(
                            linePwdErr,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (RepoAccess.verifyPassword(linePwd)) {
                        pendingLine = null
                        applyLine(target)
                    } else {
                        linePwdErr = "密码不正确"
                    }
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { pendingLine = null }) { Text("取消") }
            },
        )
    }
}
