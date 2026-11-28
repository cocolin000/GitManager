package com.gitmanager.update

/**
 * 版本号比较。
 *
 * ## 为什么不能直接比字符串
 * "0.9.0" > "0.13.0" 在字典序下成立，但语义上 0.13.0 更新。
 * 用字符串比较会让每次发版都"看起来是最新版"，用户永远收不到提示 ——
 * 而且这种错误完全静默，不会有人报 bug，只会让人觉得"这功能没用"。
 *
 * ## 支持的形式
 * - `1.2.3`、`v1.2.3`（前缀 v 忽略，GitHub tag 习惯带）
 * - `1.2` （缺的段按 0 处理，等价于 1.2.0）
 * - `1.2.3-beta.1`（预发布后缀：先比数字段，数字相同则**有后缀的算更旧**，
 *    符合 semver 约定，也让 beta 不会盖过正式版）
 *
 * 设计成纯函数、不依赖 Android，这样能被单测覆盖。
 */
object VersionComparator {

    /**
     * @return 正数表示 [a] 比 [b] 新，负数表示更旧，0 表示等价
     */
    fun compare(a: String, b: String): Int {
        val (aNums, aPre) = split(a)
        val (bNums, bPre) = split(b)

        val len = maxOf(aNums.size, bNums.size)
        for (i in 0 until len) {
            val x = aNums.getOrElse(i) { 0 }
            val y = bNums.getOrElse(i) { 0 }
            if (x != y) return if (x > y) 1 else -1
        }

        // 数字段完全相同，比较预发布标记：
        // 有后缀的 < 无后缀的（1.0.0-beta < 1.0.0）
        return when {
            aPre == null && bPre == null -> 0
            aPre == null -> 1
            bPre == null -> -1
            else -> aPre.compareTo(bPre)
        }
    }

    /** [candidate] 是否比 [current] 更新（是否该提示更新）。*/
    fun isNewer(candidate: String, current: String): Boolean =
        compare(candidate, current) > 0

    private fun split(raw: String): Pair<List<Int>, String?> {
        val trimmed = raw.trim().removePrefix("v").removePrefix("V")
        if (trimmed.isEmpty()) return emptyList<Int>() to null

        // 预发布后缀：第一个 '-' 之后全部算后缀
        val dash = trimmed.indexOf('-')
        val numericPart = if (dash >= 0) trimmed.substring(0, dash) else trimmed
        val pre = if (dash >= 0) trimmed.substring(dash + 1).ifBlank { null } else null

        // 段内可能带非数字（如 "1.2.3+build"），按 '+' 截断
        val cleaned = numericPart.substringBefore('+')
        val nums = cleaned.split('.').map { seg ->
            // 只取开头的数字，"3rc1" 这种脏 tag 也不至于让整次检查抛异常
            seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
        return nums to pre
    }
}
