package com.gitmanager.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gitmanager.github.Repo

/**
 * 远端仓库的长按操作菜单。
 *
 * 三个操作里有两个是**不可撤销或影响面很大**的：
 *  - 删除仓库：不可恢复（GitHub 删除后无法找回）
 *  - 改名：会让所有旧的克隆地址、CI 配置失效
 * 所以两个都要二次确认，且确认框里写清楚后果。
 *
 * 改可见性不二次确认：它可逆（点回去就行），
 * 给可逆操作套确认框只会让高频操作变烦。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteRepoActionSheet(
    repo: Repo,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onRename: (String) -> Unit,
    onToggleVisibility: (Boolean) -> Unit,
) {
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (repo.private) PrivateLock()
                    Text(
                        repo.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    repo.fullName + (if (repo.private) " · 私有" else " · 公开"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(8.dp))
            Divider()

            SheetAction("重命名") { showRename = true }
            Divider(Modifier.padding(horizontal = 20.dp))
            SheetAction(
                label = if (repo.private) "改为公开" else "改为私有",
                subtitle = if (repo.private) {
                    "任何人都能看到这个仓库"
                } else {
                    "仅你和指定协作者可见"
                },
            ) { onToggleVisibility(!repo.private) }
            Divider(Modifier.padding(horizontal = 20.dp))
            SheetAction(
                label = "删除仓库",
                subtitle = "永久删除，无法恢复",
                danger = true,
            ) { showDelete = true }
        }
    }

    if (showRename) {
        RenameRepoDialog(
            repo = repo,
            onDismiss = { showRename = false },
            onConfirm = { newName ->
                showRename = false
                onRename(newName)
            },
        )
    }

    if (showDelete) {
        DeleteRepoDialog(
            repo = repo,
            onDismiss = { showDelete = false },
            onConfirm = {
                showDelete = false
                onDelete()
            },
        )
    }
}

/**
 * 重命名对话框。
 *
 * 输入层就过滤非法字符（与创建仓库同一套规则），
 * 实时显示"仓库地址会变成什么"—— 用户最关心的是旧地址会不会失效。
 */
@Composable
private fun RenameRepoDialog(
    repo: Repo,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(repo.name) }

    val owner = repo.fullName.substringBefore('/')
    val trimmed = name.trim()
    val error = when {
        trimmed.isEmpty() -> "请输入仓库名称"
        trimmed == repo.name -> null // 没改，禁用确认即可
        trimmed.length > 100 -> "不能超过 100 个字符"
        else -> null
    }
    val canSubmit = trimmed.isNotEmpty() && trimmed != repo.name && error == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名仓库") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { raw ->
                        name = raw.filter { it.isAsciiRepoNameChar() }.take(100)
                    },
                    label = { Text("仓库名称") },
                    singleLine = true,
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    error ?: "只能使用字母、数字以及 . _ -",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (error != null) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (canSubmit) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "新地址：$owner/$trimmed",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                Spacer(Modifier.height(12.dp))
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        "改名后旧地址 $repo.fullName 会失效，\n" +
                            "已有的克隆和自动配置需要改成新地址。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(trimmed) }, enabled = canSubmit) { Text("重命名") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * 删除确认。
 *
 * 要求用户**手打仓库名**才能删 —— 这不是刁难：
 * 删仓库不可恢复，误触一次代价是整份代码没了。
 * 打字强制用户看清自己选的是哪个仓库。
 */
@Composable
private fun DeleteRepoDialog(
    repo: Repo,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    var typed by remember { mutableStateOf("") }
    val matched = typed.trim() == repo.name

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除仓库？") },
        text = {
            Column {
                Text(repo.fullName, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "仓库及其全部提交、分支、Issues、Wiki 都会被永久删除，" +
                        "这个操作无法撤销。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text("输入 ${repo.name} 以确认") },
                    singleLine = true,
                    isError = typed.isNotEmpty() && !matched,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = matched) {
                Text("永久删除", color = if (matched) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** ASCII 字母、数字、. _ - （与创建仓库同一套规则） */
private fun Char.isAsciiRepoNameChar(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' ||
        this == '.' || this == '_' || this == '-'
