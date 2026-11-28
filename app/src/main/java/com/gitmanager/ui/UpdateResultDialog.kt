package com.gitmanager.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.gitmanager.update.UpdateCheck

/**
 * 检查更新的结果弹窗。
 *
 * ## 三种结果三种文案，不合并
 * - 有新版本：给出「前往下载」
 * - 已是最新：明确说"当前就是最新版"，不给按钮（没东西可下）
 * - 检查失败：说清原因，给「重试」
 *
 * 失败绝不能显示成"已是最新" —— 用户会一直以为自己用的是最新版，
 * 这是这类功能里最容易犯、也最难被发现的错误。
 */
@Composable
fun UpdateResultDialog(
    result: UpdateCheck,
    onDismiss: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onRetry: () -> Unit,
) {
    when (result) {
        is UpdateCheck.Available -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("发现新版本 ${result.latestVersion}") },
            text = {
                Column(
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "当前版本比 ${result.latestVersion} 旧，可以前往 Release 页面查看更新内容并下载。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    result.notes?.let { notes ->
                        Spacer(Modifier.height(12.dp))
                        // 更新说明原文可能有成百上千行，截断显示：
                        // 完整内容在 Release 页面能看，这里只是给个大概
                        Text(
                            notes.trim().take(600),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onDismiss()
                    onOpenUrl(result.releaseUrl)
                }) { Text("前往下载") }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("以后再说") }
            },
        )

        is UpdateCheck.UpToDate -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("已是最新版本") },
            text = { Text("当前版本 ${result.currentVersion} 就是最新发布的版本。") },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text("知道了") }
            },
        )

        is UpdateCheck.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("检查更新失败") },
            text = {
                Column {
                    Text(result.message, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "这不代表你用的不是最新版，只是这次没能查成功。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onDismiss()
                    onRetry()
                }) { Text("重试") }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("关闭") }
            },
        )
    }
}
