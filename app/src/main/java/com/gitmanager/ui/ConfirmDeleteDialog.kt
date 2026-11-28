package com.gitmanager.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/**
 * 删除 / 不可逆操作的统一确认组件（规范 §5.3）。
 *
 * 为什么要统一：分散写会漏 —— 规范记录了「曾有 9 处删除直接执行」的真实教训。
 * 收敛到这里后，文案要求与配色（危险动作一律 `error` 色）由组件保证，
 * 调用方不可能写歪。
 *
 * 使用约束（规范 §5.3）：
 * - [message] 必须写明**删除什么**、**是否可恢复**。
 *   只写"确定要删除吗？"信息量不足，用户在按下去的那一刻才知道自己在删什么。
 * - 确认按钮文字用 [confirmText] 而不是笼统的"确定"。
 */
@Composable
fun ConfirmDeleteDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmText: String = "删除",
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                // 危险动作用 error 色，和普通操作区分开
                Text(confirmText, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
