package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gitmanager.github.Commit

/**
 * 提交列表（图6）。
 *
 * 每条：提交说明（最多两行）+ 「作者 撰写」+ 右侧相对时间。
 * 点开是已有的改动详情（CommitDetailSheet），复用原逻辑不重写。
 *
 * 右侧时间用 relative：用户判断「这条改动是不是我看过的那个」时，
 * "2 年前"比 "2023-11-27" 更快建立时间感。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommitsScreen(
    repoName: String,
    branch: String,
    ui: RepoDetailUi,
    onBack: () -> Unit,
    onOpenCommit: (String) -> Unit,
    onCloseCommit: () -> Unit,
    onSelectBranch: (String) -> Unit,
    onRetry: () -> Unit,
) {
    // 子页面必须接管返回键，否则按返回会直接退出整个仓库详情（规范附录 H.3）。
    //
    // 弹窗那一层不需要在这里注册 BackHandler：ModalBottomSheet 是独立的
    // Dialog 窗口，内部自带返回处理（API 34+ 还支持 predictive back 手势），
    // 会自己消费返回事件并回调 onDismissRequest。
    // 再注册一个会与之竞争 —— 规范附录 H.9 明确禁止弹窗额外注册 BackHandler。
    BackHandler(enabled = true) { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            repoName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text("提交", maxLines = 1)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // 分支切换放在顶部：提交列表永远是「某个分支的提交」
            BranchStrip(
                branches = ui.branches,
                selected = branch,
                onSelect = onSelectBranch,
            )
            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            when (val c = ui.commits) {
                SectionState.Loading -> CenterLoading()
                is SectionState.Failed -> CenterError(c.message, onRetry)
                is SectionState.Ready -> {
                    if (c.value.isEmpty()) {
                        Box(
                            Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "这个分支还没有提交",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(c.value, key = { it.sha }) { commit ->
                                CommitListRow(commit) { onOpenCommit(commit.sha) }
                            }
                        }
                    }
                }
            }
        }
    }

    // 提交改动的弹窗必须挂在本页面（真实 bug 的修复点）：
    // openedSha 是提升在共享 ui 里的状态，若页面不渲染 sheet，
    // 点击提交就只改状态、看不到任何反馈，退回详情页才"补"出弹窗。
    CommitDetailHost(
        ui = ui,
        onCloseCommit = onCloseCommit,
        onOpenCommit = onOpenCommit,
    )
}

/**
 * 提交行。
 *
 * 与详情页原来的 CommitRow 区别：时间放右侧对齐（图6 的样式），
 * 并且明确显示「撰写」而不是把作者和时间挤在一行小字里。
 */
@Composable
private fun CommitListRow(commit: Commit, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                commit.summary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 提交人头像用首字母圆点：只为区分作者，不值得为图标引图片加载
                Box(
                    Modifier
                        .size(16.dp)
                        .background(
                            MaterialTheme.colorScheme.secondaryContainer,
                            RoundedCornerShape(3.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        commit.authorName.take(1).uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    "${commit.authorName} 撰写",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(
            TimeFormat.relative(commit.commit?.author?.date)
                ?: TimeFormat.absolute(commit.commit?.author?.date)
                ?: "",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
}

/** 分支横向选择条。*/
@Composable
private fun BranchStrip(
    branches: SectionState<List<com.gitmanager.github.Branch>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    val list = (branches as? SectionState.Ready)?.value.orEmpty()
    if (list.isEmpty()) return
    val scrollState = rememberScrollState()
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(state = rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        list.forEach { b ->
            val isSel = b.name == selected
            Box(
                Modifier
                    .background(
                        if (isSel) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        RoundedCornerShape(14.dp),
                    )
                    .clickable { onSelect(b.name) }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                Text(
                    b.name,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSel) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}
