package com.gitmanager.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 对比度守护（规范 §10.4）。
 *
 * 这类测试的价值：配色改动不会在编译期报错，也不会被肉眼发现，
 * 只有测出来才不会上线后变成「看不清的按钮」。
 */
class ContrastTest {

    private val WCAG_AA_NORMAL = 4.5f
    private val WCAG_AA_LARGE = 3.0f

    @Test
    fun inkFor_picks_black_on_light_background() {
        assertEquals(Color.Black, Contrast.inkFor(Color.White))
        assertEquals(Color.Black, Contrast.inkFor(Color(0xFFFFF59D)))
    }

    @Test
    fun inkFor_picks_white_on_dark_background() {
        assertEquals(Color.White, Contrast.inkFor(Color.Black))
        assertEquals(Color.White, Contrast.inkFor(Color(0xFF1A1A1A)))
    }

    @Test
    fun inkFor_threshold_is_where_contrast_flips() {
        // 规范给出的 0.1791 阈值：黑白对比度在此处相等
        val equalPoint = Color(0xFF787878)
        assertTrue(
            "阈值附近两色对比度应接近",
            Contrast.ratio(Contrast.inkFor(equalPoint), equalPoint) >= 4.0f
        )
    }

    @Test
    fun primary_on_primary_meets_wcag_aa() {
        listOf(true, false).forEach { dark ->
            val scheme = schemeFor(dark = dark)
            val r = Contrast.ratio(scheme.primary, scheme.onPrimary)
            assertTrue(
                "主色与其前景对比度应 >= $WCAG_AA_NORMAL，实际 $r（dark=$dark）",
                r >= WCAG_AA_NORMAL
            )
        }
    }

    @Test
    fun primaryContainer_on_container_meets_wcag_aa() {
        listOf(true, false).forEach { dark ->
            val scheme = schemeFor(dark = dark)
            val r = Contrast.ratio(scheme.primaryContainer, scheme.onPrimaryContainer)
            assertTrue(
                "容器色对比度应 >= $WCAG_AA_NORMAL，实际 $r（dark=$dark）",
                r >= WCAG_AA_NORMAL
            )
        }
    }

    @Test
    fun body_text_on_background_meets_wcag_aa() {
        listOf(true, false).forEach { dark ->
            val scheme = schemeFor(dark = dark)
            val r = Contrast.ratio(scheme.onBackground, scheme.background)
            assertTrue(
                "正文对比度应 >= $WCAG_AA_NORMAL，实际 $r（dark=$dark）",
                r >= WCAG_AA_NORMAL
            )
        }
    }

    @Test
    fun secondary_text_on_surface_meets_wcag_aa() {
        // onSurfaceVariant 用来放说明文字，也不能糊
        listOf(true, false).forEach { dark ->
            val scheme = schemeFor(dark = dark)
            val r = Contrast.ratio(scheme.onSurfaceVariant, scheme.surface)
            assertTrue(
                "次要文字对比度应 >= $WCAG_AA_NORMAL，实际 $r（dark=$dark）",
                r >= WCAG_AA_NORMAL
            )
        }
    }

    @Test
    fun error_color_visible_on_background() {
        listOf(true, false).forEach { dark ->
            val scheme = schemeFor(dark = dark)
            val r = Contrast.ratio(scheme.error, scheme.background)
            assertTrue("错误色应可辨识，实际 $r（dark=$dark）", r >= WCAG_AA_LARGE)
        }
    }

    @Test
    fun dark_and_light_schemes_differ() {
        val d = schemeFor(dark = true)
        val l = schemeFor(dark = false)
        assertTrue("深色模式背景必须与浅色不同", d.background != l.background)
        assertTrue("深色模式正文色必须与浅色不同", d.onBackground != l.onBackground)
    }

    @Test
    fun white_ink_on_brand_seed_check() {
        // 规范提到的真实事故：浅绿 #2FA96E 上白字对比度仅 2.99，不达标。
        // 验证我们的 inkFor 不会给它配白字。
        val lightGreen = Color(0xFF2FA96E)
        val ink = Contrast.inkFor(lightGreen)
        val r = Contrast.ratio(ink, lightGreen)
        assertTrue("浅绿底应选黑字而不是白字，实际对比度 $r", r >= WCAG_AA_NORMAL)
    }

    @Test
    fun ratio_is_symmetric() {
        val a = Color(0xFF2F6FB0)
        val b = Color.White
        assertEquals(Contrast.ratio(a, b), Contrast.ratio(b, a), 0.001f)
    }
}
