package com.gitmanager.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 时间展示。
 *
 * 规则：近期用相对时间（"3 天前"），超过一年用绝对日期。
 * 一律显示完整时间戳会让人一眼看不出"这是新的还是旧的"。
 */
object TimeFormat {

    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /**
     * @param iso GitHub 返回的 ISO8601，如 2024-03-15T11:47:00Z
     * @return 解析失败时返回 null —— 时间只是辅助信息，不该因此显示出错
     */
    fun relative(iso: String?, now: Instant = Instant.now()): String? {
        val instant = parse(iso) ?: return null
        val days = ChronoUnit.DAYS.between(instant, now)
        val minutes = ChronoUnit.MINUTES.between(instant, now)

        return when {
            // 未来时间（设备时钟偏差）直接按绝对时间显示。
            // 注意用 minutes 判断而不是 days：days 是整日差，
            // 未来 3 天以内 days 可能是 0 或负近 0，会漏进下面的分支。
            minutes < 0 -> absolute(iso)
            minutes < 1 -> "刚刚"
            minutes < 60 -> "${minutes} 分钟前"
            minutes < 60 * 24 -> "${minutes / 60} 小时前"
            days < 30 -> "$days 天前"
            days < 365 -> "${days / 30} 个月前"
            else -> absolute(iso)
        }
    }

    /**
     * 毫秒时间戳版本。
     *
     * git 的提交时间是 epoch 毫秒（不是 ISO 字符串），但展示规则
     * 必须和远端仓库列表完全一致 —— 所以转成 Instant 复用到 [relative]，
     * 不另写一套阈值判断（两套阈值迟早会不一致）。
     */
    fun relativeOrDate(millis: Long, now: Instant = Instant.now()): String {
        if (millis <= 0L) return "时间未知"
        val instant = Instant.ofEpochMilli(millis)
        // 直接复用 relative 的规则，但绕过它的 ISO 解析
        val iso = instant.toString()
        return relative(iso, now) ?: absolute(iso) ?: "时间未知"
    }

    /** 绝对日期（yyyy-MM-dd）。*/
    fun absolute(iso: String?): String? {
        val instant = parse(iso) ?: return null
        return dateFormatter.format(instant.atZone(ZoneId.systemDefault()))
    }

    /** 绝对日期+时间，详情页用。*/
    fun absoluteWithTime(iso: String?): String? {
        val instant = parse(iso) ?: return null
        return dateTimeFormatter.format(instant.atZone(ZoneId.systemDefault()))
    }

    private fun parse(iso: String?): Instant? {
        if (iso.isNullOrBlank()) return null
        return runCatching { Instant.parse(iso) }.getOrNull()
    }

    /** 今天是否是同一自然日，用于"今天 14:30"这类展示。*/
    fun isToday(iso: String?): Boolean {
        val instant = parse(iso) ?: return false
        val d = instant.atZone(ZoneId.systemDefault()).toLocalDate()
        return d == LocalDate.now()
    }
}
