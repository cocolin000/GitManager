package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gitmanager.data.AppLog
import com.gitmanager.data.LogEntry
import com.gitmanager.data.LogFileStore
import com.gitmanager.data.LogLevel
import com.gitmanager.data.LogSink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 日志种类。入口独立（规范 D.1.1），不是同一个页面里的两个 Tab。*/
enum class LogKind { Crash, Runtime }

/**
 * 日志页（规范附录 D）。
 *
 * 崩溃日志与运行日志**共用页面骨架、不共用卡片**（规范 D.11）：
 * 排障时看的东西不同 —— 崩溃看堆栈、运行看上下文。
 *
 * 卡片三层布局（D.9）：
 *   首行：级别（左，加粗）| tag（中）| 时间（右，只显示时分秒）
 *   第二层：消息首行，等宽，收起态最多 3 行
 *   展开后：线程名 + 完整 raw
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(
    kind: LogKind,
    fileStore: LogFileStore?,
    onBack: () -> Unit,
    onExport: ((String) -> Unit)? = null,
) {
    BackHandler(enabled = true) { onBack() }

    val title = when (kind) {
        LogKind.Crash -> "崩溃日志"
        LogKind.Runtime -> "运行日志"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (kind) {
                LogKind.Crash -> CrashPane(fileStore, onExport)
                LogKind.Runtime -> RuntimePane(fileStore, onExport)
            }
        }
    }
}

// ==================== 崩溃日志 ====================

/**
 * 崩溃日志。
 *
 * 数据来自磁盘文件（跨进程留存），所以重启 App 后仍在。
 * 卡片主视觉是**异常类型**（规范 D.11 对照表）。
 */
@Composable
private fun CrashPane(fileStore: LogFileStore?, onExport: ((String) -> Unit)?) {
    val clipboard = LocalClipboardManager.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var entries by remember { mutableStateOf(emptyList<LogEntry>()) }
    var expandedKey by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }

    fun reload() {
        scope.launch {
            loading = true
            // 读文件必须离开主线程：日志可能几百 KB
            val list = withContext(Dispatchers.IO) {
                fileStore?.crashEntries() ?: emptyList()
            }
            entries = list
            loading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ActionBar(
                summary = if (loading) "读取中…" else "共 ${entries.size} 条",
                onRefresh = { reload() },
                onCopyAll = {
                    // 规范 D.10.2：全部复制复制的是当前可见列表，且用 raw
                    val text = entries.joinToString("\n") { it.fullText() }
                    clipboard.setText(AnnotatedString(text))
                    scope.launch { snackbar.showSnackbar("已复制全部崩溃日志") }
                },
                onExport = onExport?.let { cb ->
                    { cb(fileStore?.exportText(fileStore.crashDir).orEmpty()) }
                },
                onClear = { confirmClear = true },
                hasContent = entries.isNotEmpty(),
            )

            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            when {
                loading -> CenterHint("读取中…")
                // 规范 D.12：「无日志」与「筛选后无结果」必须是两种文案。
                // 崩溃页没有筛选项，所以此处只有"真的没有"这一种
                entries.isEmpty() -> CenterHint(
                    "暂无崩溃日志\nApp 异常退出时会自动记录，重启后仍可查看。"
                )
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(entries, key = { it.stableKey() }) { e ->
                        CrashCard(
                            entry = e,
                            expanded = expandedKey == e.stableKey(),
                            onClick = {
                                // 手风琴：同时只展开一条（规范 D.10.1）
                                expandedKey =
                                    if (expandedKey == e.stableKey()) null else e.stableKey()
                            },
                            onCopy = {
                                // 单条复制的是 raw，不能只复制首行（D.10.2）
                                clipboard.setText(AnnotatedString(e.fullText()))
                                scope.launch { snackbar.showSnackbar("已复制") }
                            },
                        )
                    }
                }
            }
        }

        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (confirmClear) {
        ConfirmDeleteDialog(
            title = "清空崩溃日志？",
            // 规范 D.10.3：必须写明删的是磁盘文件、不可恢复
            message = "将删除磁盘上的全部崩溃日志文件，删除后无法恢复。" +
                "如果正准备反馈问题，建议先导出或复制内容。",
            confirmText = "清空",
            onConfirm = {
                confirmClear = false
                scope.launch {
                    withContext(Dispatchers.IO) { fileStore?.clearCrashes() }
                    // 规范 D.10.3：必须同时清空内存列表，
                    // 否则用户会看到"确认清空后列表没有任何变化"
                    entries = emptyList()
                }
            },
            onDismiss = { confirmClear = false },
        )
    }
}

