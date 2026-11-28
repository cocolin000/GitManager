package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * 日志格式的契约测试（规范 §10.3）。
 *
 * 首行格式是**解析契约**，格式一改历史日志就解析不出来。
 * 这些用例锁定的就是这个契约，改动格式时必须同步更新。
 */
class LogFormatTest {

    private fun entry(
        message: String = "hello",
        level: LogLevel = LogLevel.Info,
        tag: String = "App",
        thread: String = "main",
        raw: String = "",
    ) = LogEntry(
        seq = 1,
        time = Instant.parse("2025-11-27T10:00:00Z"),
        level = level,
        tag = tag,
        thread = thread,
        message = message,
        raw = raw,
    )

    @Test
    fun header_has_contract_fields() {
        val line = LogFormat.header(entry(level = LogLevel.Error, tag = "Net", thread = "IO-1"))
        // 必须含级别、tag、线程、消息四要素
        assertTrue(line.contains("[ERROR]"))
        assertTrue(line.contains("[Net]"))
        assertTrue(line.contains("[IO-1]"))
        assertTrue(line.endsWith("hello"))
    }

    @Test
    fun header_matches_its_own_regex() {
        // 自产自解析：header 生成的文本必须能被 LINE_REGEX 解析回去。
        // 这条如果挂了，说明写入与读取两侧的格式已经不一致。
        val line = LogFormat.header(entry(tag = "ToolAudit", thread = "main"))
        assertNotNull("自己的 header 解析不出来：$line", LogFormat.LINE_REGEX.matchEntire(line))
    }

    @Test
    fun parse_single_entry() {
        val text = "10:00:00.123 [INFO] [App] [main] 启动完成"
        val list = LogFormat.parse(text)
        assertEquals(1, list.size)
        with(list[0]) {
            assertEquals(LogLevel.Info, level)
            assertEquals("App", tag)
            assertEquals("main", thread)
            assertEquals("启动完成", message)
        }
    }

    @Test
    fun parse_keeps_stack_as_part_of_same_entry() {
        // 关键契约：堆栈续行不能切成独立条目。
        // 曾经给每行加前缀，导致一个崩溃被切成十几条日志。
        val text = """
            10:00:00.123 [ERROR] [Crash] [main] 崩溃了
            java.lang.IllegalStateException: boom
            """.trimIndent()
        val list = LogFormat.parse(text)
        assertEquals("堆栈被切成了多条", 1, list.size)
        assertTrue(list[0].raw.contains("IllegalStateException"))
        // 堆栈必须能从 raw 里取出来
        assertNotNull(list[0].stackOrNull())
    }

    @Test
    fun parse_multiple_entries_with_stacks() {
        val text = buildString {
            appendLine("10:00:00.100 [INFO] [A] [main] 第一条")
            appendLine("10:00:00.200 [ERROR] [B] [IO] 第二条")
            appendLine("  at foo(Bar.kt:1)")
            appendLine("  at baz(Qux.kt:2)")
            appendLine("10:00:00.300 [INFO] [C] [main] 第三条")
        }
        val list = LogFormat.parse(text)
        assertEquals(3, list.size)
        assertEquals("第一条", list[0].message)
        assertTrue(list[1].raw.contains("Bar.kt:1"))
        assertEquals("第三条", list[2].message)
    }

    @Test
    fun parse_ignores_orphan_continuation_at_start() {
        // 文件被截断时开头可能是孤儿续行。宁可丢也不猜。
        val text = buildString {
            appendLine("  at orphan(Broken.kt:9)")
            appendLine("10:00:00.123 [INFO] [App] [main] 正常")
        }
        val list = LogFormat.parse(text)
        assertEquals(1, list.size)
        assertEquals("正常", list[0].message)
    }

    @Test
    fun parse_empty_returns_empty() {
        assertTrue(LogFormat.parse("").isEmpty())
        assertTrue(LogFormat.parse("   \n\n").isEmpty())
    }

    @Test
    fun roundtrip_render_then_parse() {
        // 写盘用 render，读回用 parse。两者必须互逆。
        val original = entry(message = "写入", tag = "Round", thread = "worker")
        val withStack = original.copy(raw = "写入\njava.io.IOException: disk")
        val text = LogFormat.render(withStack)

        val parsed = LogFormat.parse(text)
        assertEquals(1, parsed.size)
        assertEquals("Round", parsed[0].tag)
        assertEquals("worker", parsed[0].thread)
        assertTrue(parsed[0].raw.contains("IOException"))
    }

    @Test
    fun unknown_level_falls_back_to_info() {
        // 级别解析必须容错：未知级别归 Info 而不是丢整条
        val text = "10:00:00.123 [TRACE] [App] [main] 未知级别"
        val list = LogFormat.parse(text)
        assertEquals(1, list.size)
        assertEquals(LogLevel.Info, list[0].level)
    }

    @Test
    fun stableKey_does_not_depend_on_list_index() {
        // 展开键必须由内容派生。两条不同日志的键必须不同，
        // 否则手风琴会展开到错误的卡片。
        val a = entry(message = "A").copy(seq = 1)
        val b = entry(message = "B").copy(seq = 2)
        assertTrue(a.stableKey() != b.stableKey())
        // 同一内容重复调用必须稳定
        assertEquals(a.stableKey(), a.stableKey())
    }

    @Test
    fun firstLine_只取首行() {
        val e = entry(message = "首行\n第二行")
        assertEquals("首行", e.firstLine())
    }

    @Test
    fun stackOrNull_no_stack_returns_null() {
        assertNull(entry(message = "无堆栈").stackOrNull())
    }

    @Test
    fun fullText_prefers_raw() {
        // raw 含堆栈时必须用 raw，不能退回首行（否则复制丢堆栈）
        val e = entry(message = "首行", raw = "首行\nstack")
        assertEquals("首行\nstack", e.fullText())
    }
}
