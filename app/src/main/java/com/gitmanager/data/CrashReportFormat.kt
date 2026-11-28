package com.gitmanager.data

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 崩溃报告格式的**唯一**定义处（与 [LogFormat] 对称）。
 *
 * 崩溃报告是整份自由文本，**不是**逐行日志：
 *
 * ```
 * ===== 崩溃报告 =====
 * 时间: 2026-11-28 10:55:18.489
 * 线程: main
 * 应用: 0.13.0 (13) 包名: com.gitmanager
 * 系统: Android 16 (API 36)
 * 机型: OnePlus PLQ110
 * ABI: arm64-v8a
 *
 * ===== 异常 =====
 * java.lang.ArrayIndexOutOfBoundsException: length=4120; index=-5
 *     at androidx.compose.runtime.SlotTableKt.key(...)
 *     ...
 * ```
 *
 * 所以**不能**用 [LogFormat.parse] 去解析它：那套解析器认的是
 * `HH:mm:ss.SSS [LEVEL] [tag] [thread]` 首行正则，崩溃报告的头部和堆栈
 * 全都不匹配，会被当成"文件开头的孤儿续行"整段丢弃 ——
 * 表现成崩溃页一条都看不到。
 *
 * 抽成独立对象是为了能单测：真正的入口 [LogFileStore.crashEntries]
 * 需要 Context，在纯 JVM 单测里跑不起来。
 */
object CrashReportFormat {

    /** 报告头部的 `时间: yyyy-MM-dd HH:mm:ss.SSS`。*/
    private val TIME_REGEX =
        Regex("""^时间: (\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})""", RegexOption.MULTILINE)

    /** 报告头部的 `线程: main`。*/
    private val THREAD_REGEX = Regex("""^线程: (.+)$""", RegexOption.MULTILINE)

    private val TIME_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    /** 异常段的起始标记。*/
    const val EXCEPTION_MARK = "===== 异常 ====="

    /**
     * 把一份崩溃报告解析成**一条**日志条目。
     *
     * @param fallbackTime 报告里读不到时间时用它（通常是文件修改时间）
     * @return 文本为空时返回 null
     */
    fun parse(
        text: String,
        fallbackTime: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): LogEntry? {
        val body = text.trimEnd()
        if (body.isBlank()) return null

        val time = TIME_REGEX.find(body)
            ?.groupValues?.get(1)
            ?.let { runCatching { LocalDateTime.parse(it, TIME_FMT) }.getOrNull() }
            ?.atZone(zone)?.toInstant()
            ?: fallbackTime

        val thread = THREAD_REGEX.find(body)?.groupValues?.get(1)?.trim().orEmpty()

        // 消息取异常段的第一行非空文本（形如 java.lang.XxxException: msg）；
        // 卡片的标题就是它，所以宁可退到全文首行也要有内容
        val message = body.substringAfter(EXCEPTION_MARK, "")
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?: body.lineSequence().firstOrNull().orEmpty()

        return LogEntry(
            seq = 0,
            time = time,
            level = LogLevel.Crash,
            tag = "Crash",
            thread = thread,
            message = message,
            // raw 保留整份报告原文：展开与复制必须一个字都不少
            raw = body,
        )
    }
}
