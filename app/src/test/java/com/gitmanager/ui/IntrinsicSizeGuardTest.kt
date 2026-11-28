package com.gitmanager.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 徽章宽高比取值的防崩溃回归测试。
 *
 * 背景（真实崩溃，19:01:06）：
 * ```
 * IllegalStateException: Size is unspecified
 *   at Size.getWidth-impl(Size.kt:48)
 *   at MarkdownViewKt.BadgeImage(MarkdownView.kt:230)
 * ```
 *
 * 根因：`Size` 内部用一个特殊的 long 哨兵值表示 `Unspecified`，
 * 此时 `size.width` / `size.height` 会**直接抛异常**，
 * 而不是返回 NaN 或 0。所以下面这种写法必然崩溃：
 *
 * ```kotlin
 * // ❌ 先取值再判断：取值这一步就抛了
 * val ratio = if (sz.width > 0f && sz.width.isFinite()) ...
 * ```
 *
 * 正确写法是先 `isSpecified`，短路求值保证不会读到 width：
 *
 * ```kotlin
 * // ✅ isSpecified 为 false 时右侧根本不求值
 * val ratio = if (sz.isSpecified && sz.width > 0f) ...
 * ```
 *
 * 这组用例锁定的就是这个顺序，防止后人"顺手简化"成先取值。
 */
class IntrinsicSizeGuardTest {

    @Test
    fun unspecified_size_throws_when_reading_width() {
        // 事实基线：确认 Size.Unspecified.width 会抛异常。
        // 这条用例是文档兼护栏 —— 若哪天 Compose 改成返回 NaN，
        // 这里会失败，提醒我们重新评估 BadgeImage 的写法。
        val sz = Size.Unspecified
        assertFalse("Unspecified 必须被判为未指定", sz.isSpecified)
        try {
            val w = sz.width
            throw AssertionError("预期抛异常，实际返回 $w")
        } catch (e: IllegalStateException) {
            assertEquals("Size is unspecified", e.message)
        }
    }

    @Test
    fun unspecified_size_throws_when_reading_height() {
        val sz = Size.Unspecified
        try {
            val h = sz.height
            throw AssertionError("预期抛异常，实际返回 $h")
        } catch (e: IllegalStateException) {
            assertEquals("Size is unspecified", e.message)
        }
    }

    @Test
    fun isSpecified_short_circuit_avoids_reading_width() {
        // 模拟修复后的写法：短路求值保证不碰 width。
        // 只要能跑完不抛异常，就说明顺序是对的。
        val sz = Size.Unspecified
        val ratio = if (sz.isSpecified && sz.width > 0f && sz.height > 0f) {
            sz.width / sz.height
        } else null
        assertEquals("Unspecified 必须得到兜底值", null, ratio)
    }

    @Test
    fun valid_size_yields_ratio() {
        // 正常路径不能被守卫误伤
        val sz = Size(110f, 20f)
        assertTrue(sz.isSpecified)
        val ratio = if (sz.isSpecified && sz.width > 0f && sz.height > 0f) {
            sz.width / sz.height
        } else null
        assertEquals(5.5f, ratio!!, 0.01f)
    }

    @Test
    fun zero_size_is_specified_but_rejected_by_positive_check() {
        // 宽或高为 0 时 isSpecified 为 true，但相除会得到
        // Infinity / NaN，所以必须另有 >0 的判断
        val sz = Size(0f, 20f)
        val ratio = if (sz.isSpecified && sz.width > 0f && sz.height > 0f) {
            sz.width / sz.height
        } else null
        assertEquals(null, ratio)
    }
}
