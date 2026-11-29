package com.gitmanager.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.gitmanager.github.Issue

/**
 * 新建 / 编辑 issue 的表单对话框。
 *
 * 新建和编辑共用一个组件：字段完全一样（标题、正文），差别只在
 * 初始值和按钮文案。写两份会让"以后给 issue 加字段"要改两处。
 *
 * 表单状态用 [rememberSaveable] 而不是 ViewModel：只在这一次输入里有意义，
 * 关掉就该消失。放 ViewModel 还要写清空逻辑，且旋转屏幕后可能复活一份
 * 已经提交过的草稿。
 */
@Composable
fun IssueEditorDialog(
    /** null = 新建；非空 = 编辑这一条。*/
    editing: Issue?,
    busy: Boolean,
    /** 上一次提交的失败原因。非空时显示在表单底部，表单本身保留。*/
    errorText: String? = null,
    onDismiss: () -> Unit,
    onSubmit: (title: String, body: String) -> Unit,
) {
    val isEdit = editing != null
    var title by rememberSaveable(editing?.number) {
        mutableStateOf(editing?.title.orEmpty())
    }
    var body by rememberSaveable(editing?.number) {
        mutableStateOf(editing?.body.orEmpty())
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (isEdit) "编辑 #${editing?.number}" else "新建 Issue") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("标题") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    // GitHub 对标题没有硬性长度限制，但列表里显示不下太长的。
                    // 这里不拦，只提示用户注意。
                    supportingText = { Text("${title.length} 字") },
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("正文（支持 Markdown 原文）") },
                    minLines = 6,
                    maxLines = 12,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!errorText.isNullOrBlank()) {
                    Text(
                        errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(title, body) },
                // 标题为空 GitHub 会 422，本地先拦住
                enabled = !busy && title.isNotBlank(),
            ) {
                Text(if (busy) "保存中…" else if (isEdit) "保存" else "创建")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}

/**
 * 删除确认。
 *
 * 为什么不用"输入名字确认"那种强校验：删 issue 的影响面比删仓库小得多
 * （不删代码、不影响他人环境），一多一步就会让人放弃使用。
 * 但仍然要确认 —— GitHub 删除 issue 不留回收站，不可恢复。
 */
@Composable
fun DeleteIssueDialog(
    issue: Issue,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("删除 #${issue.number}？") },
        text = {
            Column {
                Text(issue.oneLineTitle.ifBlank { "（无标题）" }, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                Text(
                    "删除后无法恢复，评论也会一起消失。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy) {
                Text(
                    if (busy) "删除中…" else "删除",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}
