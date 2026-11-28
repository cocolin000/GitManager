package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gitmanager.github.Branch
import com.gitmanager.github.Commit
import com.gitmanager.github.Repo

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepoDetailScreen(
    repo: Repo,
    ui: RepoDetailUi,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpenCommit: (String) -> Unit,
    onCloseCommit: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onOpenReleases: () -> Unit,
    onOpenCode: () -> Unit,
    onOpenCommits: () -> Unit,
    /** 切换当前频道（分支） */
    onSelectBranch: (String) -> Unit = {},
    /** 打开频道选择时刷新分支列表（别处可能已删除分支）*/
    onRefreshBranches: () -> Unit = {},
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (repo.private) {
                                Icon(
                                    Icons.Default.Lock, "私有",
                                    Modifier.size(13.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(4.dp))
                            }
                            Text(
                                repo.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                // 规范 §4.4：Row 内用 ellipsis 必须配 weight，
                                // 否则长仓库名会把左侧锁图标挤出可视区
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        Text(
                            repo.fullName,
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
            )
        },
    ) { padding ->
        // 规范附录 H.3：子页面必须无条件接管返回键，
        // 且与顶栏返回箭头走同一个回调，否则按返回会直接退出 App。
        BackHandler(enabled = true) { onBack() }

        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        // 标题锚点 → README 内容内的 Y 偏移（px）
        val anchors = remember { mutableStateMapOf<String, Float>() }

        /**
         * 目录跳转。
         *
         * README 是 LazyColumn 的最后一个 item，所以：
         *   1. 先滚到该 item（顶部对齐）
         *   2. 再按标题在 item 内的 Y 偏移继续滚
         * 两步都要做——只滚 item 会停在 README 开头，
         * 只滚偏移则在 item 未显示时无效果。
         */
        fun jumpToAnchor(raw: String) {
            val name = java.net.URLDecoder.decode(raw.removePrefix("#"), "UTF-8")
            val key = MarkdownParser.slugify(name)
            val y = anchors[key] ?: anchors[name]
            scope.launch {
                // README 恒为最后一个 item
                val index = listState.layoutInfo.totalItemsCount - 1
                if (index >= 0) {
                    listState.scrollToItem(index, scrollOffset = (y ?: 0f).toInt())
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
        ) {
            // ---- 1. 仓库信息 ----
            item {
                RepoMetaCard(repo)
                Spacer(Modifier.height(16.dp))
            }

            // ---- 2~4. 入口列表 ----
            // 参考 GitHub 移动端（图1）：发行版 / 代码 / 提交 各占一行，
            // 点进去才是各自完整的页面。
            //
            // 为什么不再在首页平铺资源和提交：首页一屏塞下所有内容后，
            // 「资源包」和「提交记录」都得滑很久才看得到，而它们恰恰是
            // 用户最常要的两件事。收进入口后每块都有独立页面，可容纳更多内容。
            item {
                EntryGroup {
                    EntryRow(
                        icon = "🏷",
                        label = "发行版",
                        count = ui.allReleases.size.takeIf { it > 0 },
                        onClick = onOpenReleases,
                    ) {
                        // 最新发行版直接外显：省掉「点进去再点一次」的往返
                        ui.latestRelease?.let { latest ->
                            LatestReleaseInline(
                                title = latest.displayName,
                                timeText = TimeFormat.relative(latest.publishedAt)
                                    ?: TimeFormat.absolute(latest.publishedAt),
                                isLatest = true,
                            )
                        }
                        if (ui.latestRelease == null && ui.releases is SectionState.Ready) {
                            Text(
                                "还没有发布版本",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp),
                            )
                        }
                    }

                    EntryRow(
                        icon = "📄",
                        label = "代码",
                        count = null,
                        onClick = onOpenCode,
                    )

                    EntryRow(
                        icon = "🔀",
                        label = "提交",
                        count = (ui.commits as? SectionState.Ready)?.value?.size,
                        onClick = onOpenCommits,
                        showDivider = false,
                    ) {
                        // 当前频道 = 当前分支。
                        //
                        // 这里做成**可点击的按钮**而不是纯文本：
                        // "频道"本身就是一个「你在看哪条分支」的选择器，
                        // 之前只显示不可点，用户要切分支必须点进提交页，
                        // 属于把状态显示和状态操作拆在了两个页面。
                        ChannelButton(
                            current = ui.selectedBranch ?: repo.defaultBranch,
                            branches = ui.branches,
                            onSelect = onSelectBranch,
                            onOpen = onRefreshBranches,
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            // ---- 5. README（放最后：用户多数是来找包/看改动的）----
            item {
                Spacer(Modifier.height(20.dp))
                SectionHeader("README")
                when (val r = ui.readme) {
                    SectionState.Loading -> SectionLoading()
                    is SectionState.Failed -> SectionError(r.message, onRetry)
                    is SectionState.Ready -> {
                        val text = r.value
                        if (text.isNullOrBlank()) {
                            SectionEmpty("这个仓库还没有 README")
                        } else {
                            MarkdownView(
                                markdown = text.take(MAX_README_CHARS),
                                // 相对图片路径的基准：README 里的 ./images/a.png
                                // 要拼成 raw 地址才加载得出来
                                baseUrl = repo.readmeBaseUrl(ui.selectedBranch),
                                onLink = { url ->
                                    // 页内锚点(#目录)走内部滚动，其余交给浏览器
                                    if (url.startsWith("#")) {
                                        jumpToAnchor(url)
                                    } else {
                                        onOpenUrl(url)
                                    }
                                },
                                onAnchorPositions = { map ->
                                    anchors.clear()
                                    anchors.putAll(map)
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // 提交改动详情：独立的 sheet，不占用列表结构。
    // 挂在公共的 CommitDetailHost 里，与提交列表页共用同一份渲染逻辑。
    CommitDetailHost(
        ui = ui,
        onCloseCommit = onCloseCommit,
        onOpenCommit = onOpenCommit,
    )
}

/**
 * 入口行分组容器。
 *
 * GitHub 移动端把「议题/拉取请求/发行版/代码/提交」画成一列无间距的行，
 * 行间用细分隔线而不是卡片 + 间距 —— 卡片会让列表看起来零碎。
 */
@Composable
private fun EntryGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        content()
    }
}

/**
 * 一个入口行：图标 + 名称 +（右侧）数量。
 *
 * @param trailing 额外内容，画在标题行下方（如最新发行版卡片、当前频道）
 */
@Composable
private fun EntryRow(
    icon: String,
    label: String,
    count: Int?,
    onClick: () -> Unit,
    showDivider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(32.dp)
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(8.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(icon, fontSize = 15.sp)
            }
            Spacer(Modifier.width(12.dp))
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            if (count != null && count > 0) {
                Text(
                    count.toString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
            }
        }
        trailing?.invoke()
        if (trailing != null) Spacer(Modifier.height(8.dp))
        if (showDivider) {
            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
        }
    }
}

/**
 * 首页外显的最新发行版（图1）。
 *
 * 灰底圆角块，显示版本名 + 时间 · 最新。
 * 它就是「发行版」这一行的内容预览，所以不单独做点击区域 ——
 * 点它和点整行是同一次跳转，分成两个热区反而容易点错。
 */
@Composable
private fun LatestReleaseInline(
    title: String,
    timeText: String?,
    isLatest: Boolean,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                RoundedCornerShape(10.dp),
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (timeText != null) {
                    Text(
                        timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isLatest) {
                    if (timeText != null) {
                        Text(
                            " · ",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "最新",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

@Composable
private fun SectionLoading() {
    Row(
        Modifier.fillMaxWidth().padding(12.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun SectionError(message: String, onRetry: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRetry) { Text("重试") }
    }
}

@Composable
private fun SectionEmpty(message: String) {
    Text(
        message,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun RepoMetaCard(repo: Repo) {
    Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            repo.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(10.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                MetaItem("Star", repo.stars.toString())
                MetaItem("Fork", repo.forks.toString())
                MetaItem("Issue", repo.openIssues.toString())
                repo.language?.let { MetaItem("语言", it) }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "默认分支 ${repo.defaultBranch}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MetaItem(label: String, value: String) {
    Column {
        Text(
            value,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * README 渲染。
 *
 * 这一版刻意只做「等宽文本 + 基本留白」，不做 Markdown 解析：
 * 引入解析库会让 APK 涨几百 KB，且表格/嵌套 HTML 的渲染质量很难保证。
 * 展示原文至少不会骗人——不会把格式渲染错导致看起来像别的内容。
 * Markdown 渲染留到后续版本，作为可选项。
 */
@Composable
private fun ReadmeBlock(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                RoundedCornerShape(10.dp),
            )
            .padding(12.dp),
    ) {
        Text(
            text = text.take(MAX_README_CHARS),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}

/** README 过长会拖慢首屏（Compose Text 对超长文本很吃力）。*/
private const val MAX_README_CHARS = 20_000

/**
 * 「当前频道」按钮 + 分支选择弹窗。
 *
 * 为什么用底部弹窗而不是下拉菜单：分支可能上百个，下拉菜单要么
 * 撑出屏幕要么内部滚动很难点；底部弹窗的高度和滚动都更好控制，
 * 也符合手机上"选一项"的通用交互。
 *
 * 按钮上直接显示当前分支名而不是只写「当前频道」：
 * 用户真正的信息需求是"我现在在看哪条分支"，不是"这里有个设置项"。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChannelButton(
    current: String,
    branches: SectionState<List<Branch>>,
    onSelect: (String) -> Unit,
    onOpen: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val list = (branches as? SectionState.Ready)?.value.orEmpty()

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "当前频道",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        AssistChip(
            // 打开时先刷新一次分支列表：用户很可能刚从本地仓库
            // 删掉某个远端分支，不刷新的话这里还能选到它，点了才报错
            onClick = { open = true; onOpen() },
            label = {
                Text(
                    current,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
            },
            // 分支尚未加载完时禁用：点开一个空列表只会让人困惑
            enabled = list.isNotEmpty(),
            shape = RoundedCornerShape(12.dp),
        )
    }

    if (open) {
        ModalBottomSheet(onDismissRequest = { open = false }) {
            Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                Text(
                    "切换频道",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                Divider()

                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(list, key = { it.name }) { b ->
                        val isSel = b.name == current
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    open = false
                                    if (!isSel) onSelect(b.name)
                                }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                b.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSel) FontWeight.SemiBold
                                else FontWeight.Normal,
                                color = if (isSel) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isSel) {
                                Text(
                                    "当前",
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
}
