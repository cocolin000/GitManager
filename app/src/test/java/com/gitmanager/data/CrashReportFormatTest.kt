package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * 崩溃报告解析的契约测试。
 *
 * 锁死一个真实事故：崩溃页曾经用 [LogFormat.parse] 解析崩溃报告文件，
 * 而那份报告末尾附带了一段运行日志。报告头部与堆栈都不匹配运行日志的
 * 首行正则，被当成"孤儿续行"整段丢弃；反倒是末尾那几行 INFO/WARN
 * **恰好匹配**，于是崩溃页显示的全是崩溃前的运行日志，
 * 真正的异常堆栈一个字都看不到。
 *
 * 因此这里的核心断言是：**一份报告只能产出一条条目，且必须是崩溃本身。**
 */
class CrashReportFormatTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val fallback = Instant.parse("2020-01-01T00:00:00Z")

    /** 真实报告样本（节选结构与字段，含用户实际反馈的那次 slot table 崩溃）。*/
    private val realReport = """
        ===== 崩溃报告 =====
        时间: 2026-11-28 10:55:18.489
        线程: main
        应用: 0.13.0 (13) 包名: com.gitmanager
        系统: Android 16 (API 36)
        机型: OnePlus PLQ110
        ABI: arm64-v8a

        ===== 异常 =====
        java.lang.ArrayIndexOutOfBoundsException: length=4120; index=-5
        	at androidx.compose.runtime.SlotTableKt.key(SlotTable.kt:3257)
        	at androidx.compose.runtime.ComposerImpl.endGroup(Composer.kt:1573)
        	at android.app.ActivityThread.main(ActivityThread.java:8053)
    """.trimIndent()

    @Test
    fun wholeReport_becomes_exactly_one_entry() {
        val entries = listOfNotNull(CrashReportFormat.parse(realReport, fallback, zone))
        assertEquals("一份报告必须只产出一条，不能按行拆开", 1, entries.size)
    }

    @Test
    fun entry_message_is_the_exception_line_not_a_log_line() {
        val e = CrashReportFormat.parse(realReport, fallback, zone)!!
        // 关键回归：消息必须是异常首行，不能是任何一条运行时日志
        assertTrue(
            "卡片标题应当是异常类型，实际=${e.message}",
            e.message.startsWith("java.lang.ArrayIndexOutOfBoundsException"),
        )
        assertEquals(LogLevel.Crash, e.level)
        assertEquals("main", e.thread)
    }

    @Test
    fun entry_time_comes_from_report_header() {
        val e = CrashReportFormat.parse(realReport, fallback, zone)!!
        // 报告写的是本地时间 10:55:18.489（Asia/Shanghai）→ UTC 02:55
        val expected = java.time.LocalDateTime
            .parse("2026-11-28T10:55:18.489")
            .atZone(zone).toInstant()
        assertEquals(expected, e.time)
    }

    @Test
    fun raw_keeps_the_whole_report_including_stack() {
        val e = CrashReportFormat.parse(realReport, fallback, zone)!!
        // 展开与复制依赖 raw，堆栈一个字都不能少
        assertTrue(e.raw.contains("SlotTableKt.key"))
        assertTrue(e.raw.contains("ComposerImpl.endGroup"))
        assertTrue("raw 应保留报告头部", e.raw.contains("OnePlus PLQ110"))
    }

    @Test
    fun malformed_report_falls_back_to_file_time() {
        // 头部被截断（进程在写头部时就死了）：不能崩，也不能丢条目
        val truncated = "java.lang.OutOfMemoryError: boom"
        val e = CrashReportFormat.parse(truncated, fallback, zone)!!
        assertEquals(fallback, e.time)
        assertTrue(e.message.contains("OutOfMemoryError"))
    }

    @Test
    fun blank_text_yields_null() {
        assertNull(CrashReportFormat.parse("   \n\n ", fallback, zone))
    }

    /**
     * 反向保护：即使有人在报告里又塞回一段运行日志，
     * 解析结果也只能是一条崩溃条目 —— 那几行不该被识别成独立日志。
     */
    @Test
    fun embedded_runtime_log_lines_do_not_become_separate_entries() {
        val contaminated = realReport + "\n\n" +
            "10:55:14.350 [WARN] [LocalRepo] [main] 拉取标签 失败：没有配置远程仓库"
        val e = CrashReportFormat.parse(contaminated, fallback, zone)!!
        assertTrue(e.message.startsWith("java.lang.ArrayIndexOutOfBoundsException"))
        // 整份文本仍在 raw 里（原文完整），但不会被拆成第二条
        val asOne = listOfNotNull(CrashReportFormat.parse(contaminated, fallback, zone))
        assertEquals(1, asOne.size)
    }
}
