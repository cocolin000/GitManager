package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 文件命名的测试（规范 D.6）。
 *
 * 文件名同时决定「跨文件回溯读哪些」和「清理删哪些」：
 * 解析错会导致昨晚的日志读不到、或误删今天的日志。
 */
class LogFileNamesTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun names含前缀和日期() {
        val t = Instant.parse("2025-11-27T02:00:00Z") // 上海 10:00
        assertEquals("crash-2025-11-27.log", LogFileNames.crash(t, zone))
        assertEquals("runtime-2025-11-27.log", LogFileNames.runtime(t, zone))
    }

    @Test
    fun dateOf_能解析自己生成的名字() {
        val t = Instant.parse("2025-11-27T02:00:00Z")
        val name = LogFileNames.crash(t, zone)
        assertEquals(LocalDate.of(2025, 11, 27), LogFileNames.dateOf(name))
    }

    @Test
    fun dateOf_日期跨月跨年也正确() {
        assertEquals(
            LocalDate.of(2025, 1, 1),
            LogFileNames.dateOf("runtime-2025-01-01.log"),
        )
        assertEquals(
            LocalDate.of(2024, 12, 31),
            LogFileNames.dateOf("crash-2024-12-31.log"),
        )
    }

    @Test
    fun dateOf_非法名返回() {
        // 返回 null 的会被清理逻辑直接删掉，所以这里必须严格
        assertNull(LogFileNames.dateOf("crash-abc.log"))
        assertNull(LogFileNames.dateOf("weird.txt"))
        assertNull(LogFileNames.dateOf(""))
        assertNull(LogFileNames.dateOf("crash.log"))
    }

    @Test
    fun dateOf_tmp文件解析出日期_但isLogFile排除它() {
        // .tmp 是写盘中途的临时文件，重命名前不能被当成正式日志读
        assertFalse(LogFileNames.isLogFile("crash-2025-11-27.log.tmp"))
        assertTrue(LogFileNames.isLogFile("crash-2025-11-27.log"))
    }

    @Test
    fun 时区决定归哪一天() {
        // 同一瞬间：UTC 还是 27 号，上海已经是 28 号。
        // 按本地时区切文件，用户零点后仍能看到"今天"的日志
        val t = Instant.parse("2025-11-27T17:00:00Z")
        assertEquals("crash-2025-11-27.log", LogFileNames.crash(t, ZoneId.of("UTC")))
        assertEquals("crash-2025-11-28.log", LogFileNames.crash(t, zone))
    }
}
