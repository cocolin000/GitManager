package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gitmanager.github.RepoContent
import com.gitmanager.github.crumbTrail
import java.net.URLDecoder

/**
 * 代码文件浏览（图5）。
 *
 * 目录 → 子目录逐层深入，面包屑可点回任意上级。
 *
 * 目录优先 + 字母序的排序在 ViewModel 里做完了（GitHub 的 tree 接口
 * 返回的是 git 顺序，不是字母序，直接用会很乱）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeScreen(
    repoName: String,
    branch: String,
    ui: RepoDetailUi,
    onBack: () -> Unit,
    onOpenEntry: (RepoContent) -> Unit,
    onGoPath: (String) -> Unit,
    onRetry: () -> Unit,
    onCloseFile: () -> Unit,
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
                        Text("文件", maxLines = 1)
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
            val file = ui.openedFile
            if (file != null) {
                // 文件预览覆盖目录列表：返回键先回到目录
                FilePreview(file, onCloseFile)
            } else {
                Column(Modifier.fillMaxSize()) {
                    Breadcrumbs(
                        path = ui.codePath,
                        branch = branch,
                        onGoPath = onGoPath,
                    )
                    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    when (val entries = ui.codeEntries) {
                        SectionState.Loading -> CenterLoading()
                        is SectionState.Failed -> CenterError(entries.message, onRetry)
                        is SectionState.Ready -> {
                            if (entries.value.isEmpty()) {
                                Box(
                                    Modifier.fillMaxSize().padding(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "这个目录是空的",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                LazyColumn(Modifier.fillMaxSize()) {
                                    items(entries.value, key = { it.path }) { entry ->
                                        EntryRow(entry) { onOpenEntry(entry) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 面包屑。
 *
 * 横向可滚动：深层路径（app/src/main/java/com/xxx/yyy）在手机上
 * 必然超宽，不滚动就只能看到最后一节，用户没法往上跳。
 */
@Composable
private fun Breadcrumbs(path: String, branch: String, onGoPath: (String) -> Unit) {
    val crumbs = crumbTrail(path)
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 分支/版本标识：告诉用户在看哪个版本的文件
        Box(
            Modifier
                .background(
                    MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(4.dp),
                )
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                branch,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        crumbs.forEachIndexed { i, c ->
            Text(
                "/",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            val isLast = i == crumbs.lastIndex
            Text(
                c.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isLast) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.primary,
                modifier = if (isLast) Modifier else Modifier.clickable { onGoPath(c.path) },
            )
        }
    }
}

/**
 * 一个文件或目录。
 *
 * 图标用「文件夹/文件」两态 + 颜色区分，不按扩展名画不同图标：
 * 扩展名几十种，画不全反而更乱（和 DownloadSection 的取舍一致）。
 */
@Composable
private fun EntryRow(entry: RepoContent, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(28.dp)
                .background(
                    if (entry.isDir) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                    else MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(6.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (entry.isDir) "📁" else "📄",
                fontSize = 13.sp,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            entry.sizeText?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
}

/**
 * 文件内容预览。
 *
 * GitHub 的 contents 接口把文件内容以 base64 返回（编码字段为 "base64"）。
 * 超过 1MB 的文件不返回内容 —— 这时提示用浏览器打开，而不是显示空白。
 */
@Composable
private fun FilePreview(state: SectionState<RepoContent>, onClose: () -> Unit) {
    when (state) {
        SectionState.Loading -> CenterLoading()
        is SectionState.Failed -> CenterError(state.message, onClose)
        is SectionState.Ready -> {
            val f = state.value
            val text = decodeContent(f)
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        f.name,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    f.sizeText?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = onClose) { Text("关闭") }
                }
                when {
                    text == null -> {
                        Box(
                            Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "文件过大或不是文本，无法在应用内预览。\n可以用浏览器打开查看。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    text.isBlank() -> {
                        Box(
                            Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "空文件",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    else -> {
                        // 代码必须横向滚动而不是折行：折行会破坏缩进语义
                        Box(
                            Modifier
                                .fillMaxSize()
                                .horizontalScroll(rememberScrollState())
                                .padding(12.dp),
                        ) {
                            Text(
                                text,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 解码 base64 内容。
 *
 * @return null 表示无法预览（超大文件 / 二进制 / 编码未知）
 */
private fun decodeContent(f: RepoContent): String? {
    val raw = f.content ?: return null
    if (f.encoding != null && f.encoding != "base64") return null
    return runCatching {
        val bytes = android.util.Base64.decode(raw.replace("\n", ""), android.util.Base64.DEFAULT)
        val s = String(bytes, Charsets.UTF_8)
        // 含大量 NUL 说明是二进制（图片/压缩包），当文本显示会是乱码
        if (s.contains('\u0000')) null else s
    }.getOrNull()
}
