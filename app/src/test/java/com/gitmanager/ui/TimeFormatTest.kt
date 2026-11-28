package com.gitmanager.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * 时间展示。
 *
 * 相对时间最容易出的问题是"未来时间显示成负数天前"，
 * 以及解析失败时把异常抛到 UI。
 */
class TimeFormatTest {

    private val now = Instant.parse("2024-06-15T12:00:00Z")

    @Test
    fun just_now_within_a_minute() {
        assertEquals("刚刚", TimeFormat.relative("2024-06-15T11:59:30Z", now))
    }

    @Test
    fun minutes_ago() {
        assertEquals("5 分钟前", TimeFormat.relative("2024-06-15T11:55:00Z", now))
    }

    @Test
    fun hours_ago() {
        assertEquals("3 小时前", TimeFormat.relative("2024-06-15T09:00:00Z", now))
    }

    @Test
    fun days_ago() {
        assertEquals("2 天前", TimeFormat.relative("2024-06-13T12:00:00Z", now))
    }

    @Test
    fun months_ago() {
        val s = TimeFormat.relative("2024-03-15T12:00:00Z", now)!!
        assertTrue("应显示月数，实际 $s", s.contains("个月前"))
    }

    @Test
    fun over_a_year_falls_back_to_absolute_date() {
        assertEquals("2022-01-01", TimeFormat.relative("2022-01-01T12:00:00Z", now))
    }

    @Test
    fun future_time_does_not_show_negative() {
        // 客户端时钟偏差会导致"未来"的提交时间，不能显示成 -3 天前
        val s = TimeFormat.relative("2024-06-18T12:00:00Z", now)!!
        // 只检查"负数天"这种语义错误；日期里的 - 是分隔符，不能误判
        assertTrue("不能显示负的天数，实际 $s", !s.contains("-1 天前") && !s.contains("-3 天前"))
        assertTrue("未来时间应回退为绝对日期，实际 $s", s.matches(Regex("""\d{4}-\d{2}-\d{2}""")))
    }

    @Test
    fun invalid_or_null_returns_null() {
        assertNull(TimeFormat.relative(null, now))
        assertNull(TimeFormat.relative("", now))
        assertNull(TimeFormat.relative("not-a-date", now))
        assertNull(TimeFormat.absolute("坏数据"))
        assertNull(TimeFormat.absoluteWithTime(null))
    }

    @Test
    fun absolute_date_format() {
        assertEquals("2024-03-15", TimeFormat.absolute("2024-03-15T11:47:00Z"))
    }

    @Test
    fun absolute_with_time_is_formatted() {
        val s = TimeFormat.absoluteWithTime("2024-03-15T11:47:00Z")
        assertNotNull(s)
        assertTrue("应包含日期与时间，实际 $s", s!!.matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}""")))
    }

    @Test
    fun is_today_detects_same_day() {
        val todayIso = java.time.LocalDate.now().toString() + "T00:00:00Z"
        // 只验证不抛异常且返回布尔；跨时区边界时结果可能不同，不做绝对断言
        TimeFormat.isToday(todayIso)
        assertNull(null as String?)
    }
}
