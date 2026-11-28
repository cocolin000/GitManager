package com.gitmanager.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gitmanager.github.Repo
import java.io.File

/**
 * Clone 对话框。
 *
 * 两种入口合一：
 *  1. 从「我的仓库」列表里点一个 —— 省去手打地址，且不会拼错
 *  2. 手动输入链接 —— 支持别人的仓库、私有部署、本地镜像
 *
 * 为什么不做成 Tab 切换而是"一个输入框 + 上方列表"：
 * 选列表项的动作等价于"把地址填进输入框"，用切换 Tab 会让
 * "我想 clone 刚才列表里看到那个"变成两步（切 Tab + 找）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloneDialog(
    remoteRepos: List<Repo>,
    defaultParent: File,
    onDismiss: () -> Unit,
    onClone: (url: String, parentDir: File, name: String?) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    // 名称是否由用户手动改过：改过就不再跟着地址自动变
    var nameTouched by remember { mutableStateOf(false) }
    var parentDir by remember { mutableStateOf(defaultParent) }
    var showDirPicker by remember { mutableStateOf(false) }
    var repoPickerOpen by remember { mutableStateOf(true) }

    // 地址变化时自动推导仓库名
    LaunchedEffect(url) {
        if (!nameTouched) {
            name = url.trim().substringAfterLast('/').removeSuffix(".git")
        }
    }

    val validUrl = com.gitmanager.git.GitRemote.normalizeUrl(url) != null
    val canSubmit = validUrl && name.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clone 仓库") },
        text = {
            Column(Modifier.heightIn(max = 460.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("仓库地址") },
                    placeholder = { Text("owner/repo 或 https://…") },
                    singleLine = true,
                    isError = url.isNotBlank() && !validUrl,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (url.isNotBlank() && !validUrl) {
                    Text(
                        "地址无法识别。支持 owner/repo、https://… 、git@host:owner/repo",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        nameTouched = true
                        name = it.filter { c -> !c.isWhitespace() }
                    },
                    label = { Text("本地目录名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(8.dp))
                // 目标位置：给用户看得见、能改
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth().clickable { showDirPicker = true },
                ) {
                    Column(Modifier.padding(10.dp)) {
                        Text(
                            "克隆到",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            File(parentDir, name.ifBlank { "…" }).path,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // 远端仓库快捷选择：只在有登录且列表非空时显示
                if (remoteRepos.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth().clickable { repoPickerOpen = !repoPickerOpen },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "从我的仓库选择",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            if (repoPickerOpen) "收起" else "展开",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (repoPickerOpen) {
                        Spacer(Modifier.height(4.dp))
                        LazyColumn(Modifier.heightIn(max = 180.dp)) {
                            items(remoteRepos, key = { it.id }) { r ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable {
                                            // clone_url 是 API 直接给的完整地址；
                                            // 万一缺了就用 fullName 拼，别留空
                                            url = r.cloneUrl
                                                ?: "https://github.com/${r.fullName}"
                                            nameTouched = false
                                        }
                                        .padding(vertical = 8.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            r.name,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (r.private) {
                                            Text(
                                                "私有",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    val thisUrl = r.cloneUrl
                                        ?: "https://github.com/${r.fullName}"
                                    if (url.trim() == thisUrl) {
                                        Text(
                                            "已选",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onClone(url.trim(), parentDir, name.trim().ifBlank { null })
                },
                enabled = canSubmit,
            ) { Text("克隆") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )

    if (showDirPicker) {
        DirPickerDialog(
            title = "选择克隆到哪个目录",
            confirmText = "使用此目录",
            onDismiss = { showDirPicker = false },
            onConfirm = { dir ->
                showDirPicker = false
                parentDir = dir
            },
        )
    }
}

/**
 * clone 进行中 / 结束后的提示。
 *
 * 进行中不提供取消按钮：JGit 的 clone 没有干净的取消点，
 * 强行中断会留下半个 .git。给一个按不动的取消按钮比没有更糟。
 */
@Composable
fun CloneProgressDialog(
    state: CloneState,
    onDismiss: () -> Unit,
) {
    if (state.running) {
        AlertDialog(
            onDismissRequest = {}, // 进行中不允许点外面关闭
            title = { Text("正在克隆") },
            text = {
                Column {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "大仓库可能需要几分钟，请保持网络连接。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {},
        )
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(if (state.success == true) "克隆完成" else "克隆失败")
            },
            text = { Text(state.message) },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text("好") }
            },
        )
    }
}
