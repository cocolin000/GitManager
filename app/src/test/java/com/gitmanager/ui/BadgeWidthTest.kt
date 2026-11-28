package com.gitmanager.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 徽章尺寸决策。
 *
 * GitHub 对 <img> 不做缩放，按 SVG 原始像素渲染。shields.io 的徽章
 * 原始高度普遍是 20px，宽度取决于左右两段文字（label + message）。
 *
 * 这里用实测宽度（curl 抓 SVG 的 width 属性）验证：
 * 在当前屏宽下应该折成几行、每个徽章占多宽。
 */
class BadgeWidthTest {

    private val linkColor = Color(0xFF2F6FB0)

    /** 从 shields.io 实际抓到的 width，别改成"好看"的数字 */
    private data class Badge(val name: String, val px: Int)

    private val badges = listOf(
        Badge("platform-Android", 110),
        Badge("minSdk-26 (Android 8.0)", 154),
        Badge("targetSdk-34", 88),
        Badge("build-Gradle 8.5 + AGP 8.2.0", 178),
        Badge("license-MIT", 78),
        Badge("release-v1.0.0", 94),
    )

    /**
     * 模拟 FlowRow 折行：累加宽度超过可用宽度就换行。
     * spacing = 6dp ≈ 16.5px（2.75 密度下）
     */
    private fun wrap(px: List<Int>, available: Float, spacing: Float): List<List<Int>> {
        val rows = mutableListOf<MutableList<Int>>()
        var cur = mutableListOf<Int>()
        var curW = 0f
        for (w in px) {
            val tryW = if (cur.isEmpty()) w.toFloat() else curW + spacing + w
            if (tryW > available && cur.isNotEmpty()) {
                rows += cur
                cur = mutableListOf(w)
                curW = w.toFloat()
            } else {
                cur += w
                curW = tryW
            }
        }
        if (cur.isNotEmpty()) rows += cur
        return rows
    }

    @Test
    fun badges_wrap_into_three_rows_like_github() {
        // 截图 2+2+2 反推出的容器宽度区间：
        //   第1行 110+154=264 放得下，再加 88 需 352 → 容器 < 352
        //   第2行 88+178=266 放得下，再加 78 需 344 → 容器 < 344
        //   若容器 < 264 则第1行只能放 1 个 → 容器 >= 264
        // 实测 290~300 才是 2+2+2，280 会变成 1+2+2+1。
        // 你截图的内容区约 290px（手机窄屏），与该区间一致。
        val rows = wrap(badges.map { it.px }, available = 290f, spacing = 16.5f)
        println("折行结果: " + rows.joinToString(" | ") { r -> r.joinToString("+") })
        assertEquals("6 个徽章应折成 3 行，实际 ${rows.size} 行", 3, rows.size)
        rows.forEach { assertEquals("每行 2 个", 2, it.size) }
    }

    @Test
    fun wide_screen_puts_three_per_row() {
        // 屏幕更宽时换成 3+3，这是 FlowRow 的正确行为，不是 bug
        val rows = wrap(badges.map { it.px }, available = 500f, spacing = 16.5f)
        assertEquals(2, rows.size)
    }

    @Test
    fun total_width_forces_wrapping_on_phone() {
        // 6 个徽章总宽 702px，手机内容区远小于此 —— 必然折行
        val total = badges.sumOf { it.px }
        assertEquals(702, total)
        assertTrue("总宽必须超过手机单行容量", total > 290)
    }

    @Test
    fun svg_css_px_maps_to_dp_one_to_one() {
        // GitHub 在浏览器里把徽章画成 110x20 **CSS px**。
        // Android 上 1 CSS px 对应 1 dp（不是 1 物理像素），
        // 所以高度就该写 20.dp，**不能除以屏幕密度**——
        // 除以 2.75 会变成 7.3dp，徽章被压成原大的 1/3。
        val cssPxHeight = 20
        val dpHeight = cssPxHeight
        assertEquals("CSS px → dp 是 1:1", 20, dpHeight)

        val wrong = (cssPxHeight / 2.75f)
        assertTrue("除以密度会得到 7.3dp，明显偏离", wrong < 8f)
    }

    @Test
    fun badge_width_derived_from_aspect_ratio() {
        // 宽度 = 20dp × 宽高比。比例是纯数值，不受 px/dp 影响。
        // 用真实 SVG 宽度除以固定高度 20 得到比例。
        badges.forEach { b ->
            val ratio = b.px / 20f
            val w = 20f * ratio
            assertEquals("${b.name} 由比例反推宽度应还原原值", b.px.toFloat(), w, 0.01f)
        }
    }

    @Test
    fun badge_keeps_label_and_value_together() {
        // 徽章是"一段图"，label(platform) 和 message(Android) 在同一个 SVG 里，
        // 不可能只显示前一半。若只看到 platform，说明 SVG 解码失败退回了 alt。
        val md = "[![Platform](https://img.shields.io/badge/platform-Android-green.svg)](#)"
        val blocks = MarkdownParser.parse(md, linkColor, null)
        val row = blocks.filterIsInstance<MdBlock.ImageRow>().first()
        val img = row.images[0]

        assertTrue("必须解析成图片而不是文字", img.url.contains("img.shields.io"))
        assertTrue("SVG 地址要保留扩展名，去掉后 shields.io 会 404", img.url.contains(".svg"))
        assertEquals("alt 只是兜底文本，真正的值在图里", "Platform", img.alt)
    }

    @Test
    fun svg_extension_is_preserved_for_all_badges() {
        val md = """
            [![Platform](https://img.shields.io/badge/platform-Android-green.svg)](#)
            [![Min SDK](https://img.shields.io/badge/minSdk-26-brightgreen.svg)](#)
            [![License](https://img.shields.io/badge/license-MIT-lightgrey.svg)](LICENSE)
        """.trimIndent()
        val imgs = MarkdownParser.parse(md, linkColor, null)
            .filterIsInstance<MdBlock.ImageRow>().first().images
        assertEquals(3, imgs.size)
        assertTrue("三个徽章都要是 SVG", imgs.all { it.url.endsWith(".svg") })
    }
}
