package com.gitmanager.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gitmanager.github.Repo

/**
 * 远端仓库列表内容（不含顶栏）。
 *
 * 顶栏与退出登录已上移到 MainActivity 的 Scaffold —— 底栏 Tab 切换时
 * 顶栏要保持稳定，不能让每个 Tab 各自实现一套 TopAppBar。
 */
@Composable
fun RepoScreenContent(
    state: RepoListState,
    onReload: () -> Unit,
    onLoadMore: () -> Unit,
    onRepoClick: (Repo) -> Unit,
    onRelogin: () -> Unit,
    onRepoLongClick: (Repo) -> Unit = {},
) {

    Box(Modifier.fillMaxSize()) {
            when (state) {
                RepoListState.Loading -> {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }

                is RepoListState.Empty -> {
                    Column(
                        Modifier.align(Alignment.Center).padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(state.reason)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = onReload) { Text("刷新") }
                    }
                }

                is RepoListState.Error -> {
                    Column(
                        Modifier.align(Alignment.Center).padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(state.message, style = MaterialTheme.typography.titleMedium)
                        state.hint?.let {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                        Spacer(Modifier.height(20.dp))
                        if (state.needsRelogin) {
                            Button(onClick = onRelogin) { Text("重新登录") }
                        } else {
                            Button(onClick = onReload) { Text("重试") }
                        }
                    }
                }

            is RepoListState.Loaded -> {
                RepoList(state, onLoadMore, onRepoClick, onRepoLongClick)
            }
        }
    }
}

@Composable
private fun RepoList(
    state: RepoListState.Loaded,
    onLoadMore: () -> Unit,
    onRepoClick: (Repo) -> Unit,
    onRepoLongClick: (Repo) -> Unit,
) {
    val listState = rememberLazyListState()

    // 滚动到接近底部时自动加载下一页
    LaunchedEffect(listState, state.repos.size) {
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        if (state.hasMore && !state.loadingMore && lastVisible >= state.repos.size - 3) {
            onLoadMore()
        }
    }

    LazyColumn(state = listState, contentPadding = PaddingValues(12.dp)) {
        items(state.repos, key = { it.id }) { repo ->
            RemoteRepoCard(
                repo = repo,
                onClick = { onRepoClick(repo) },
                onLongClick = { onRepoLongClick(repo) },
            )
        }
        if (state.loadingMore) {
            item {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
}

@Composable
private fun RemoteRepoCard(
    repo: Repo,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    RepoCard(
        title = repo.name,
        subtitle = repo.description,
        leadingIcon = if (repo.private) ({ PrivateLock() }) else null,
        trailingText = repo.language,
        onClick = onClick,
        onLongClick = onLongClick,
        stats = {
            StatText("★", repo.stars)
            StatText("⑂", repo.forks)
            StatText("!", repo.openIssues)
            MetaText(repo.defaultBranch)
        },
    )
}

