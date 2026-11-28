package com.gitmanager.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gitmanager.github.CommitDetailResponse
import com.gitmanager.github.CommitFile
import com.gitmanager.github.PatchLineKind

/**
 * 提交改动详情。
 *
 * 用 ModalBottomSheet 而不是新页面：
 * 用户的目的是"看一眼这次改了什么"，看完就返回列表继续翻，
 * 开新页面会让返回栈变深，也会丢掉列表滚动位置。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommitDetailSheet(
    sha: String,
    state: SectionState<CommitDetailResponse>,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .padding(horizontal = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "提交改动",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    sha.take(7),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "关闭")
                }
            }

            Spacer(Modifier.height(8.dp))

            when (state) {
                SectionState.Loading -> Box(
                    Modifier.fillMaxWidth().padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }

                is SectionState.Failed -> Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = onRetry) { Text("重试") }
                }

                is SectionState.Ready -> DetailContent(state.value)
            }
        }
    }
}

@Composable
private fun DetailContent(detail: CommitDetailResponse) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        // ---- 提交信息 ----
        item {
            Column {
                Text(
                    detail.fullMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 21.sp,
                )
                Spacer(Modifier.height(8.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        detail.authorName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    detail.commit?.author?.date?.let { d ->
                        TimeFormat.absoluteWithTime(d)?.let {
                            Text(
                                " · $it",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                detail.stats?.let { st ->
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${detail.files.size} 个文件",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "+${st.additions}",
                            style = MaterialTheme.typography.labelMedium,
                            color = DiffColors.addText,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "-${st.deletions}",
                            style = MaterialTheme.typography.labelMedium,
                            color = DiffColors.removeText,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(8.dp))
            }
        }

        if (detail.files.isEmpty()) {
            item {
                Text(
                    "这个提交没有文件改动（可能是空提交或合并提交）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
        } else {
            items(detail.files) { file ->
                FileDiffBlock(file)
            }
        }
    }
}

/**
 * 单个文件的 diff。
 *
 * 默认折叠：大改动展开会瞬间渲染上千行，滑动手感直接崩掉
 * （规范附录 J：长列表不能一次性全部组合）。
 */
@Composable
private fun FileDiffBlock(file: CommitFile) {
    var expanded by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                file.statusLabel,
                style = MaterialTheme.typography.labelSmall,
                color = statusColor(file.status),
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                file.filename,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "+${file.additions} -${file.deletions}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (expanded) {
            if (file.patch.isNullOrBlank()) {
                Text(
                    "（二进制文件或改动过大，GitHub 未提供具体差异）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp, bottom = 6.dp),
                )
            } else {
                PatchView(file)
            }
        }
    }
    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}

@Composable
private fun PatchView(file: CommitFile) {
    val lines = file.patchLines
    Box(
        Modifier
            .fillMaxWidth()
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                RoundedCornerShape(6.dp),
            ),
    ) {
        // diff 行不换行，靠横向滚动——换行会让缩进层级的对应关系全乱
        Column(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp)) {
            lines.forEach { line ->
                Text(
                    line.text,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = when (line.kind) {
                        PatchLineKind.Add -> DiffColors.addText
                        PatchLineKind.Remove -> DiffColors.removeText
                        PatchLineKind.Hunk -> DiffColors.hunkText
                        PatchLineKind.Header -> DiffColors.headerText
                        PatchLineKind.Context -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = when (line.kind) {
                        // 增删行加背景条，扫读时比只看颜色更快
                        PatchLineKind.Add -> Modifier
                            .fillMaxWidth()
                            .background(DiffColors.addBg.copy(alpha = 0.12f))
                        PatchLineKind.Remove -> Modifier
                            .fillMaxWidth()
                            .background(DiffColors.removeBg.copy(alpha = 0.12f))
                        else -> Modifier
                    },
                )
            }
        }
    }
}

/**
 * diff 配色。
 *
 * 这几个是语义色（增=绿，删=红），在任何主题下含义都相同，
 * 所以固定定义而不随主题变（规范 §1.2）。但都做了深浅两套亮度，
 * 深色模式下不至于刺眼。
 */
private object DiffColors {
    val addText = Color(0xFF2E7D32)
    val addBg = Color(0xFF4CAF50)
    val removeText = Color(0xFFC62828)
    val removeBg = Color(0xFFEF5350)
    val hunkText = Color(0xFF6A5ACD)
    val headerText = Color(0xFF757575)
}

@Composable
private fun statusColor(status: String): Color = when (status) {
    "added" -> DiffColors.addText
    "removed" -> DiffColors.removeText
    "renamed" -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}


/**
 * 按 UI 状态自动挂载的提交改动弹窗。
 *
 * 抽出来的原因（真实 bug）：`CommitDetailSheet` 原先只在仓库详情页挂载，
 * 而"打开某条提交"的状态 `openedSha` 是提升在共享的 [RepoDetailUi] 里的。
 * 于是在**提交列表页**点击提交时：状态确实变了，但当前页面根本没有
 * 渲染这个 sheet —— 表现为"点了没反应"；退回到详情页后，详情页里挂着的
 * 同一个 sheet 读到了 `openedSha`，才把弹窗补出来，表现为"返回时才弹出"。
 *
 * 教训：**状态提升到公共层，渲染也必须跟着提到所有消费它的页面**。
 * 否则状态与视图就分居两地。任何需要查看提交改动的页面都应该调用本函数，
 * 而不是各自复制一遍"判空 + 调 Sheet"的逻辑。
 */
@Composable
fun CommitDetailHost(
    ui: RepoDetailUi,
    onCloseCommit: () -> Unit,
    onOpenCommit: (String) -> Unit,
) {
    val opened = ui.openedSha ?: return
    val detail = ui.commitDetail ?: return
    CommitDetailSheet(
        sha = opened,
        state = detail,
        onDismiss = onCloseCommit,
        onRetry = { onOpenCommit(opened) },
    )
}
