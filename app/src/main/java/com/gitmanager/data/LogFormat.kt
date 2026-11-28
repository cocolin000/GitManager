package com.gitmanager.data

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 日志级别。顺序即严重程度，用于「≥ 某级别」筛选（规范 D.3）。*/
enum class LogLevel { Verbose, Debug, Info, Warn, Error, Crash }

/**
 * 日志格式的**唯一**定义处（规范 D.2）。
 *
 * 首行格式是解析契约：UI 靠它把「一条日志 + 后续堆栈续行」切成一个整体。
 * 格式一改，历史日志就解析不出来，所以正则必须集中在这里，
 * 不许散落到各处的 split() / substring()。
 *
 * 契约：
 *
 * ```
 * HH:mm:ss.SSS [LEVEL] [tag] [thread] 消息首行
 * 堆栈续行（不带前缀，靠"不匹配首行正则"判定为续行）
 * ```
 *
 * 堆栈续行刻意不带前缀 —— 曾经的做法是给每行加前缀，
 * 结果一个崩溃被切成十几条独立日志，UI 上刷出一堆空卡片。
 */
object LogFormat {

    const val TIME_PATTERN = "HH:mm:ss.SSS"

    private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern(TIME_PATTERN)

    /** 按日期分文件的文件名日期格式（规范 D.6）。*/
    const val FILE_DATE_PATTERN = "yyyy-MM-dd"
    private val FILE_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern(FILE_DATE_PATTERN)

    /**
     * 首行正则。
     *
     * 分组：1=时间 2=级别 3=tag 4=线程 5=消息
     * tag 与 thread 允许含空格以外字符；消息可能为空（如纯堆栈头）。
     */
    val LINE_REGEX = Regex(
        """^(\d{2}:\d{2}:\d{2}\.\d{3}) \[([A-Z]+)] \[([^\]]+)] \[([^\]]+)] ?(.*)$"""
    )

    fun formatTime(time: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
        TIME_FMT.format(time.atZone(zone))

    fun fileDate(time: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
        FILE_DATE_FMT.format(time.atZone(zone))

    /**
     * 渲染一条日志的首行（不含堆栈）。
     *
     * 级别用大写：与正则中的 `[A-Z]+` 对齐，也便于肉眼扫。
     */
    fun header(entry: LogEntry): String {
        val lvl = entry.level.name.uppercase()
        val tag = entry.tag.ifBlank { "-" }
        val thread = entry.thread.ifBlank { "-" }
        return "${formatTime(entry.time)} [$lvl] [$tag] [$thread] ${entry.firstLine()}"
    }

    /**
     * 渲染完整条目：首行 + 续行。
     *
     * `raw` 已经包含堆栈时直接用它，避免重复拼接。
     */
    fun render(entry: LogEntry): String {
        val head = header(entry)
        val rest = entry.stackOrNull()
        return if (rest == null) head else "$head\n$rest"
    }

    /**
     * 把多行文本解析成日志条目（规范 D.7：给 UI 结构化数据，别让界面自己正则）。
     *
     * 拆条规则：匹配 [LINE_REGEX] 的行开启新条目，其余行追加到上一条的堆栈。
     * 开头的续行（没有对应首行）忽略 —— 说明文件被截断了，宁可丢也不猜。
     */
    fun parse(text: String): List<LogEntry> {
        if (text.isBlank()) return emptyList()

        val out = mutableListOf<LogEntry>()
        var curHeader: MatchResult? = null
        val curStack = StringBuilder()

        fun flush() {
            val h = curHeader ?: return
            out.add(
                LogEntry(
                    seq = out.size.toLong(),
                    time = parseTimeOrNow(h.groupValues[1]),
                    level = parseLevel(h.groupValues[2]),
                    tag = h.groupValues[3],
                    thread = h.groupValues[4],
                    message = h.groupValues[5],
                    raw = buildString {
                        append(h.value)
                        if (curStack.isNotEmpty()) append('\n').append(curStack)
                    },
                )
            )
            curStack.setLength(0)
        }

        text.lineSequence().forEach { line ->
            val m = LINE_REGEX.matchEntire(line)
            if (m != null) {
                flush()
                curHeader = m
            } else if (curHeader != null) {
                if (curStack.isNotEmpty()) curStack.append('\n')
                curStack.append(line)
            }
            // curHeader == null 时是文件开头的孤儿续行，丢弃
        }
        flush()
        return out
    }

    /** 解析失败返回当前时间：时间戳坏了不该让整条日志消失。*/
    private fun parseTimeOrNow(s: String): Instant = runCatching {
        val today = java.time.LocalDate.now()
        val t = java.time.LocalTime.parse(s, TIME_FMT)
        java.time.LocalDateTime.of(today, t).atZone(ZoneId.systemDefault()).toInstant()
    }.getOrElse { Instant.now() }

    /**
     * 级别解析必须容错：未知级别归为 Info 而不是丢弃。
     * 大小写不确定（历史日志可能是小写）。
     */
    private fun parseLevel(s: String): LogLevel =
        LogLevel.entries.firstOrNull { it.name.equals(s, ignoreCase = true) } ?: LogLevel.Info
}

/**
 * 一条日志。
 *
 * `raw` 是**必须保留**的（规范 D.7）：用户反馈问题时复制的是含堆栈的完整原文，
 * 只复制首行会把最关键的堆栈丢掉。
 */
data class LogEntry(
    val seq: Long,
    val time: Instant,
    val level: LogLevel,
    val tag: String,
    /** 产生日志的线程名。主线程卡顿 vs IO 异常靠它区分（规范 D.2/D.10.1）。*/
    val thread: String,
    val message: String,
    /** 完整原文（首行 + 堆栈）。缺省时由 message 派生，保证老调用点不受影响。*/
    val raw: String = "",
) {
    /** 消息首行（卡片收起态显示它，规范 D.9）。*/
    fun firstLine(): String = message.lineSequence().firstOrNull().orEmpty()

    /** 堆栈部分；没有堆栈返回 null。*/
    fun stackOrNull(): String? = raw.substringAfter('\n', "").takeIf { it.isNotBlank() }

    /** 首行 + 堆栈的完整文本。raw 为空时退化为首行。*/
    fun fullText(): String = raw.ifBlank { message }

    /**
     * 内容派生的稳定唯一键（规范 D.10.1）。
     *
     * 不能用列表下标：切换筛选后同一位置换了另一条日志，
     * 用下标记录的展开项会指向完全不相干的卡片。
     */
    fun stableKey(): String = "$seq|${time.toEpochMilli()}|$tag|$thread|${message.hashCode()}"
}
