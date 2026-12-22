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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.avbox.osc.R
import com.github.avbox.osc.api.BackConfig
import com.github.avbox.osc.api.NoticeCenter
import kotlinx.coroutines.delay

/**
 * 首页顶部公告条：紧贴顶栏下方，跑马灯样式循环滚动，到时自动关闭。
 *
 * - 时长来自后台「最新公告显示方式」下方的 ui_app_notice_marquee_time（秒，默认 10），
 *   由 BackConfig.noticeMarqueeSeconds() 归一；0 表示常驻不关闭。
 * - 展示窗口由 NoticeCenter.openMarqueeWindow(signature, seconds) 在 sync() 时打开，
 *   可见性是进程级全局状态：冷启动重新出现，切 tab / 旋转 / 启动广告背后的隐藏组合
 *   重建都不会提前关掉；到绝对截止时间由 closeMarqueeWindow() 关闭。
 *   signature = 登录态指纹 + 公告集签名，新公告或新登录会立刻重新展示最新公告。
 * - key(signature) 让公告更新时销毁旧节点，跑马灯动画从起点重跑。
 */
@Composable
fun HomeNoticeMarquee(
    topPadding: Dp,
    onClick: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val marquee by NoticeCenter.marquee.collectAsState()
    val text = marquee.text
    // basicMarquee 只在内容宽度超过容器时才滚动，短公告必须拼接重复段落制造溢出
    val scrollText = remember(text) { scrollingText(text) }
    // 后台秒数在 ini 落盘后固定；每次 signature 变化重读一次，支持后台改值后重新展示
    val seconds = remember(marquee.signature) { BackConfig.noticeMarqueeSeconds() }
    // 可见性是进程级全局状态，启动广告背后的隐藏组合重建不会把窗口提前关掉
    val visible by NoticeCenter.marqueeVisible.collectAsState()

    LaunchedEffect(visible, marquee.signature, seconds) {
        if (!visible || seconds <= 0) return@LaunchedEffect
        // 用全局绝对截止时间算剩余，重组合后继续等同一时刻，而不是重新计时
        val left = NoticeCenter.marqueeDeadline() - System.currentTimeMillis()
        delay(if (left > 0) left else 100L)
        NoticeCenter.closeMarqueeWindow()
    }
    if (text.isEmpty() || !visible) return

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
            key(marquee.signature) {
                Text(
                    text = scrollText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .weight(1f)
                        .clip(RoundedCornerShape(4.dp))
                        // Immediately 模式立即起播，Int.MAX_VALUE 持续循环；
                        // 文案已由 scrollingText() 加长，保证内容宽度超过容器
                        .basicMarquee(iterations = Int.MAX_VALUE),
                )
            }
        }
    }
}

/**
 * basicMarquee 的内容宽度不超过容器时不会滚动。后台公告常常只有十几个字，
 * 这里重复拼接成一行长文本（短公告 6 遍、长公告 2 遍）并留全角分隔符，
 * 保证任意屏宽下都能看到持续的水平滚动。
 */
private fun scrollingText(text: String): String {
    if (text.isEmpty()) return text
    val sep = "　｜　"
    val repeats = if (text.length >= 60) 2 else 6
    return List(repeats) { text }.joinToString(sep) + sep
}
