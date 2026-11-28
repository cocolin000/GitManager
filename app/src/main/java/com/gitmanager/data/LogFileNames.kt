package com.gitmanager.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 日志文件命名的**唯一**实现（规范 D.6）。
 *
 * 抽成不依赖 Android 的纯函数，因为文件名是两件事的唯一依据：
 * - **跨文件回溯读取**：读的时候要知道哪些文件是日志、属于哪天
 * - **按天清理**：解析不出日期就得删（多半是残破文件）
 *
 * 命名一错，要么读不到昨晚的日志，要么清理误删今天的。
 * 这种逻辑必须能被测试直接覆盖，所以不放在需要 Context 的类里。
 */
object LogFileNames {

    const val CRASH_PREFIX = "crash"
    const val RUNTIME_PREFIX = "runtime"

    private val DATE_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern(LogFormat.FILE_DATE_PATTERN)

    fun crash(now: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
        "$CRASH_PREFIX-${date(now, zone)}.log"

    fun runtime(now: Instant, zone: ZoneId = ZoneId.systemDefault()): String =
        "$RUNTIME_PREFIX-${date(now, zone)}.log"

    private fun date(now: Instant, zone: ZoneId): String =
        DATE_FMT.format(now.atZone(zone))

    /** 是否是日志文件（`.tmp` 之类的中间文件不算）。*/
    fun isLogFile(name: String): Boolean = name.endsWith(".log")

    /**
     * 从文件名解析日期。
     *
     * 文件名形如 `crash-2025-11-27.log`。日期本身含连字符，
     * 不能按 `-` 切分取某一段，直接取最后 10 个字符。
     */
    fun dateOf(fileName: String): LocalDate? = runCatching {
        val base = fileName.substringBeforeLast('.')
        LocalDate.parse(base.takeLast(10), DATE_FMT)
    }.getOrNull()
}
