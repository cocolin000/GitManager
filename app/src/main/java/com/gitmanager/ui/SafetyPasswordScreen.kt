package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/**
 * 安全密码设置页。
 *
 * ## 三种状态
 * - 未设置：直接设新密码，不需要验证旧的
 * - 已设置 + 改密码：必须先验旧密码。否则拿到解锁手机的人可以直接改掉密码，
 *   这道防护就形同虚设
 * - 已设置 + 清除：同样要验旧密码，理由同上
 *
 * ## 为什么不放在设置页内联
 * 三个输入框（旧密码/新密码/确认）+ 两组按钮，塞进设置页会把整页撑长，
 * 而且密码输入需要独立的错误提示区。单独一页边界更清楚。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafetyPasswordScreen(
    onBack: () -> Unit,
    hasPassword: Boolean,
    verify: (String) -> Boolean,
    onSet: (String) -> Unit,
    onClear: () -> Unit,
) {
    BackHandler(enabled = true, onBack = onBack)

    var oldPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var error: String? by remember { mutableStateOf(null) }
    var notice: String? by remember { mutableStateOf(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("安全密码") },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().padding(16.dp),
        ) {
            Text(
                "设置后，以下操作需要先输入安全密码：删除远端仓库、强制推送、" +
                    "强制删除分支、删除发行版。\n\n" +
                    "这是本地防护，用于防止他人拿到你的手机后误操作或恶意操作，" +
                    "不会同步到 GitHub。忘记密码时只能清除后重设。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(20.dp))

            if (hasPassword) {
                OutlinedTextField(
                    value = oldPassword,
                    onValueChange = {
                        oldPassword = it
                        error = null
                    },
                    label = { Text("当前密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next,
                    ),
                    isError = error != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
            }

            OutlinedTextField(
                value = newPassword,
                onValueChange = {
                    newPassword = it
                    error = null
                },
                label = { Text(if (hasPassword) "新密码" else "密码") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Next,
                ),
                supportingText = {
                    Text("至少 $SAFETY_PASSWORD_MIN_LENGTH 位")
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = confirmPassword,
                onValueChange = {
                    confirmPassword = it
                    error = null
                },
                label = { Text("确认密码") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(20.dp))

            Button(
                onClick = {
                    // 顺序按"越基础越先报"排：先验旧密码，再验格式，
                    // 否则用户改了两次格式对了却仍被旧密码拦住，会以为是别的问题
                    if (hasPassword && !verify(oldPassword)) {
                        error = "当前密码不正确"
                        return@Button
                    }
                    when {
                        newPassword.length < SAFETY_PASSWORD_MIN_LENGTH ->
                            error = "密码至少 $SAFETY_PASSWORD_MIN_LENGTH 位"
                        newPassword != confirmPassword -> error = "两次输入的密码不一致"
                        else -> {
                            onSet(newPassword)
                            oldPassword = ""
                            newPassword = ""
                            confirmPassword = ""
                            notice = "安全密码已设置"
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (hasPassword) "修改密码" else "设置密码")
            }

            if (hasPassword) {
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = {
                        if (!verify(oldPassword)) {
                            error = "当前密码不正确"
                            return@TextButton
                        }
                        onClear()
                        oldPassword = ""
                        newPassword = ""
                        confirmPassword = ""
                        notice = "安全密码已清除，高危操作不再需要验证"
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("清除密码", color = MaterialTheme.colorScheme.error)
                }
            }

            notice?.let {
                Spacer(Modifier.height(12.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
