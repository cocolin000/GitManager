package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 日志缓冲的行为。
 *
 * 重点不是"能不能存"，而是三条会出事的边界：
 *  1. 无上限 = 内存泄漏（持续写入的日志必然撑爆内存）
 *  2. 不脱敏 = token 泄漏（日志会被复制、发到 issue 里）
 *  3. 并发不安全 = 崩溃（多协程写入 + 遍历时 ConcurrentModificationException）
 */
class LogBufferTest {

    @Test
    fun keeps_entries_in_order() {
        val buf = LogBuffer()
        buf.log(LogLevel.Info, "A", "first")
        buf.log(LogLevel.Info, "B", "second")

        val snap = buf.snapshot()
        assertEquals(2, snap.size)
        // snapshot 是新 → 旧（列表直接渲染，最新的在上面）
        assertEquals("second", snap[0].message)
        assertEquals("first", snap[1].message)
    }

    @Test
    fun export_is_chronological() {
        val buf = LogBuffer()
        buf.log(LogLevel.Info, "T", "1")
        buf.log(LogLevel.Info, "T", "2")
        buf.log(LogLevel.Info, "T", "3")

        val lines = buf.exportText().lines()
        // 导出的文本给人读，必须正序
        assertTrue(lines[0].endsWith("1"))
        assertTrue(lines[2].endsWith("3"))
    }

    @Test
    fun buffer_is_bounded_and_drops_oldest() {
        val buf = LogBuffer(maxEntries = 100)
        repeat(250) { i ->
            buf.log(LogLevel.Info, "T", "msg-$i")
        }

        assertEquals("不能超过上限", 100, buf.size())

        // 保留的必须是最近 100 条（msg-150..msg-249）
        val all = buf.snapshot()
        assertEquals("msg-249", all.first().message)
        assertEquals("msg-150", all.last().message)
        assertTrue("最旧的必须被丢弃", all.none { it.message == "msg-0" })
    }

    @Test
    fun messages_are_redacted_on_write() {
        val buf = LogBuffer()
        buf.log(
            LogLevel.Error, "Api",
            "请求失败 token=ghp_abcdefghijklmnopqrstuvwxyz0123456789 url=https://api.github.com/repos",
        )

        val msg = buf.snapshot().first().message
        assertTrue("不能出现完整 token：$msg", !msg.contains("ghp_abcdefghijklmnopqrstuvwxyz0123456789"))
        assertTrue("脱敏后仍要能看出是 token 位置：$msg", msg.contains("ghp_"))
    }

    @Test
    fun authorization_header_is_redacted() {
        val buf = LogBuffer()
        buf.log(LogLevel.Info, "Http", "Authorization: Bearer abcdef1234567890xyz")

        val msg = buf.snapshot().first().message
        assertTrue("Bearer 后面的内容必须打码：$msg", !msg.contains("abcdef1234567890xyz"))
    }

    @Test
    fun filters_below_min_level() {
        val buf = LogBuffer()
        buf.minLevel = LogLevel.Warn
        buf.log(LogLevel.Debug, "T", "debug")
        buf.log(LogLevel.Info, "T", "info")
        buf.log(LogLevel.Warn, "T", "warn")
        buf.log(LogLevel.Error, "T", "error")

        // 被过滤掉的日志不应占用缓冲
        assertEquals(2, buf.size())
        val msgs = buf.snapshot().map { it.message }
        assertTrue("warn" in msgs)
        assertTrue("error" in msgs)
        assertTrue("info" !in msgs)
    }

    @Test
    fun level_filter_in_snapshot_is_inclusive() {
        val buf = LogBuffer()
        buf.log(LogLevel.Debug, "T", "d")
        buf.log(LogLevel.Info, "T", "i")
        buf.log(LogLevel.Warn, "T", "w")
        buf.log(LogLevel.Error, "T", "e")

        assertEquals(4, buf.snapshot(LogLevel.Debug).size)
        assertEquals(3, buf.snapshot(LogLevel.Info).size)
        assertEquals(2, buf.snapshot(LogLevel.Warn).size)
        assertEquals(1, buf.snapshot(LogLevel.Error).size)
        // 「及以上」必须包含所选级别本身
        assertEquals("e", buf.snapshot(LogLevel.Error).single().message)
    }

    @Test
    fun message_is_truncated_to_limit() {
        val buf = LogBuffer(maxMessageChars = 50)
        buf.log(LogLevel.Info, "T", "x".repeat(500))
        // 单条超长消息（比如整个响应体）不能撑爆缓冲
        assertEquals(50, buf.snapshot().first().message.length)
    }

    @Test
    fun clear_removes_everything() {
        val buf = LogBuffer()
        buf.log(LogLevel.Info, "T", "a")
        buf.log(LogLevel.Info, "T", "b")
        buf.clear()
        assertEquals(0, buf.size())
        assertTrue(buf.snapshot().isEmpty())
    }

    @Test
    fun seq_is_monotonic_and_unique() {
        val buf = LogBuffer()
        repeat(50) { buf.log(LogLevel.Info, "T", "m$it") }

        val seqs = buf.snapshot().map { it.seq }
        assertEquals("seq 必须唯一（LazyColumn 的 key 依赖它）", 50, seqs.toSet().size)
        assertEquals("最新的 seq 最大", 49L, seqs.max())
    }

    @Test
    fun observe_receives_new_entries() {
        val buf = LogBuffer()
        val seen = mutableListOf<String>()
        val stop = buf.observe { seen.add(it.message) }

        buf.log(LogLevel.Info, "T", "one")
        buf.log(LogLevel.Info, "T", "two")
        assertEquals(listOf("one", "two"), seen)

        stop()
        buf.log(LogLevel.Info, "T", "three")
        assertEquals("取消订阅后不该再收到", 2, seen.size)
    }

    @Test
    fun filtered_entries_are_not_observed() {
        val buf = LogBuffer()
        buf.minLevel = LogLevel.Warn
        val seen = mutableListOf<String>()
        buf.observe { seen.add(it.message) }

        buf.log(LogLevel.Debug, "T", "ignored")
        buf.log(LogLevel.Error, "T", "kept")
        // 被过滤的日志不该通知订阅者，否则 UI 会闪一下又消失
        assertEquals(listOf("kept"), seen)
    }

    @Test
    fun concurrent_writes_do_not_throw() {
        val buf = LogBuffer(maxEntries = 1000)
        val threads = (1..8).map { t ->
            Thread {
                repeat(200) { i -> buf.log(LogLevel.Info, "T$t", "m$i") }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        // 不抛异常且不超过上限即可（并发写丢一点是可接受的，崩溃不行）
        assertTrue(buf.size() <= 1000)
        assertNotNull(buf.snapshot())
    }

    @Test
    fun concurrent_write_while_reading_does_not_throw() {
        val buf = LogBuffer()
        val writer = Thread {
            repeat(500) { buf.log(LogLevel.Info, "T", "m$it") }
        }
        writer.start()

        // 边写边读：CopyOnWriteArrayList 保证遍历时不抛
        // ConcurrentModificationException
        repeat(200) { buf.snapshot() }
        writer.join()

        assertTrue(buf.size() > 0)
    }
}
