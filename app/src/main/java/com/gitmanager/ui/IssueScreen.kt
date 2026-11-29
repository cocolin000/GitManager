package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gitmanager.github.Issue

/**
 * Issue 列表。
 *
 * 交互按手机场景设计：点一条进详情，右上角新建。
 * 状态筛选用 FilterChip 而不是下拉 —— 只有三个选项，全摊开比藏起来快。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IssueListScreen(
    repoFullName: String,
    state: IssueListState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onFilter: (IssueFilter) -> Unit,
    onOpen: (Int) -> Unit,
    onCreate: () -> Unit,
    onLoadMore: () -> Unit,
    onConsumeMessage: () -> Unit,
) {
    BackHandler(enabled = true) { onBack() }

    val snackbar = remember { SnackbarHostState() }
    val loaded = state as? IssueListState.Loaded
    LaunchedEffect(loaded?.message) {
        loaded?.message?.let {
            snackbar.showSnackbar(it)
            onConsumeMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Issues", style = MaterialTheme.typography.titleMedium)
                        Text(
                            repoFullName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onCreate,
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("新建") },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // 筛选条常驻：切换 open/closed 是高频操作
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IssueFilter.entries.forEach { f ->
                    FilterChip(
                        selected = (loaded?.filter ?: IssueFilter.Open) == f,
                        onClick = { onFilter(f) },
                        label = { Text(f.label) },
                    )
                }
            }

            when (state) {
                is IssueListState.Loading -> Box(
                    Modifier.fillMaxSize(), contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator() }

                is IssueListState.Error -> IssueErrorView(
                    state = state,
                    onRetry = onRefresh,
                )

                is IssueListState.Loaded -> {
                    if (state.issues.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    when (state.filter) {
                                        IssueFilter.Open -> "没有打开的 issue"
                                        IssueFilter.Closed -> "没有已关闭的 issue"
                                        IssueFilter.All -> "这个仓库还没有 issue"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Spacer(Modifier.height(8.dp))
                                TextButton(onClick = onCreate) { Text("新建一个") }
                            }
                        }
                    } else {
                        // 用 remember(state.filter) 作 key：切换筛选时重建
                        // 滚动状态，避免停在越界位置（列表长度变了）
                        val listState = key(state.filter) { rememberLazyListState() }
                        // 滚到底自动翻页：issue 列表很少会去主动点"加载更多"。
                        // 用 layoutInfo.totalItemsCount 而不是外层的 issues.size：
                        // remember 无 key 时闭包会捕获第一次组合的 state，
                        // 列表变长后那个 size 永远是旧值，翻页就失效了。
                        val shouldLoadMore by remember {
                            derivedStateOf {
                                val info = listState.layoutInfo
                                val last = info.visibleItemsInfo.lastOrNull()
                                    ?: return@derivedStateOf false
                                last.index >= info.totalItemsCount - 3
                            }
                        }
                        LaunchedEffect(shouldLoadMore, state.hasMore, state.loadingMore) {
                            if (shouldLoadMore && state.hasMore && !state.loadingMore) onLoadMore()
                        }
                        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 88.dp)) {
                            items(state.issues, key = { it.number }) { issue ->
                                IssueRow(issue) { onOpen(issue.number) }
                                Divider(Modifier.padding(horizontal = 16.dp))
                            }
                            if (state.loadingMore) {
                                item {
                                    Box(
                                        Modifier.fillMaxWidth().padding(16.dp),
                                        contentAlignment = Alignment.Center,
                                    ) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IssueRow(issue: Issue, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // 开/关状态用颜色区分：这是列表里最重要的一个信息
        Icon(
            if (issue.isOpen) Icons.Default.Check else Icons.Default.Close,
            contentDescription = if (issue.isOpen) "打开" else "已关闭",
            tint = if (issue.isOpen) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp).padding(top = 2.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                issue.oneLineTitle.ifBlank { "（无标题）" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "#${issue.number}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                issue.user?.login?.let {
                    Text(
                        " · $it",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (issue.commentCount > 0) {
                    Text(
                        " · ${issue.commentCount} 条评论",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (issue.labels.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // 只展示前 3 个：手机上再多会换行挤掉标题
                    issue.labels.take(3).forEach { label ->
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = CircleShape,
                        ) {
                            Text(
                                label.name,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IssueErrorView(state: IssueListState.Error, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp),
        ) {
            Text(state.title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                state.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onRetry) { Text("重试") }
        }
    }
}

/**
 * Issue 详情。
 *
 * 正文与评论都是 Markdown 原文，这里按纯文本显示 —— 仓库里没有 Markdown
 * 渲染器，为了这个功能引入一个渲染库（体积 + 安全面）不划算。
 * 原文至少是准确的，links 用系统浏览器兜底。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IssueDetailScreen(
    state: IssueDetailState,
    canWrite: Boolean,
    onBack: () -> Unit,
    onEdit: (Issue) -> Unit,
    onToggleState: (Issue, Boolean) -> Unit,
    onDelete: (Issue) -> Unit,
    onConsumeMessage: () -> Unit,
) {
    BackHandler(enabled = true) { onBack() }

    val snackbar = remember { SnackbarHostState() }
    val loaded = state as? IssueDetailState.Loaded
    LaunchedEffect(loaded?.message) {
        loaded?.message?.let {
            snackbar.showSnackbar(it)
            onConsumeMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        loaded?.issue?.let { "#${it.number}" } ?: "Issue",
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    val issue = loaded?.issue
                    if (issue != null && canWrite) {
                        TextButton(onClick = { onEdit(issue) }, enabled = !loaded.busy) {
                            Text("编辑")
                        }
                        TextButton(onClick = { onDelete(issue) }, enabled = !loaded.busy) {
                            Text("删除", color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
            )
        },
    ) { padding ->
        when (state) {
            is IssueDetailState.Loading -> Box(
                Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }

            is IssueDetailState.Error -> Box(
                Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(state.title, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        state.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            is IssueDetailState.Loaded -> {
                val issue = state.issue
                Column(
                    Modifier.padding(padding).fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                ) {
                    Text(
                        issue.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            color = if (issue.isOpen) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                            shape = CircleShape,
                        ) {
                            Text(
                                if (issue.isOpen) "打开" else "已关闭",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            buildString {
                                append(issue.user?.login ?: "未知")
                                append(" 创建")
                                issue.commentCount.takeIf { it > 0 }?.let { append(" · $it 条评论") }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Spacer(Modifier.height(16.dp))
                    if (issue.body.isNullOrBlank()) {
                        Text(
                            "（没有正文）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        // body 是跨模块声明的属性，编译器无法智能转换 null，
                        // 必须先落到局部变量
                        val bodyText = issue.body.orEmpty()
                        SelectionContainer {
                            Text(bodyText, style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    if (canWrite) {
                        Spacer(Modifier.height(20.dp))
                        OutlinedButton(
                            onClick = { onToggleState(issue, !issue.isOpen) },
                            enabled = !state.busy,
                        ) {
                            Text(if (issue.isOpen) "关闭这个 issue" else "重新打开")
                        }
                    }

                    if (state.comments.isNotEmpty()) {
                        Spacer(Modifier.height(24.dp))
                        Divider()
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "评论 ${state.comments.size}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Spacer(Modifier.height(8.dp))
                        state.comments.forEach { c ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            ) {
                                Column(Modifier.padding(10.dp)) {
                                    Text(
                                        c.user?.login ?: "未知" +
                                            if (c.isEdited) "（已编辑）" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        c.body.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