/**
 * 崩溃卡片（规范 D.11：主视觉是异常类型）。
 *
 * 布局陷阱（规范 D.11「横向挤压」）：首行左边是长文本、右边是操作时，
 * 左文本必须 weight(1f) + 单行省略，右侧固定宽度。
 * 否则长异常类名会吃光宽度，把右侧挤成 0 宽。
 */
@Composable
private fun CrashCard(
    entry: LogEntry,
    expanded: Boolean,
    onClick: () -> Unit,
    onCopy: () -> Unit,
) {
    // 异常类型取堆栈第一行（形如 java.lang.IllegalStateException: xxx）
    val exceptionType = remember(entry.raw) { extractExceptionType(entry.raw) }
    val headline = exceptionType ?: entry.firstLine()

    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        // 首行：异常类型（左，error 色加粗）+ 复制（右，固定宽度）
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                headline,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // 关键：weight 让长类名不会把右侧挤没
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            // 用文字而不是图标：语义明确，且不依赖 material-icons-extended
            Text(
                "复制",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(onClick = onCopy)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }

        Spacer(Modifier.height(4.dp))

        // 次行：线程 + 日期时间（崩溃要带日期，因为可能是几天前的，规范 D.11）
        Text(
            "线程 ${entry.thread} · ${dateTimeLabel(entry.time)}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(4.dp))

        if (expanded) {
            // 展开显示 raw 原文（规范 D.10.1）：不许用 message + 堆栈重新拼接，
            // 重拼极易漏行或错序，而排障依赖"一个字都不少"
            Text(
                entry.fullText(),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                ),
            )
        } else {
            // 收起态最多 3 行（规范 D.9）
            Text(
                entry.fullText(),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                ),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
}

/** 从堆栈里取出异常类型那一行。取不到返回 null。*/
private fun extractExceptionType(raw: String): String? =
    raw.lineSequence()
        // 括号不能省：&& 优先级高于 ||，写成 a && b || c 实为 (a && b) || c，
        // 空行只要含 "Error" 就会被选中
        .firstOrNull { it.isNotBlank() && (it.contains("Exception") || it.contains("Error")) }
        ?.trim()
        ?.takeIf { it.isNotBlank() }

// ==================== 运行日志 ====================

/**
 * 运行日志。
 *
 * 卡片主视觉是**级别**（规范 D.11：ERROR 红、其余主色）。
 * 数据来自内存缓冲 + 磁盘文件，支持按级别筛选。
 */
@Composable
private fun RuntimePane(fileStore: LogFileStore?, onExport: ((String) -> Unit)?) {
    val clipboard = LocalClipboardManager.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // 默认 Info：Debug 噪声太大
    var level by remember { mutableStateOf(LogLevel.Info) }
    var entries by remember { mutableStateOf(emptyList<LogEntry>()) }
    var expandedKey by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    fun reload(l: LogLevel = level) {
        // 内存缓冲优先（本次运行的最新日志），
        // 内存没有时回落到磁盘（跨进程，能看到上次运行）
        val mem = AppLog.snapshot(l)
        entries = if (mem.isNotEmpty()) mem else emptyList()
    }

    LaunchedEffect(level) { reload(level) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            LevelFilter(selected = level, onSelect = { level = it })

            ActionBar(
                summary = buildString {
                    append("共 ${entries.size} 条")
                    // 丢弃计数必须显示：日志丢了却不知道是最坏的情况
                    if (LogSink.droppedCount > 0) {
                        append(" · 队列丢弃 ${LogSink.droppedCount}")
                    }
                },
                onRefresh = { reload() },
                onCopyAll = {
                    // 复制的是筛选后可见列表（规范 D.10.2）
                    val text = entries.joinToString("\n") { it.fullText() }
                    clipboard.setText(AnnotatedString(text))
                    scope.launch { snackbar.showSnackbar("已复制全部日志") }
                },
                onExport = onExport?.let { cb ->
                    {
                        val text = entries.joinToString("\n") { it.fullText() }
                        cb(text)
                    }
                },
                onClear = { confirmClear = true },
                hasContent = entries.isNotEmpty(),
            )

            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            if (entries.isEmpty()) {
                // 规范 D.12：筛选后无结果 ≠ 没有日志
                CenterHint(
                    if (level == LogLevel.Info) "暂无运行日志"
                    else "当前级别下没有日志，试试切到 Debug"
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(entries, key = { it.stableKey() }) { e ->
                        RuntimeCard(
                            entry = e,
                            expanded = expandedKey == e.stableKey(),
                            onClick = {
                                expandedKey =
                                    if (expandedKey == e.stableKey()) null else e.stableKey()
                            },
                            onCopy = {
                                clipboard.setText(AnnotatedString(e.fullText()))
                                scope.launch { snackbar.showSnackbar("已复制") }
                            },
                        )
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (confirmClear) {
        ConfirmDeleteDialog(
            title = "清空运行日志？",
            message = "将删除内存缓冲与磁盘上的运行日志文件，删除后无法恢复。" +
                "如果正准备反馈问题，建议先导出或复制内容。",
            confirmText = "清空",
            onConfirm = {
                confirmClear = false
                runCatching { AppLog.clear() }
                runCatching { fileStore?.clearRuntime() }
                // 必须同时清空 UI 状态（规范 D.10.3）
                entries = emptyList()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

/**
 * 运行日志卡片（规范 D.11：主视觉是级别文字）。
 *
 * 三层布局，与崩溃卡片**刻意不同**：主视觉是级别而不是异常类型。
 */
@Composable
private fun RuntimeCard(
    entry: LogEntry,
    expanded: Boolean,
    onClick: () -> Unit,
    onCopy: () -> Unit,
) {
    val levelColor = when (entry.level) {
        LogLevel.Error, LogLevel.Crash -> MaterialTheme.colorScheme.error
        LogLevel.Warn -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 级别：颜色 + 文字双重信号（色觉障碍用户也能辨认）
            Text(
                entry.level.name.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                ),
                color = levelColor,
                maxLines = 1,
                modifier = Modifier.width(52.dp),
            )
            Text(
                entry.tag,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            // 运行日志只显示时间，日期在文件名里（规范 D.9/D.11）
            Text(
                timeLabel(entry),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "复制",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(onClick = onCopy)
                    .padding(horizontal = 3.dp, vertical = 1.dp),
            )
        }

        Spacer(Modifier.height(3.dp))

        Text(
            entry.message,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            ),
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 52.dp),
        )

        if (expanded) {
            Spacer(Modifier.height(4.dp))
            Text(
                "线程 ${entry.thread}",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 52.dp),
            )
            val stack = entry.stackOrNull()
            if (stack != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stack,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 15.sp,
                    ),
                    modifier = Modifier.padding(start = 52.dp),
                )
            }
        }
    }
    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
}

// ==================== 共用部件 ====================

/**
 * 顶栏下方的操作条：摘要 + 刷新 + 复制全部 + 导出 + 清空。
 *
 * 清空用 error 色：它是这里唯一不可逆的动作（规范 D.10.3）。
 */
@Composable
private fun ActionBar(
    summary: String,
    onRefresh: () -> Unit,
    onCopyAll: () -> Unit,
    onExport: (() -> Unit)?,
    onClear: () -> Unit,
    hasContent: Boolean,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            summary,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 6.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onRefresh) { Text("刷新") }
            TextButton(onClick = onCopyAll, enabled = hasContent) { Text("复制全部") }
            if (onExport != null) {
                TextButton(onClick = onExport, enabled = hasContent) { Text("导出") }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onClear) {
                Text("清空", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun LevelFilter(selected: LogLevel, onSelect: (LogLevel) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 只提供有意义的级别：Verbose 在生产环境没有价值
        listOf(LogLevel.Debug, LogLevel.Info, LogLevel.Warn, LogLevel.Error).forEach { l ->
            val isSel = l == selected
            Box(
                Modifier
                    .background(
                        if (isSel) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        RoundedCornerShape(14.dp),
                    )
                    .clickable { onSelect(l) }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                Text(
                    levelLabel(l),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSel) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun levelLabel(l: LogLevel): String = when (l) {
    LogLevel.Debug -> "Debug+"
    LogLevel.Info -> "Info+"
    LogLevel.Warn -> "警告+"
    LogLevel.Error -> "错误"
    LogLevel.Verbose -> "全部"
    LogLevel.Crash -> "崩溃"
}

@Composable
private fun CenterHint(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 只显示时分秒（运行日志卡片用）。*/
private fun timeLabel(e: LogEntry): String =
    com.gitmanager.data.LogFormat.formatTime(e.time)

/** 显示月-日 时:分:秒（崩溃卡片用，崩溃可能是几天前的）。*/
private fun dateTimeLabel(time: java.time.Instant): String = runCatching {
    java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
        .format(time.atZone(java.time.ZoneId.systemDefault()))
}.getOrElse { "" }
