package com.gitmanager.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * AppLog 门面。
 *
 * 重点是**在单元测试环境（无 Android 运行时）下不能抛异常**。
 * 这不是理论风险：接入日志后的第一次测试运行就崩了 ——
 * android.util.Log 在 JVM 上是 not-mocked 桩，调用即抛 RuntimeException。
 * 而 AppLog 被 TokenStore 这类"出错时最需要日志"的类调用，
 * 日志失败导致二次异常是最糟的连锁反应。
 */
class AppLogTest {

    @Before
    fun setUp() {
        AppLog.clear()
        AppLog.minLevel = LogLevel.Debug
    }

    @After
    fun tearDown() {
        AppLog.clear()
    }

    @Test
    fun logging_does_not_throw_without_android_runtime() {
        // 四个级别都跑一遍，任何一个炸了都说明 runCatching 没兜住
        AppLog.d("T", "debug")
        AppLog.i("T", "info")
        AppLog.w("T", "warn")
        AppLog.e("T", "error")

        assertEquals(4, AppLog.size())
    }

    @Test
    fun error_with_null_throwable_works() {
        // w()/e() 的 error 参数默认 null，调用点经常不传
        AppLog.w("T", "只有消息")
        AppLog.e("T", "只有消息")

        val msgs = AppLog.snapshot().map { it.message }
        assertTrue(msgs.all { it == "只有消息" })
    }

    @Test
    fun error_message_includes_type_but_not_stacktrace() {
        val e = IllegalStateException("磁盘已满")
        AppLog.e("T", "保存失败", e)

        val msg = AppLog.snapshot().single().message
        assertTrue("要带异常类型：$msg", msg.contains("IllegalStateException"))
        assertTrue("要带异常消息：$msg", msg.contains("磁盘已满"))
        assertTrue("不能带堆栈（会撑爆缓冲）：$msg", !msg.contains("\tat "))
    }

    @Test
    fun throwable_without_message_shows_type_only() {
        val e = RuntimeException()
        AppLog.e("T", "失败了", e)

        val msg = AppLog.snapshot().single().message
        assertTrue(msg.contains("RuntimeException"))
        assertTrue("不能出现空括号", !msg.contains("()"))
    }

    @Test
    fun min_level_gate_works_through_facade() {
        AppLog.minLevel = LogLevel.Error
        AppLog.i("T", "会被丢掉")
        AppLog.e("T", "保留")

        assertEquals(1, AppLog.size())
        assertEquals("保留", AppLog.snapshot().single().message)
    }

    @Test
    fun export_text_is_readable() {
        AppLog.i("Net", "请求开始")
        AppLog.e("Net", "请求失败")

        val text = AppLog.exportText()
        // 格式契约见规范 D.2：时间 [级别] [tag] [线程] 消息
        assertTrue("缺级别/tag：$text", text.contains("[INFO] [Net]"))
        assertTrue("缺级别/tag：$text", text.contains("[ERROR] [Net]"))
        assertTrue(text.contains("请求开始"))
        assertTrue(text.contains("请求失败"))
        // 首行必须是可解析的契约格式，否则导出的日志对方无法当作日志读
        val firstLine = text.lineSequence().first()
        assertTrue("首行不符合契约：$firstLine", LogFormat.LINE_REGEX.matchEntire(firstLine) != null)
    }

    @Test
    fun secrets_are_redacted_through_facade() {
        // 端到端确认：调用方写明文 token，缓冲区里必须已经是打码的
        AppLog.e("Api", "失败 token=ghp_abcdefghij1234567890xyz")
        val msg = AppLog.snapshot().single().message
        assertTrue("不能出现完整 token：$msg", !msg.contains("ghp_abcdefghij1234567890xyz"))
    }

    @Test
    fun clear_resets_size() {
        AppLog.i("T", "a")
        AppLog.clear()
        assertEquals(0, AppLog.size())
        assertTrue(AppLog.snapshot().isEmpty())
        assertNull(AppLog.snapshot().firstOrNull())
    }
}
