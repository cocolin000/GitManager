package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import com.gitmanager.github.Release
import com.gitmanager.github.ReleaseAsset
import com.gitmanager.github.SourceArchive

/**
 * 发行版列表（图2 / 图3）。
 *
 * 结构参考 GitHub 移动端：
 *  - 顶部第一条是**最新版**，直接展示说明摘要 + 「查看发布详情」
 *  - 下面「全部发行版」是紧凑列表：名称 + 时间（最新那个标绿）
 *
 * 为什么最新版要给完整卡片、下面只给一行：
 * 用户打开「发行版」十次有九次是想装最新版，剩下一次才是找历史版本。
 * 两者放同一个权重会让最常见操作多花一次点击。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReleasesScreen(
    repoName: String,
    repoFullName: String,
    ui: RepoDetailUi,
    onBack: () -> Unit,
    onOpenRelease: (Long) -> Unit,
    onRetry: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    // 子页面必须接管返回键，否则按返回会直接退出整个仓库详情（规范附录 H.3）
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
                        Text("发行版", maxLines = 1)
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
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val r = ui.releases) {
                SectionState.Loading -> CenterLoading()
                is SectionState.Failed -> CenterError(r.message, onRetry)
                is SectionState.Ready -> {
                    val all = ui.allReleases
                    if (all.isEmpty()) {
                        // 没有 release 不代表没有东西可下载：源码包永远存在
                        NoReleases(ui.sourceArchives(repoFullName), onOpenUrl)
                    } else {
                        ReleaseList(
                            all = all,
                            selectedId = ui.openedReleaseId,
                            onOpenRelease = onOpenRelease,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseList(
    all: List<Release>,
    selectedId: Long?,
    onOpenRelease: (Long) -> Unit,
) {
    val latest = all.first()
    LazyColumn(
        contentPadding = PaddingValues(vertical = 8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        // ---- 最新版：卡片 ----
        item {
            LatestReleaseCard(
                release = latest,
                onOpen = { onOpenRelease(latest.id) },
                highlighted = selectedId == latest.id,
            )
        }

        // ---- 全部发行版 ----
        item {
            Text(
                "全部发行版",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
            )
        }

        items(all, key = { it.id }) { release ->
            ReleaseRow(
                release = release,
                isLatest = release.id == latest.id,
                onClick = { onOpenRelease(release.id) },
            )
        }
    }
}

/**
 * 最新版卡片（图2）。
 *
 * 显示：版本名 + 「最新发行版」徽章 + 发布人/时间 + 说明摘要 + 查看详情。
 * 说明用 Markdown 渲染，因为作者写的就是 Markdown（列表、链接很常见）。
 */
@Composable
private fun LatestReleaseCard(
    release: Release,
    onOpen: () -> Unit,
    highlighted: Boolean,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                release.displayName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }

        Spacer(Modifier.height(6.dp))
        LatestBadge()

        Spacer(Modifier.height(10.dp))
        ReleaseByline(release)

        val preview = release.bodyPreview()
        if (preview.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            // 摘要走完整 Markdown 渲染：作者的 Changelog 是列表形式，
            // 用纯 Text 会把 "- " 原样显示出来，很粗糙
            MarkdownView(
                markdown = preview,
                onLink = null,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(12.dp))
        Text(
            "查看发布详情",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .padding(vertical = 8.dp),
        )
    }
    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}

@Composable
private fun LatestBadge() {
    Box(
        Modifier
            .background(
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                RoundedCornerShape(4.dp),
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            "最新发行版",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * 下载次数的展示文本：千分位。
 *
 * 不分组的话 `1234567` 这种数字眼睛根本量不出量级。
 * 固定用 Locale.US 的 `,`：中文习惯也是三位一逗，而跟随系统 Locale
 * 在部分地区会给出 `1.234.567` 这类完全看不懂的写法。
 */
internal fun formatDownloadCount(n: Int): String =
    String.format(java.util.Locale.US, "%,d", n)

/** 「github-actions[bot] 发布了此 11月19日」这一行（图2）。*/
@Composable
private fun ReleaseByline(release: Release) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // 头像用首字母圆点代替：只为辨识发布者，不值得为此引入图片加载
        Box(
            Modifier
                .size(18.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                release.author?.login?.take(1)?.uppercase() ?: "?",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            buildString {
                append(release.author?.login ?: "未知作者")
                append(" 发布了此")
                val t = TimeFormat.relative(release.publishedAt)
                    ?: TimeFormat.absolute(release.publishedAt)
                if (t != null) {
                    append(" ")
                    append(t)
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 全部发行版里的一行（图3）：名称 + 时间。*/
@Composable
private fun ReleaseRow(release: Release, isLatest: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            release.displayName,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val t = TimeFormat.relative(release.publishedAt)
                ?: TimeFormat.absolute(release.publishedAt)
                ?: "未标注时间"
            // 日期右边紧跟下载次数。
            //
            // 数字来自已经加载好的 assets（`/releases` 列表接口本身带
            // download_count），**不额外发请求** —— 逐个 release 拉详情
            // 只为算一个数字，在手机上既慢又费流量。
            // 求和用的是 Release.totalDownloads（lazy），
            // 不会在 LazyColumn 滚动时的每次重组里重算。
            Text(
                "$t · 下载 ${formatDownloadCount(release.totalDownloads)} 次",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // 窄屏时让这一段先省略，保住右边的「最新发行版」徽标
                modifier = Modifier.weight(1f, fill = false),
            )
            if (isLatest) {
                Text(
                    " · 最新发行版",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun NoReleases(sources: List<SourceArchive>, onOpenUrl: (String) -> Unit) {
    Column(Modifier.padding(16.dp)) {
        Text(
            "这个仓库还没有发布版本",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "可以直接下载当前分支的源码包：",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        sources.forEach { src ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onOpenUrl(src.url) }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(src.label, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
internal fun CenterLoading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    }
}

@Composable
internal fun CenterError(message: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = onRetry) { Text("重试") }
    }
}
