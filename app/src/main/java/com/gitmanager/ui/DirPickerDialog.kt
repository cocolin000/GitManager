package com.gitmanager.ui

import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File

/**
 * 目录选择器。
 *
 * 为什么自己写而不用 SAF（ACTION_OPEN_DOCUMENT_TREE）：
 * SAF 返回的是 content:// URI，**拿不到真实文件路径**，
 * 而 JGit 必须在真实路径上创建 .git/objects 并做随机读写。
 * 所以这里用全文件访问权限走传统 File 遍历。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DirPickerDialog(
    title: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: (File) -> Unit,
) {
    // 起始目录固定为外部存储根。没有权限时这里会列出空列表，
    // 由外层先做权限引导。
    var current by remember { mutableStateOf(Environment.getExternalStorageDirectory()) }

    val entries: List<File> = remember(current) {
        runCatching {
            current.listFiles()
                ?.filter { !it.name.startsWith(".") }
                ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                ?: emptyList()
        }.getOrDefault(emptyList())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                // 当前路径 + 返回上级
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (current.parentFile != null) {
                        IconButton(onClick = {
                            current.parentFile?.let { current = it }
                        }) {
                            Icon(Icons.Default.ArrowBack, contentDescription = "上一级", Modifier.size(18.dp))
                        }
                    }
                    Text(
                        current.absolutePath,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                Divider(Modifier.padding(vertical = 6.dp))

                LazyColumn(Modifier.weight(1f)) {
                    items(entries) { f ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(
                                    MaterialTheme.colorScheme.surface,
                                    RoundedCornerShape(8.dp),
                                )
                                // 单击：目录进入下一层；文件仅选中（这里主要选目录，
                                // 文件不可选，避免用户误把某个文件当仓库）
                                .clickable {
                                    if (f.isDirectory) current = f
                                }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (f.isDirectory) {
                                Icon(
                                    Icons.Default.Place,
                                    contentDescription = null,
                                    Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    f.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                // 是 git 仓库的目录给个标识，帮助用户快速识别
                                if (GitRepoBadge.isRepo(f)) {
                                    Text(
                                        "git",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            } else {
                                Spacer(Modifier.width(24.dp))
                                Text(
                                    f.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    "当前目录：${current.name.ifEmpty { "/" }}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(current) }) { Text(confirmText) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 隔一层间接，避免 UI 直接依赖 core-git 的类名（便于以后替换实现） */
private object GitRepoBadge {
    fun isRepo(f: File): Boolean = com.gitmanager.git.GitRepo.isRepo(f)
}
