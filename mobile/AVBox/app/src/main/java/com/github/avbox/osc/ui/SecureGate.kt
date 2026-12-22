package com.github.avbox.osc.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.github.avbox.osc.api.AdminBootstrap
import com.github.avbox.osc.api.IdentityGuard
import com.github.avbox.osc.api.SecureLinkV2

/**
 * =============================================================================
 * 启动握手门禁：前后端加密握手不成功，永远不渲染主界面。
 * -----------------------------------------------------------------------------
 * 状态：0 检查中 / 1 已通过（渲染 content）/ 2 失败（「服务器连接失败」）
 *       / 3 身份不一致（「应用身份校验失败」）
 * 握手成功后才调用 AdminBootstrap.syncIfEnabled() 拉业务配置，并复核
 * IdentityGuard：APPID/APPKEY 与后台不一致时不渲染主界面；
 * 失败态不触发任何业务初始化，也不向旧后台发任何明文请求。
 * 页面不含域名、版本、后台信息等任何文案。
 * =============================================================================
 */
@Composable
fun SecureGate(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    var state by remember { mutableStateOf(0) }
    var attempt by remember { mutableStateOf(0) }

    DisposableEffect(attempt) {
        state = 0
        val main = Handler(Looper.getMainLooper())
        val worker = Thread {
            val hs = try {
                SecureLinkV2.handshake(ctx.applicationContext)
            } catch (t: Throwable) {
                SecureLinkV2.Handshake(false, "exception")
            }
            var identityOk = false
            if (hs.ok) {
                // 会话已建立，此时才允许同步后台配置
                try { AdminBootstrap.syncIfEnabled() } catch (t: Throwable) { /* 不阻断进入 */ }
                // act=ini 已由 AdminConfigClient.sync 做过 APPID/APPKEY 比对
                identityOk = IdentityGuard.verified()
            }
            main.post {
                state = when {
                    !hs.ok -> 2
                    !identityOk -> 3
                    else -> 1
                }
            }
        }
        worker.isDaemon = true
        worker.start()
        onDispose { worker.interrupt() }
    }

    if (state == 1) {
        content()
    } else {
        GateUi(state = state, onRetry = { attempt++ })
    }
}

@Composable
private fun GateUi(state: Int, onRetry: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (state == 0) {
                CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
                Spacer(Modifier.height(18.dp))
                Text("正在连接服务器…", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(
                    if (state == 3) "应用身份校验失败" else "服务器连接失败",
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    if (state == 3) "APPID / APPKEY 与服务器不一致" else "请检查网络后重试",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(22.dp))
                Button(onClick = onRetry) { Text("重试") }
            }
        }
    }
}
