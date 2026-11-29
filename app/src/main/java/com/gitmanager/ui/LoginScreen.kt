package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun LoginScreen(
    state: LoginState,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onPatLogin: (String) -> Unit,
    onDiagnose: () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                "GitManager",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "管理你的 GitHub 项目",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(40.dp))

            when (state) {
                LoginState.Idle -> IdleContent(onStart, onPatLogin)
                LoginState.ValidatingPat -> LoadingContent("正在校验 Token…")
                LoginState.RequestingCode -> LoadingContent("正在向 GitHub 申请授权码…")
                is LoginState.AwaitingUser -> AwaitingContent(state, onCancel)
                LoginState.Success -> LoadingContent("登录成功，正在加载仓库…")
                is LoginState.Failed -> FailedContent(state, onStart, onPatLogin, onDiagnose)
            }
        }
    }
}

@Composable
private fun IdleContent(onStart: () -> Unit, onPatLogin: (String) -> Unit) {
    var showPatInput by remember { mutableStateOf(false) }

    if (!showPatInput) {
        Button(onClick = onStart, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("使用 GitHub 授权登录", fontSize = 16.sp)
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "通过 GitHub 官方 Device Flow 授权，\n不会接触你的账号密码。",
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Divider(Modifier.width(120.dp))
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = { showPatInput = true }) {
            Text("使用 Token 登录", style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        // 规范附录 H.4：临态用 BackHandler 退回上一态，
        // 不能让返回键直接退出 App（用户只是想放弃输入）
        BackHandler { showPatInput = false }
        PatLoginContent(onPatLogin, onBack = { showPatInput = false })
    }
}

@Composable
private fun PatLoginContent(onPatLogin: (String) -> Unit, onBack: () -> Unit) {
    var text by remember { mutableStateOf("") }

    Text(
        "粘贴 Personal Access Token",
        style = MaterialTheme.typography.titleMedium,
    )
    Spacer(Modifier.height(8.dp))
    Text(
        "在 GitHub → Settings → Developer settings →\nPersonal access tokens 生成，勾选 repo 权限。",
        style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(20.dp))

    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("ghp_... 或 github_pat_...") },
        singleLine = true,
        // 输入即视为密码，避免截屏/录屏泄露
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
        ),
    )

    Spacer(Modifier.height(16.dp))
    Button(
        onClick = { onPatLogin(text) },
        enabled = text.isNotBlank(),
        modifier = Modifier.fillMaxWidth().height(48.dp),
    ) {
        Text("登录")
    }
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = onBack) { Text("返回") }
}

@Composable
private fun LoadingContent(message: String) {
    CircularProgressIndicator()
    Spacer(Modifier.height(16.dp))
    Text(message, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun AwaitingContent(state: LoginState.AwaitingUser, onCancel: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    // 规范 §7.6：异常必须有用户可见的反馈。
    // 设备上可能没有可用浏览器，静默失败会让用户以为按钮坏了。
    var openFailed by remember { mutableStateOf(false) }

    Text("在浏览器中打开下方地址", style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(8.dp))
    Text(
        state.verificationUri,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(24.dp))

    Text("然后输入这个代码", style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(12.dp))

    // 用户代码：等宽字体 + 大字号 + 可点击复制
    Box(
        modifier = Modifier
            .background(
                MaterialTheme.colorScheme.primaryContainer,
                RoundedCornerShape(12.dp),
            )
            .padding(horizontal = 28.dp, vertical = 18.dp),
    ) {
        Text(
            state.userCode,
            fontSize = 30.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            letterSpacing = 3.sp,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }

    Spacer(Modifier.height(12.dp))
    TextButton(onClick = { clipboard.setText(AnnotatedString(state.userCode)) }) {
        Text("复制代码")
    }

    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            val url = state.verificationUriComplete ?: state.verificationUri
            openFailed = !com.gitmanager.util.WebLauncher.open(context, url)
        },
        modifier = Modifier.fillMaxWidth().height(48.dp),
    ) {
        Text("在浏览器中授权")
    }

    if (openFailed) {
        Spacer(Modifier.height(8.dp))
        Text(
            "无法打开浏览器，请手动访问上方地址",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
    }

    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            "等待授权中… ${state.elapsedSec}s / ${state.expiresInSec}s",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Spacer(Modifier.height(16.dp))
    TextButton(onClick = onCancel) { Text("取消") }
}

@Composable
private fun FailedContent(
    state: LoginState.Failed,
    onRetry: () -> Unit,
    onPatLogin: (String) -> Unit,
    onDiagnose: () -> Unit,
) {
    var showPat by remember { mutableStateOf(false) }

    if (showPat) {
        BackHandler { showPat = false }
        PatLoginContent(onPatLogin, onBack = { showPat = false })
        return
    }

    Icon(
        imageVector = Icons.Default.Warning,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.error,
        modifier = Modifier.size(40.dp),
    )
    Spacer(Modifier.height(12.dp))
    Text(
        state.message,
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center,
    )
    state.hint?.let {
        Spacer(Modifier.height(8.dp))
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (state.retryable) {
        Spacer(Modifier.height(24.dp))
        Button(onClick = onRetry, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Text("重试")
        }
    }

    // 自检结果：直接告诉用户哪个域名不通，省掉瞎猜
    state.diag?.let { d ->
        Spacer(Modifier.height(16.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(8.dp),
                )
                .padding(12.dp),
        ) {
            Text("网络自检", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(6.dp))
            Text(d.github.describe(), style = MaterialTheme.typography.bodySmall)
            Text(d.api.describe(), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(6.dp))
            Text(
                d.conclusion(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }

    if (state.diag == null) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onDiagnose) { Text("检测网络") }
    }

    // 关键：任何失败态都必须有退路。授权登录依赖 github.com，
    // 若该域名被阻断，Token 登录（只需 api.github.com）是唯一可行路径。
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = { showPat = true }) {
        Text("改用 Token 登录")
    }
}
