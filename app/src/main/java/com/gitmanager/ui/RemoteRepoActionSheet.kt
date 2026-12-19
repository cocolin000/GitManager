package com.gitmanager.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gitmanager.github.PagesApi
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
 *
 * @param canDeleteRepo 当前 token 是否具备 delete_repo 权限。
 *   true/false 为确定结论， 表示无法判断（PAT 登录拿不到 scope），
 *   此时不拦用户，交给服务端裁决。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteRepoActionSheet(
    repo: Repo,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onRename: (String) -> Unit,
    onToggleVisibility: (Boolean) -> Unit,
    onSetDefaultBranch: (String) -> Unit = {},
    /** 打开这个仓库的 issue 列表 */
    onOpenIssues: () -> Unit = {},
    /** 打开「部署页面」（GitHub Pages 配置）*/
    onDeploy: () -> Unit = {},
    canDeleteRepo: Boolean? = null,
    loadBranches: suspend () -> List<String> = { emptyList() },
) {
    var showRename by remember { mutableStateOf(false) }
    var showDeployBlocked by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var showDefaultBranch by remember { mutableStateOf(false) }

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
                label = "默认分支",
                subtitle = "当前 ${repo.defaultBranch}",
            ) { showDefaultBranch = true }
            Divider(Modifier.padding(horizontal = 20.dp))
            SheetAction(
                label = "Issues",
                subtitle = if (repo.openIssues > 0) "${repo.openIssues} 个打开" else "暂无打开的 issue",
            ) { onOpenIssues() }
            Divider(Modifier.padding(horizontal = 20.dp))
            // 私有仓库直接不给入口 —— 免费账号的私有仓库不能用 Pages，
            // 真去请求会 403。副标题就把原因说出来，不让用户点进去才发现。
            SheetAction(
                label = "部署页面",
                subtitle = if (repo.private) {
                    "私有仓库不支持（免费账号）"
                } else {
                    "把 docs 目录发布成网页"
                },
                danger = false,
            ) {
                if (!PagesApi.canDeploy(repo.private)) {
                    showDeployBlocked = true
                } else {
                    onDeploy()
                }
            }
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
                subtitle = when (canDeleteRepo) {
                    false -> "当前登录缺少删除权限，需要重新授权"
                    else -> "永久删除，无法恢复"
                },
                danger = true,
            ) { showDelete = true }
        }
    }

    if (showDeployBlocked) {
        DeployBlockedDialog(
            repo = repo,
            onDismiss = { showDeployBlocked = false },
        )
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

    if (showDefaultBranch) {
        DefaultBranchDialog(
            current = repo.defaultBranch,
            loadBranches = loadBranches,
            onDismiss = { showDefaultBranch = false },
            onConfirm = { branch ->
                showDefaultBranch = false
                onSetDefaultBranch(branch)
            },
        )
    }

    if (showDelete) {
        DeleteRepoDialog(
            repo = repo,
            canDeleteRepo = canDeleteRepo,
            onDismiss = { showDelete = false },
            onConfirm = {
                showDelete = false
                onDelete()
            },
        )
    }
}

/**
 * 「私有仓库不能部署」的提示。
 *
 * 按官方文档，GitHub Free 账号的仓库**必须公开**才能用 Pages；
 * 真去请求会 403。与其让用户点进二级页再撞错，不如在这里直接说清楚。
 *
 * 不做成"入口禁用"的灰色按钮：禁用的按钮点不了，用户不知道为什么，
 * 会反复点然后以为 App 坏了。给出原因和出路更好。
 */
@Composable
private fun DeployBlockedDialog(
    repo: Repo,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("没有权限") },
        text = {
            Column {
                Text(repo.fullName, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "这是私有仓库。免费账号的私有仓库不能使用 GitHub Pages —— " +
                        "GitHub 要求这类仓库必须是公开的。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        "解决办法：先把仓库改成公开（本菜单里的「改为公开」），" +
                            "或者换一个公开仓库来部署。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        },
    )
}

/**
 * 选择默认分支。
 *
 * 分支列表从远端拉：**必须选已存在的分支**，手打会因为分支不存在被 GitHub
 * 以 422 拒绝，而 422 的报错信息对用户毫无帮助（"Validation Failed"）。
 */
@Composable
private fun DefaultBranchDialog(
    current: String,
    loadBranches: suspend () -> List<String>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var branches by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(null as String?) }

    LaunchedEffect(Unit) {
        loading = true
        error = null
        try {
            branches = loadBranches()
        } catch (e: Exception) {
            error = e.message ?: "加载分支失败"
        } finally {
            loading = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("默认分支") },
        text = {
            Column {
                when {
                    loading -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("正在加载分支…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    error != null -> {
                        Text(
                            error ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    branches.isEmpty() -> {
                        Text("这个仓库没有分支", style = MaterialTheme.typography.bodySmall)
                    }
                    else -> {
                        Text(
                            "克隆、PR 以及仓库首页都以默认分支为准。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                            branches.forEach { b ->
                                val selected = b == current
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = !selected) { onConfirm(b) }
                                        .padding(vertical = 10.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = selected, onClick = {
                                        if (!selected) onConfirm(b)
                                    })
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        b,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (selected) {
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            "当前",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                "改完默认分支后，本地已克隆的仓库不会自动跟着变，" +
                                    "需要自己拉取并切换分支。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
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
 *
 * 另外，删除仓库需要 `delete_repo` scope，它**不在** `repo` scope 里。
 * 如果本地已记录 scope 且不含它，就在这里直接说明并引导重新授权，
 * 而不是让用户打完仓库名、点了"永久删除"才收到 403。
 */
@Composable
private fun DeleteRepoDialog(
    repo: Repo,
    canDeleteRepo: Boolean?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    var typed by remember { mutableStateOf("") }
    val matched = typed.trim() == repo.name
    val lackingPermission = canDeleteRepo == false

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (lackingPermission) "缺少删除权限" else "删除仓库？") },
        text = {
            Column {
                if (lackingPermission) {
                    Text(repo.fullName, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "当前登录的授权里没有 delete_repo。GitHub 把删除仓库单独" +
                            "列为一项权限，普通的仓库读写权限（repo）不包含它。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            "解决办法：退出登录后重新授权，同意新增的删除权限；" +
                                "或者用带 delete_repo 的 Personal Access Token 登录。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                } else {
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
            }
        },
        confirmButton = {
            if (lackingPermission) {
                TextButton(onClick = onDismiss) { Text("知道了") }
            } else {
                TextButton(onClick = onConfirm, enabled = matched) {
                    Text("永久删除", color = if (matched) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        dismissButton = if (lackingPermission) {
            null
        } else {
            { TextButton(onClick = onDismiss) { Text("取消") } }
        },
    )
}

/** ASCII 字母、数字、. _ - （与创建仓库同一套规则） */
private fun Char.isAsciiRepoNameChar(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' ||
        this == '.' || this == '_' || this == '-'
