package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gitmanager.github.PagesApi
import com.gitmanager.github.PagesSite

/**
 * 「部署页面」：配置 GitHub Pages。
 *
 * # 本页做什么、不做什么
 *
 * **只做配置，不做上传。** GitHub 的 Pages API 没有上传端点，它的作用是
 * 指定「用哪个分支的哪个目录当站点源」—— 文件必须已经在仓库里。
 *
 * 所以本页的核心是「告诉用户文件该放哪，然后帮他开一下开关」。
 *
 * # 为什么把指引写得这么啰嗦
 *
 * 用户最常见的失败不是"配置错了"，而是**放错了位置**：
 * 文件放在 public/、dist/、根目录的 app/ 下 —— 这些位置 Pages 都不认
 * （官方只允许 `/` 或 `/docs`）。结果就是站点启用了但打开 404，
 * 而界面上没有任何错误可以看。把规则明明白白写在最上面，比事后
 * 解释"为什么 404"要省事得多。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeployScreen(
    repoFullName: String,
    repoIsPrivate: Boolean,
    ui: DeployUi,
    onSelectBranch: (String) -> Unit,
    onSelectPath: (String) -> Unit,
    onEnable: () -> Unit,
    onUpdate: () -> Unit,
    onDisable: () -> Unit,
    onReload: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onDismissNotice: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(enabled = true, onBack = onBack)

    // 停用确认：站点会立刻 404，无法撤销 ——
    // 与删除仓库同等强度的确认（明确写出后果，不做文字输入）
    var showDisableConfirm by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("部署页面", fontWeight = FontWeight.SemiBold) },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())
        ) {
            // ---- 私有仓库：免费账号直接拦 ----
            //
            // 按官方文档，GitHub Free 账号的私有仓库**不能**使用 Pages，
            // 真去请求会 403。与其让用户配了半天再撞 403，
            // 不如进来就说清原因。
            if (!PagesApi.canDeploy(repoIsPrivate)) {
                NoPermissionCard(repoFullName)
                return@Column
            }

            when {
                ui.loading -> {
                    Row(
                        Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("正在读取站点状态…", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                ui.loadError != null -> {
                    ErrorCard(ui.loadError) { onReload() }
                }

                else -> {
                    HowToCard()
                    Spacer(Modifier.height(4.dp))
                    if (ui.deployed) {
                        DeployedCard(
                            site = ui.site!!,
                            ui = ui,
                            onOpenUrl = onOpenUrl,
                            onDisable = { showDisableConfirm = true },
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    SourcePickerCard(
                        ui = ui,
                        onSelectBranch = onSelectBranch,
                        onSelectPath = onSelectPath,
                        onEnable = onEnable,
                        onUpdate = onUpdate,
                    )
                    ui.error?.let { MessageCard(it, isError = true, onDismiss = onDismissNotice) }
                    ui.notice?.let { MessageCard(it, isError = false, onDismiss = onDismissNotice) }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }

    if (showDisableConfirm) {
        DisableConfirmDialog(
            repoFullName = repoFullName,
            onDismiss = { showDisableConfirm = false },
            onConfirm = {
                showDisableConfirm = false
                onDisable()
            },
        )
    }
}

/** 私有仓库不支持的说明（免费账号）。*/
@Composable
private fun NoPermissionCard(repoFullName: String) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                "没有权限",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "$repoFullName 是私有仓库。免费账号的私有仓库不能使用 GitHub Pages —— " +
                    "GitHub 要求这类仓库必须是公开的。",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "两个办法：把仓库改成公开（在上面的长按菜单里可以改），或者换一个公开仓库部署。",
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/** 「如何放置文件」指引 —— 本页最重要的内容。*/
@Composable
private fun HowToCard() {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                "文件该怎么放",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            HowToLine("1", "把网页文件（HTML、CSS、JS 等）提交到仓库的 docs 目录")
            HowToLine("2", "docs 目录里必须有一个 index.html，它会作为首页")
            HowToLine("3", "回到这里选好分支和目录，点「启用 Pages」")
            HowToLine("4", "等 1–2 分钟构建完成，就能用下面的地址访问")

            Spacer(Modifier.height(10.dp))
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    "注意：发布目录只能是 docs 或仓库根目录，其他位置（如 public、dist）" +
                        "GitHub 不支持。选根目录发布时，仓库的 README 会被当成首页渲染。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }
}

