package com.github.avbox.osc.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.github.avbox.osc.api.BackConfig
import com.github.avbox.osc.api.UserSession
import com.github.avbox.osc.ui.player.TrialWatchNotice
import com.github.avbox.osc.ui.player.trialWatchFinish
import kotlinx.coroutines.delay

/**
 * =============================================================================
 * 后台「非会员免费试看时间（直播点播共用）」在直播侧的落地
 * -----------------------------------------------------------------------------
 * 根因：点播播放器走 VideoPlayerController -> PlayerOverlay -> TrialWatchGate，
 * 直播是 LivePlayActivity 自己的 Compose 树（LiveScreens / PlayerArea 直接嵌
 * PlayerKernelView），从不组合 PlayerOverlay，所以 free_time 对直播一直无效。
 *
 * 计时口径：直播没有 VOD 的 position 推进（currentPosition 对直播流无意义），
 * 改为累计「播放器真实处于 isPlaying」的秒数；暂停 / 缓冲 / 后台不计入。
 * 每次切频道或换源按 channelKey 重新起一轮，和点播「每集一次试看」对齐。
 *
 * free_time      <=0 不启用；达到即 pause() 并弹提示
 * free_time_tip  提示自动关闭秒数，钳到不大于 free_time
 * isToPay        true 打开 kami_url / app_huodong，false 退出直播页
 * =============================================================================
 */
@Composable
internal fun LiveTrialWatchGate(state: LivePlayUiState, actions: LivePlayActions) {
    val session by UserSession.state.collectAsState()
    // 未登录同样是非会员；只有会员跳过整层计时与绘制
    if (session.token.isNotEmpty() && UserSession.isVip()) return
    val limitSec = BackConfig.freeTime()
    if (limitSec <= 0) return
    val tipSec = BackConfig.freeTimeTip().coerceIn(1, maxOf(1, limitSec))
    val context = LocalContext.current

    val channelKey = "${state.channelList.playingGroupIndex}:${state.channelList.playingChannelIndex}"
    var finished by remember { mutableStateOf(false) }
    var tipVisible by remember { mutableStateOf(false) }
    var tipLeft by remember { mutableIntStateOf(tipSec) }

    LaunchedEffect(channelKey, limitSec) {
        finished = false
        tipVisible = false
        var watched = 0
        while (!finished) {
            delay(1000L)
            val view = actions.player.videoView() ?: continue
            if (view.isPlaying) watched++
            if (watched >= limitSec) {
                finished = true
                runCatching { view.pause() }
                tipVisible = true
                tipLeft = tipSec
                println("echo-trial-watch-live: limit=$limitSec watched=${watched}s tip=$tipSec")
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
        trialWatchFinish(context, actions.player.onExitLive)
    }

    if (tipVisible) {
        TrialWatchNotice(
            leftSeconds = tipLeft,
            onBack = {
                tipVisible = false
                runCatching(actions.player.onExitLive)
            },
            onFinish = {
                tipVisible = false
                trialWatchFinish(context, actions.player.onExitLive)
            },
        )
    }
}
