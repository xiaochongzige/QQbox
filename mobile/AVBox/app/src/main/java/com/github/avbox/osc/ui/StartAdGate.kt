package com.github.avbox.osc.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.github.avbox.osc.api.BackConfig
import com.github.avbox.osc.api.StartSplashCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * =============================================================================
 * 后台「应用管理-编辑」红框启动广告字段的 app 端落地
 * -----------------------------------------------------------------------------
 * ui_startad_mobile  启动第二屏（手机端优先；空则回落 ui_startad 的 TV 值）
 * ui_startad         启动第二屏 TV
 * ui_startad_time    显示时间（秒），到 0 自动关闭；0 表示不展示
 * ui_startad_bj      全局背景图，空则使用 app 自带背景（GlobalBackdrop 直接 return）
 * ad_slide_soundkg   广告视频音量（复用后台「轮播音量」字段）
 *
 * 素材格式：GIF / 图片走 Coil（支持动图解码时自动播放），
 * mp4 / m3u8 / m3u / ts 走 media3 ExoPlayer，与主播放器同一套解码实现。
 * 广告层覆盖在 MainScreen 之上，主界面在底层正常初始化，倒计时结束不重组丢失状态。
 * =============================================================================
 */
private val VIDEO_SUFFIX = listOf(".mp4", ".m3u8", ".m3u", ".ts", ".mkv", ".mov", ".webm")

private fun isVideoAd(url: String): Boolean {
    val path = url.substringBefore('?').lowercase()
    return VIDEO_SUFFIX.any { path.endsWith(it) }
}

@Composable
fun StartAdGate(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val url = remember { BackConfig.startAdMobile().trim().ifEmpty { BackConfig.startAdTv().trim() } }
    val seconds = remember { BackConfig.startAdSeconds().coerceIn(0, 120) }
    // 缓存命中用本地 File，未命中才继续用后台地址；视频类仍走 ExoPlayer
    val adModel = remember(url) { StartSplashCache.resolve(ctx, url) }
    var show by remember { mutableStateOf(url.isNotEmpty() && seconds > 0) }
    var left by remember { mutableIntStateOf(seconds) }

    Box(modifier = Modifier.fillMaxSize()) {
        content()
        if (show) {
            StartAdLayer(url = url, model = adModel, left = left, onSkip = { show = false })
        }
    }

    // 首次加载后把图片落盘；已有缓存且地址未变时 sync() 直接返回，不重复下载
    LaunchedEffect(url) {
        if (url.isEmpty() || isVideoAd(url)) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            try { StartSplashCache.sync(ctx.applicationContext, url) }
            catch (t: Throwable) { /* 缓存失败不影响广告展示 */ }
        }
    }

    LaunchedEffect(show) {
        if (!show) return@LaunchedEffect
        while (left > 0) {
            delay(1000L)
            left--
        }
        show = false
    }
}

@Composable
private fun StartAdLayer(url: String, model: Any, left: Int, onSkip: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (isVideoAd(url)) {
            AdVideo(url)
        } else {
            AsyncImage(
                model = model,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Button(
            onClick = onSkip,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp),
        ) {
            Text("跳过 ${left}s")
        }
    }
}

@Composable
private fun AdVideo(url: String) {
    val ctx = LocalContext.current
    val player = remember(url) {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.parse(url)))
            repeatMode = Player.REPEAT_MODE_ALL
            volume = BackConfig.slideVolume().coerceIn(0f, 1f)
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        onDispose {
            runCatching { player.release() }
        }
    }
    AndroidView(
        factory = { c ->
            PlayerView(c).apply {
                this.player = player
                useController = false
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/** 全局背景图：ui_startad_bj 为空时不绘制，使用 app 自带背景。 */
@Composable
fun GlobalBackdrop() {
    val url = remember { BackConfig.startAdBj().trim() }
    if (url.isEmpty()) return
    Box(modifier = Modifier.fillMaxSize()) {
        AsyncImage(
            model = url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        // 压一层暗色遮罩，保证各页面文字与卡片在任意底图上都可读
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.38f)),
        )
    }
}

/** 供 MainScreen / HomePage 判断是否需要把容器色让给全局背景图；不缓存，随后台同步生效。 */
fun hasGlobalBackdrop(): Boolean = BackConfig.startAdBj().trim().isNotEmpty()
