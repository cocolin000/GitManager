package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * 文件命名与保留策略的测试（规范 D.6）。
 *
 * 文件名是**跨文件回溯**与**按天清理**的唯一时间依据，
 * 命名一错，要么读到旧日志读取不到，要么清理清错。
 */
class LogPruneTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun fileDate_format_is_yyyy_MM_dd() {
        val t = Instant.parse("2025-11-27T02:30:00Z") // 上海时间 11-27 10:30
        assertEquals("2025-11-27", LogFormat.fileDate(t, zone))
    }

    @Test
    fun fileDate_respects_timezone() {
        // 同一时刻在不同时区应归属不同日期：这正是零点后读不到
        // 昨晚日志的根源，必须按用户本地时区切文件
        val t = Instant.parse("2025-11-27T17:00:00Z") // UTC 17:00 = 上海次日 01:00
        assertEquals("2025-11-27", LogFormat.fileDate(t, ZoneId.of("UTC")))
        assertEquals("2025-11-28", LogFormat.fileDate(t, zone))
    }

    @Test
    fun header_time_has_millis() {
        // 首行时间必须精确到毫秒（规范 D.2）：同一秒内多条日志要能区分
        val t = Instant.parse("2025-11-27T10:00:00.123Z")
        val s = LogFormat.formatTime(t, zone)
        assertEquals(12, s.length) // HH:mm:ss.SSS
        assertTrue(s.endsWith(".123"))
    }

    private fun assertTrue(b: Boolean) = org.junit.Assert.assertTrue(b)
}
