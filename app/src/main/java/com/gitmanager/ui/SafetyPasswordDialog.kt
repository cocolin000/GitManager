package com.gitmanager.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/**
 * 高危操作的二次确认：在原有的「删除」确认之上，再要一次安全密码（规范 §5.3）。
 *
 * ## 为什么是在 ConfirmDeleteDialog 之后而不是替代它
 * 两者防的不是同一件事：
 * - ConfirmDeleteDialog 防**误触** —— 让用户看清要删什么
 * - 这里防**他人操作** —— 手机被别人拿到时，知道密码才能执行
 * 合并成一个框会让文案挤在一起，用户也分不清自己在确认什么。
 *
 * ## 未设置密码时
 * 调用方应直接跳过本组件（[hasPassword] 为 false 时不拦），
 * 否则等于用"空密码"骗用户以为有防护。判断放在调用方是因为
 * 密码是否设置属于应用级状态，不该由弹窗自己读存储。
 *
 * @param onVerified 密码正确时回调
 */
@Composable
fun SafetyPasswordDialog(
    title: String,
    message: String,
    verify: (String) -> Boolean,
    onVerified: () -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var error: String? by remember { mutableStateOf(null) }
    var visible by remember { mutableStateOf(false) }

    fun submit() {
        if (input.isBlank()) {
            error = "请输入安全密码"
            return
        }
        if (verify(input)) {
            error = null
            onVerified()
        } else {
            // 不计数、不锁定：本地防护锁死会把自己也锁在外面，
            // 用户在设置页可以清除密码，那才是真正的后路
            error = "密码不正确"
            input = ""
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(message, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        error = null
                    },
                    label = { Text("安全密码") },
                    singleLine = true,
                    isError = error != null,
                    visualTransformation = if (visible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    trailingIcon = {
                        // 用文字而不是"眼睛"图标：material-icons-core 里没有
                        // Visibility，为它引入 extended（几十 MB）不划算，
                        // 而且这个 App 的用户不都熟悉眼睛图标的含义
                        TextButton(onClick = { visible = !visible }) {
                            Text(
                                if (visible) "隐藏" else "显示",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    },
                    supportingText = error?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = ::submit) {
                Text("确认", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 密码输入的最小长度。6 位是"能被记住"与"不能被随手猜中"的折中。*/
const val SAFETY_PASSWORD_MIN_LENGTH = 6
