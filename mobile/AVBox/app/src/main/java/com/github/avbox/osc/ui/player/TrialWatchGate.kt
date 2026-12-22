package com.github.avbox.osc.ui.player

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.avbox.osc.api.BackConfig
import com.github.avbox.osc.api.UserSession
import com.github.avbox.osc.player.core.PlayState
import com.github.avbox.osc.player.state.PlayerActions
import com.github.avbox.osc.player.state.PlayerUiState
import kotlinx.coroutines.delay

/**
 * =============================================================================
 * 后台「试看」三项字段的 app 端落地
 * -----------------------------------------------------------------------------
 * free_time      非会员免费试看时间（秒，直播点播共用）；<=0 表示不启用试看门禁
 * free_time_tip  试看结束提示自动关闭时间（秒）
 * isToPay        提示结束后跳支付页（发卡平台 kami_url / 活动地址）或返回详情页
 *
 * 判定口径与后台一致：非会员（含未登录，UserSession.isVip()==false）才计时，
 * 播放位置 position(ms) / 1000 达到 free_time 即暂停并弹提示。
 * 直播没有 VOD 的 seek，同样按播放器上报的 position 走，故点播直播共用。
 * =============================================================================
 */
@Composable
fun TrialWatchGate(state: PlayerUiState, actions: PlayerActions) {
    val session by UserSession.state.collectAsState()
    // 未登录同样是非会员，也要受试看时间约束；只有会员跳过整层计时与绘制
    if (session.token.isNotEmpty() && UserSession.isVip()) return
    val limitSec = BackConfig.freeTime()
    if (limitSec <= 0) return
    // 后台要求 free_time_tip 必须小于 free_time，app 端再钳一次避免配置越界
    val tipSec = BackConfig.freeTimeTip().coerceIn(1, maxOf(1, limitSec))
    val context = LocalContext.current

    var finished by remember { mutableStateOf(false) }
    var tipVisible by remember { mutableStateOf(false) }
    var tipLeft by remember { mutableIntStateOf(tipSec) }

    LaunchedEffect(limitSec) {
        while (!finished) {
            delay(1000L)
            if (state.position / 1000 >= limitSec) {
                finished = true
                if (state.playState == PlayState.PLAYING) {
                    runCatching { actions.onPlayPauseClicked() }
                }
                tipVisible = true
                tipLeft = tipSec
                println("echo-trial-watch: limit=$limitSec pos=${state.position}ms tip=$tipSec")
            }
        }
    }

    LaunchedEffect(tipVisible) {
        if (!tipVisible) return@LaunchedEffect
        while (tipLeft > 0) {
            delay(1000L)
            tipLeft--
        }
        tipVisible = false
        finishTrial(context, actions)
    }

    if (tipVisible) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.82f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 28.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("试看已结束", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "开通会员后可继续观看",
                    color = Color.White.copy(alpha = 0.82f),
                    fontSize = 14.sp,
                )
                Text(
                    "${tipLeft}s 后自动关闭",
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 12.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        tipVisible = false
                        finishTrial(context, actions)
                    }) {
                        Text(if (BackConfig.jumpPayOnEnd()) "立即开通" else "返回详情")
                    }
                    if (BackConfig.jumpPayOnEnd()) {
                        Button(onClick = {
                            tipVisible = false
                            runCatching { actions.onBackClicked() }
                        }) { Text("返回") }
                    }
                }
            }
        }
    }
}

/** 提示关闭后的去向：isToPay=true 打开发卡/支付地址，false 返回详情页。 */
private fun finishTrial(context: android.content.Context, actions: PlayerActions) {
    if (!BackConfig.jumpPayOnEnd()) {
        runCatching { actions.onBackClicked() }
        return
    }
    val url = BackConfig.kamiUrl().trim().ifEmpty { BackConfig.activityUrl().trim() }
    if (url.isEmpty()) {
        runCatching { actions.onBackClicked() }
        return
    }
    val ok = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.isSuccess
    println("echo-trial-watch: jumpPay=$ok")
    if (!ok) runCatching { actions.onBackClicked() }
}
