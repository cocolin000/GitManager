package com.gitmanager.ui

import androidx.compose.runtime.*
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gitmanager.data.TokenStore
import com.gitmanager.github.Issue
import com.gitmanager.github.Repo

/**
 * Issue 功能的容器：负责列表 ↔ 详情的切换和对话框。
 *
 * ## 为什么要有这一层
 * [IssueListScreen] 和 [IssueDetailScreen] 都是纯展示组件（只接收状态和回调），
 * 这样它们能被单独预览和测试。导航、对话框开关、ViewModel 生命周期
 * 这些"胶水"集中在这里，避免散进各个展示组件。
 *
 * ## 为什么详情用局部状态而不是再开一个 ViewModel
 * 详情只是"当前看哪一条"。放进 ViewModel 会增加一个状态字段和对应的
 * 清理逻辑，而它本质上是一次性的 UI 选择，和滚动位置同级。
 */
@Composable
fun IssueHost(
    repo: Repo,
    tokenStore: TokenStore,
    onClose: () -> Unit,
) {
    // key 里带 repo.id：切换仓库时换一个 ViewModel 实例，
    // 否则会看到上一个仓库的 issue
    val vm: IssueViewModel = viewModel(
        key = "issues-${repo.id}",
        factory = viewModelFactory {
            initializer {
                IssueViewModel(
                    owner = repo.owner?.login.orEmpty().ifBlank {
                        repo.fullName.substringBefore('/')
                    },
                    repo = repo.name,
                    tokenProvider = { tokenStore.token() },
                )
            }
        },
    )

    val listState by vm.list.collectAsState()
    val detailState by vm.detail.collectAsState()

    // null = 列表页；非空 = 正在看这一条
    var openedNumber by remember { mutableStateOf<Int?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    // 创建失败的提示。失败时对话框要留着（用户写的内容不能丢），
    // 所以错误显示在对话框里而不是关掉它去弹 Snackbar
    var createError by remember { mutableStateOf<String?>(null) }
    // 正在编辑 / 待删除的 issue
    var editing by remember { mutableStateOf<Issue?>(null) }
    var deleting by remember { mutableStateOf<Issue?>(null) }

    val opened = openedNumber
    if (opened == null) {
        IssueListScreen(
            repoFullName = repo.fullName,
            state = listState,
            onBack = onClose,
            onRefresh = vm::refresh,
            onFilter = vm::setFilter,
            onOpen = { n ->
                openedNumber = n
                vm.openDetail(n)
            },
            onCreate = { showCreate = true },
            onLoadMore = vm::loadMore,
            onConsumeMessage = vm::consumeListMessage,
        )
    } else {
        IssueDetailScreen(
            state = detailState,
            // 写权限按"有 token 就显示按钮"处理：真正的裁决在服务端。
            // 提前隐藏反而会让有权限的用户（比如组织管理员）看不到入口。
            canWrite = true,
            onBack = { openedNumber = null },
            onEdit = { editing = it },
            onToggleState = { issue, open -> vm.setState(issue.number, open) },
            onDelete = { deleting = it },
            onConsumeMessage = vm::consumeDetailMessage,
        )
    }

    if (showCreate) {
        IssueEditorDialog(
            editing = null,
            busy = false,
            errorText = createError,
            onDismiss = { showCreate = false; createError = null },
            onSubmit = { title, body ->
                vm.createIssue(title, body) { ok, msg, number ->
                    if (ok) {
                        showCreate = false
                        // 创建成功直接进详情：用户刚写完肯定想看结果
                        if (number != null) {
                            openedNumber = number
                            vm.openDetail(number)
                        }
                    } else {
                        // 失败留在对话框：用户写的内容不能丢
                        createError = msg
                    }
                }
            },
        )
    }

    editing?.let { issue ->
        // 编辑对话框的初始值来自详情页的最新状态
        val current = (detailState as? IssueDetailState.Loaded)?.issue ?: issue
        IssueEditorDialog(
            editing = current,
            busy = (detailState as? IssueDetailState.Loaded)?.busy == true,
            onDismiss = { editing = null },
            onSubmit = { title, body ->
                vm.updateIssue(current.number, title, body)
                editing = null
            },
        )
    }

    deleting?.let { issue ->
        DeleteIssueDialog(
            issue = issue,
            busy = false,
            onDismiss = { deleting = null },
            onConfirm = {
                val n = issue.number
                deleting = null
                vm.deleteIssue(n) { ok, _ ->
                    if (ok) {
                        // 删掉的正是当前看的那条，退回列表
                        if (openedNumber == n) openedNumber = null
                    }
                }
            },
        )
    }
}
