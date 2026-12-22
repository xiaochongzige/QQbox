package com.github.avbox.osc.ui.player

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.github.avbox.osc.api.BackConfig

/**
 * 后台「播放界面右上角logo地址」ui_app_banner 的唯一渲染入口。
 * 填写链接 -> 交给 Coil 加载并显示；留空 -> 直接 return，不组合、不发起任何图片请求。
 * 点播 PlayerOverlay 与直播 PlayerArea 共用，保证两端语义一致。
 *
 * 位置由后台 ui_app_banner_pos 控制，格式「竖屏位置|横屏位置」，
 * 取值 top_left / top_right / bottom_left / bottom_right（兼容 lt/rt/lb/rb 与中文方位），
 * 留空或非法值一律回落 top_right：默认横竖屏都在播放页右上角。
 */
@Composable
fun PlayerCornerLogo(modifier: Modifier = Modifier) {
    val url = BackConfig.appBanner().trim()
    if (url.isEmpty()) return
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier
            .height(28.dp)
            .widthIn(max = 110.dp),
    )
}

/** 按当前横竖屏解析后台位置参数，返回 Compose 对齐方式；未配置时右上。 */
@Composable
fun bannerAlignment(landscape: Boolean): Alignment {
    val parts = BackConfig.bannerPos().split('|', '｜')
    val first = parts.getOrNull(0).orEmpty().trim().lowercase()
    val second = parts.getOrNull(1).orEmpty().trim().lowercase()
    val pick = (if (landscape) second.ifEmpty { first } else first).ifEmpty { "top_right" }
    return when (pick) {
        "top_left", "lt", "左上" -> Alignment.TopStart
        "bottom_left", "lb", "左下" -> Alignment.BottomStart
        "bottom_right", "rb", "右下" -> Alignment.BottomEnd
        else -> Alignment.TopEnd
    }
}
