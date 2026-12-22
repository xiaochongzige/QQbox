package com.github.avbox.osc.ui.player

import android.content.Context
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.avbox.osc.api.BackConfig

/**
 * 点播（TrialWatchGate）与直播（LiveTrialWatchGate）共用的试看结束提示层。
 * 倒计时由调用方维护，这里只负责显示与「立即结束」入口，保证两端视觉与文案一致。
 */
@Composable
fun TrialWatchNotice(leftSeconds: Int, onBack: () -> Unit, onFinish: () -> Unit) {
    val jumpPay = BackConfig.jumpPayOnEnd()
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .background(Color.Black.copy(alpha = 0.82f), RoundedCornerShape(16.dp))
                .padding(horizontal = 28.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("试看已结束", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text("开通会员后可继续观看", color = Color.White.copy(alpha = 0.82f), fontSize = 14.sp)
            Text("${leftSeconds}s 后自动关闭", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onFinish) {
                    Text(if (jumpPay) "立即开通" else "返回")
                }
                if (jumpPay) {
                    Button(onClick = onBack) { Text("返回") }
                }
            }
        }
    }
}

/**
 * 试看提示关闭后的去向（点播 / 直播共用）：
 * isToPay=true 打开发卡平台 kami_url 或活动地址 app_huodong，
 * false 调用传入的返回动作（点播回详情页，直播退出播放页）。
 */
fun trialWatchFinish(context: Context, onBack: () -> Unit) {
    if (!BackConfig.jumpPayOnEnd()) {
        runCatching(onBack)
        return
    }
    val url = BackConfig.kamiUrl().trim().ifEmpty { BackConfig.activityUrl().trim() }
    if (url.isEmpty()) {
        runCatching(onBack)
        return
    }
    val ok = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.isSuccess
    println("echo-trial-watch: jumpPay=$ok")
    if (!ok) runCatching(onBack)
}
