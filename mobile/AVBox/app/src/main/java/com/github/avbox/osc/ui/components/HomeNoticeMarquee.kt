@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.github.avbox.osc.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.avbox.osc.R
import com.github.avbox.osc.api.NoticeCenter

/**
 * 首页顶部公告条：紧贴顶栏下方，只在新公告 / 新用户登录时水平滚动一次。
 *
 * 播放权由 NoticeCenter.consumeMarqueeOnce(signature) 全局消费并持久化，
 * 所以切 tab、旋转、重新冷启动都只会显示静态的最新公告，不会反复滚动。
 * signature = 登录态指纹 + 公告集签名，新公告或换账号时必然变化。
 */
@Composable
fun HomeNoticeMarquee(
    topPadding: Dp,
    onClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val marquee by NoticeCenter.marquee.collectAsState()
    val text = marquee.text
    if (text.isEmpty()) return

    var animateOnce by remember { mutableStateOf(false) }
    LaunchedEffect(marquee.signature) {
        animateOnce = NoticeCenter.consumeMarqueeOnce(marquee.signature)
    }

    Box(
        modifier = modifier
            .padding(top = topPadding)
            .fillMaxWidth()
            .height(30.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(R.drawable.ic_settings_about),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp),
            )
            // key(signature) 让公告更新时销毁旧节点，basicMarquee 动画才会真正重跑一次
            key(marquee.signature) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .weight(1f)
                        .clip(RoundedCornerShape(4.dp))
                        .then(if (animateOnce) Modifier.basicMarquee(iterations = 1) else Modifier),
                )
            }
        }
    }
}
