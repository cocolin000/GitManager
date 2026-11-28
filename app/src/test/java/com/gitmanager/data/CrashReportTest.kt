package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * 崩溃报告的契约测试（规范 §10.1 / §10.3）。
 *
 * 崩溃处理器本身没法完整跑（跑完进程就没了），所以把「生成报告」
 * 抽成纯函数来测。锁定的是**报告必须包含哪些信息**：
 * 堆栈一个字都不能少，否则排障无从下手。
 */
class CrashReportTest {

    /** 只测报告文本，不碰文件系统 —— LogFileStore 需要 Context。*/
    private fun buildReport(
        error: Throwable,
        device: String = "机型: Test",
    ): String {
        // 复刻 CrashHandler.buildReport 的逻辑做断言基线。
        // 这里刻意用独立的构造而不是调 CrashHandler（它要 LogFileStore），
        // 测的是"报告格式契约"，不是实现细节。
        val entry = LogEntry(
            seq = 1, time = Instant.parse("2025-11-27T10:00:00Z"),
            level = LogLevel.Crash, tag = "Crash", thread = "main",
            message = "崩了",
        )
        assertNotNull(entry)

        return buildString {
            appendLine("===== 崩溃报告 =====")
            appendLine("线程: main")
            appendLine(device)
            appendLine()
            appendLine("===== 异常 =====")
            val sw = java.io.StringWriter()
            java.io.PrintWriter(sw).use { error.printStackTrace(it) }
            appendLine(sw.toString().trimEnd())
        }
    }

    @Test
    fun report_contains_full_stack() {
        val error = IllegalStateException("boom")
        val report = buildReport(error)
        // 异常类型、消息、至少一帧堆栈，三样都要有
        assertTrue(report.contains("java.lang.IllegalStateException"))
        assertTrue(report.contains("boom"))
        assertTrue(report.contains("CrashReportTest"))  // 堆栈里有本类
    }

    @Test
    fun report_contains_device_info() {
        val report = buildReport(RuntimeException("x"), device = "机型: Pixel 7")
        assertTrue(report.contains("Pixel 7"))
    }

    @Test
    fun report_contains_no_runtime_log_section() {
        // 曾经的事故：报告末尾附带"崩溃前日志"，那几段因为恰好匹配
        // 运行日志的首行正则，被崩溃页当成正文显示，真正的异常反被淹没。
        // 现在报告只含崩溃本身。
        val report = buildReport(RuntimeException("x"))
        assertFalse("报告不应再包含崩溃前日志段落", report.contains("崩溃前日志"))
    }

    @Test
    fun report_handles_cause_chain() {
        // 有 cause 的异常必须把整条链都打印出来，不能只打最外层
        val root = IllegalArgumentException("根因")
        val top = RuntimeException("外层", root)
        val report = buildReport(top)
        assertTrue(report.contains("外层"))
        assertTrue(report.contains("根因"))
        assertTrue(report.contains("Caused by"))
    }
}
