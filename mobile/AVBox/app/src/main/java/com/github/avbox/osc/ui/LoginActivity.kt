package com.github.avbox.osc.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.avbox.osc.R
import com.github.avbox.osc.api.BackConfig
import com.github.avbox.osc.api.UserSession
import com.github.avbox.osc.ui.base.BaseActivity
import com.github.avbox.osc.ui.components.AppTopBarScaffold
import com.github.avbox.osc.ui.components.TopBarActionBox
import com.github.avbox.osc.ui.theme.AVBoxTheme
import com.github.avbox.osc.ui.theme.enableTransparentEdgeToEdge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 登录 / 注册页。与「我的」页及设置页同一套组件与主题：
 *   AppTopBarScaffold + primaryContainer 头卡（Cookie 徽章）+ MaterialTheme 配色。
 * 无硬编码品牌色、无自定义渐变；配色随系统主题。
 *
 * 账号体系仍完全对接后台「用户管理」：user_logon / user_reg，签名与 t 由 BackendUser 处理。
 * 登录成功后 UserSession 落盘 + StateFlow 更新，个人中心页自动刷新。
 */
class LoginActivity : BaseActivity() {

    companion object {
        private const val EXTRA_REGISTER = "register_mode"

        @JvmStatic
        fun start(context: Context, register: Boolean = false) {
            context.startActivity(
                Intent(context, LoginActivity::class.java).putExtra(EXTRA_REGISTER, register)
            )
        }
    }

    override fun shouldRefreshAutoSize(): Boolean = true
    override fun hideSysBar() {}

    override fun init() {
        enableTransparentEdgeToEdge()
        val registerMode = intent?.getBooleanExtra(EXTRA_REGISTER, false) ?: false
        findViewById<ComposeView>(R.id.compose_view).setContent {
            AVBoxTheme {
                AuthScreen(
                    initialRegister = registerMode,
                    onBack = { finish() },
                    onSuccess = { finish() },
                )
            }
        }
    }
}

@Composable
private fun AuthScreen(
    initialRegister: Boolean,
    onBack: () -> Unit,
    onSuccess: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var register by remember { mutableStateOf(initialRegister) }
    var account by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var password2 by remember { mutableStateOf("") }
    var pwdVisible by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    val toggleRegister = {
        register = !register
        error = ""
        password2 = ""
    }

    AppTopBarScaffold(
        titleContent = {
            Text(
                text = if (register) "注册" else "登录",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_left),
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        },
        actions = {
            TopBarActionBox(
                R.drawable.ic_settings_preference,
                if (register) "去登录" else "去注册",
                onClick = { toggleRegister() },
            )
        },
    ) { topPad, bottomPad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(top = topPad, bottom = bottomPad + 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            AuthHeaderCard(register = register)

            // 表单卡：与「我的」页卡片同色系（surfaceContainerLow），配色全部跟随主题
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (register) {
                        AuthField("请输入昵称", name, { name = it }, KeyboardType.Text)
                    }
                    AuthField("请输入账号", account, { account = it }, KeyboardType.Text)
                    AuthField(
                        label = "请输入密码",
                        value = password,
                        onValue = { password = it },
                        keyboardType = KeyboardType.Password,
                        passwordVisible = pwdVisible,
                        onToggleVisible = { pwdVisible = !pwdVisible },
                    )
                    if (register) {
                        AuthField(
                            label = "请再次输入密码",
                            value = password2,
                            onValue = { password2 = it },
                            keyboardType = KeyboardType.Password,
                            passwordVisible = pwdVisible,
                            onToggleVisible = { pwdVisible = !pwdVisible },
                        )
                    }

                    if (error.isNotEmpty()) {
                        Text(
                            text = error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }

                    Button(
                        onClick = {
                            if (loading) return@Button
                            error = ""
                            // 前端基本校验，避免无谓请求
                            if (account.isBlank() || password.isBlank()) {
                                error = "账号或密码不能为空"
                                return@Button
                            }
                            if (register && password != password2) {
                                error = "两次输入的密码不一致"
                                return@Button
                            }
                            loading = true
                            scope.launch {
                                val msg = withContext(Dispatchers.IO) {
                                    if (register) {
                                        UserSession.register(context, name.ifBlank { account }, account, password)
                                    } else {
                                        UserSession.login(context, account, password)
                                    }
                                }
                                loading = false
                                if (msg == null) {
                                    Toast.makeText(
                                        context,
                                        if (register) "注册成功" else "登录成功",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                    onSuccess()
                                } else {
                                    error = msg
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = RoundedCornerShape(26.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        enabled = !loading,
                    ) {
                        if (loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(
                                text = if (register) "注册" else "登录",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    TextButton(
                        onClick = { toggleRegister() },
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) {
                        Text(
                            text = if (register) "已有账号？马上去登录" else "没有账号？马上去注册",
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

/** 与 UserCenterPage.UserHeaderCard 同风格：primaryContainer + Cookie 徽章 + 主题色文字。 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AuthHeaderCard(register: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val contentColor = scheme.onPrimaryContainer
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(32.dp))
            .background(scheme.primaryContainer)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(MaterialShapes.Cookie12Sided.toShape())
                .background(scheme.surfaceBright),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_launcher_foreground), null,
                tint = contentColor,
                modifier = Modifier.size(56.dp),
            )
        }
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = if (register) "创建您的账号" else "请登录您的账号",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = contentColor,
            )
            Text(
                text = BackConfig.appName(),
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor.copy(alpha = 0.75f),
            )
        }
    }
}

@Composable
private fun AuthField(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    keyboardType: KeyboardType,
    passwordVisible: Boolean = false,
    onToggleVisible: (() -> Unit)? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        placeholder = { Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = if (keyboardType == KeyboardType.Password && !passwordVisible) {
            PasswordVisualTransformation()
        } else VisualTransformation.None,
        trailingIcon = if (onToggleVisible != null) {
            {
                TextButton(onClick = onToggleVisible) {
                    Text(
                        text = if (passwordVisible) "隐藏" else "显示",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else null,
    )
}