@Composable
private fun HowToLine(n: String, text: String) {
    Row(Modifier.padding(vertical = 3.dp)) {
        Text(
            "$n.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(18.dp),
        )
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}

/** 已部署时的状态展示：地址 + 构建状态 + 停用入口。*/
@Composable
private fun DeployedCard(
    site: PagesSite,
    ui: DeployUi,
    onOpenUrl: (String) -> Unit,
    onDisable: () -> Unit,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已启用",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    site.statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        site.isErrored -> MaterialTheme.colorScheme.error
                        site.isBuilding -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            site.htmlUrl?.let { url ->
                Spacer(Modifier.height(8.dp))
                Text(
                    url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { onOpenUrl(url) },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "点地址在浏览器中打开（站点是公开可访问的）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            site.source?.let { src ->
                Spacer(Modifier.height(8.dp))
                Text(
                    "当前发布源：${src.branch} · ${src.pathLabel}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (site.isErrored) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "构建失败。常见原因：目录里没有 index.html，或者文件里有 Jekyll 无法处理的语法。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onDisable, enabled = !ui.busy) {
                Text("停用 Pages", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** 发布源选择 + 启用/更新。*/
@Composable
private fun SourcePickerCard(
    ui: DeployUi,
    onSelectBranch: (String) -> Unit,
    onSelectPath: (String) -> Unit,
    onEnable: () -> Unit,
    onUpdate: () -> Unit,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                if (ui.deployed) "修改发布源" else "选择发布源",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )

            Spacer(Modifier.height(10.dp))
            Text("分支", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(4.dp))
            if (ui.branches.isEmpty()) {
                Text(
                    "没有读到分支列表，将使用默认分支 ${ui.branch}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Column(Modifier.selectableGroup()) {
                    ui.branches.take(MAX_BRANCH_ROWS).forEach { b ->
                        Row(
                            Modifier.fillMaxWidth().selectable(
                                selected = ui.branch == b,
                                onClick = { onSelectBranch(b) },
                            ).padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = ui.branch == b, onClick = null)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                b,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (ui.branches.size > MAX_BRANCH_ROWS) {
                        Text(
                            "还有 ${ui.branches.size - MAX_BRANCH_ROWS} 个分支未列出",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Text("发布目录", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(4.dp))
            Column(Modifier.selectableGroup()) {
                PathOption(PagesApi.DOCS_PATH, "docs 目录（推荐）", ui.path, onSelectPath)
                PathOption(PagesApi.ROOT_PATH, "仓库根目录", ui.path, onSelectPath)
            }

            Spacer(Modifier.height(10.dp))
            DirCheckRow(ui.dirCheck)

            Spacer(Modifier.height(14.dp))
            // 目录没内容**仍然允许**点启用：用户可能打算稍后提交文件。
            // 但上面的 DirCheckRow 已经把后果写明，不替他决定。
            val canSubmit = !ui.busy && ui.branch.isNotBlank()

            if (ui.deployed) {
                Button(
                    onClick = onUpdate,
                    enabled = canSubmit,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (ui.busy) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp), strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (ui.busy) "处理中…" else "更新配置")
                }
            } else {
                Button(
                    onClick = onEnable,
                    enabled = canSubmit,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (ui.busy) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp), strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (ui.busy) "处理中…" else "启用 Pages")
                }
            }
        }
    }
}

@Composable
private fun PathOption(
    path: String,
    label: String,
    current: String,
    onSelect: (String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().selectable(
            selected = current == path,
            onClick = { onSelect(path) },
        ).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = current == path, onClick = null)
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * 目录检查结果的提示。
 *
 * 这一行的存在是为了回答"我点了启用之后会不会 404"：
 * 没 index.html 不是错误（用户可能马上提交），但必须说清后果。
 */
@Composable
private fun DirCheckRow(check: DirCheck) {
    val (text, color) = when (check) {
        DirCheck.Unknown -> return
        DirCheck.Loading -> "正在检查目录内容…" to MaterialTheme.colorScheme.onSurfaceVariant
        DirCheck.Missing ->
            "这个目录不存在。先把文件提交上去，否则发布出来是 404" to
                MaterialTheme.colorScheme.error
        is DirCheck.NoIndex ->
            if (check.hasReadme) {
                "目录里没有 index.html，但有 README —— 首页会显示 README 的内容"
            } else {
                "目录里没有 index.html，发布后打开会是 404"
            } to MaterialTheme.colorScheme.error
        is DirCheck.Ready ->
            if (check.hasJekyllConfig) {
                "已找到 index.html（检测到 Jekyll 配置，会按 Jekyll 渲染）"
            } else {
                "已找到 index.html，可以发布"
            } to MaterialTheme.colorScheme.primary
        is DirCheck.Failed ->
            "无法检查目录：${check.message}" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(text, style = MaterialTheme.typography.labelSmall, color = color)
}

@Composable
private fun ErrorCard(message: String, onRetry: () -> Unit) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(message, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}

@Composable
private fun MessageCard(message: String, isError: Boolean, onDismiss: () -> Unit) {
    Card(
        shape = MaterialTheme.shapes.small,
        colors = CardDefaults.cardColors(
            containerColor = if (isError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.primaryContainer,
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(message, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("知道了") }
        }
    }
}

/** 停用确认：后果写清，与删除仓库同等强度。*/
@Composable
private fun DisableConfirmDialog(
    repoFullName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("停用 Pages？") },
        text = {
            Column {
                Text(repoFullName, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "停用后站点地址立刻失效，任何访问都会得到 404，且无法恢复 —— " +
                        "需要重新启用并重新构建。仓库里的文件不受影响。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("停用", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 分支列表最多展示这么多行：仓库可能有几十个分支，全列会把页面撑得很长。*/
private const val MAX_BRANCH_ROWS = 12
