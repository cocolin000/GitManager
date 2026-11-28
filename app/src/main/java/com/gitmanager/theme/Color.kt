package com.gitmanager.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.pow

/**
 * 对比度工具（规范 §2.3）。
 *
 * 背景色一旦可变（品牌色、动态取色），前景色就必须算出来，
 * 不能写死 Color.White —— 浅色底上白字的对比度会掉到 1.3，文字基本不可见。
 */
object Contrast {

    /**
     * 按背景亮度自动选黑/白前景。
     *
     * 阈值 0.1791 不是猜的：解 (1.05)/(L+0.05) = (L+0.05)/0.05
     * 得 L ≈ 0.1791，此时黑白对比度恰好相等。
     */
    fun inkFor(background: Color): Color =
        if (background.relativeLuminance() > 0.1791f) Color.Black else Color.White

    /**
     * WCAG 相对亮度。
     *
     * 这里自行实现而不调 android.graphics.Color：framework 方法在 JVM 单测里
     * 是 not mocked，会直接抛异常，配色逻辑就无法被测试守护（规范 §2.4）。
     */
    fun Color.relativeLuminance(): Float {
        fun channel(c: Float): Float =
            if (c <= 0.03928f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
        return 0.2126f * channel(red) + 0.7152f * channel(green) + 0.0722f * channel(blue)
    }

    /** 两色对比度，用于测试守护（规范 §10.4）。*/
    fun ratio(a: Color, b: Color): Float {
        val la = a.relativeLuminance()
        val lb = b.relativeLuminance()
        val light = maxOf(la, lb)
        val dark = minOf(la, lb)
        return (light + 0.05f) / (dark + 0.05f)
    }
}

/**
 * 品牌种子色。
 *
 * 选深蓝灰而不是 GitHub 的绿：绿色在浅色模式下对比度很容易不达标
 * （规范 §2.3 记录的真实事故来自最浅的绿 #2FA96E，白字对比度仅 2.99）。
 */
private val SeedBlue = Color(0xFF2F6FB0)

private val LightBase = lightColorScheme()
private val DarkBase = darkColorScheme()

/**
 * 由种子色派生完整配色（规范 §2.4）。
 *
 * 只改需要品牌感的角色，其余继承 Material 默认值 ——
 * 全量手配 20 个色容易产生不一致的灰阶。
 */
fun schemeFor(seed: Color = SeedBlue, dark: Boolean): ColorScheme {
    val base = if (dark) DarkBase else LightBase
    // 深色模式下必须把种子色提亮再当 primary 用。
    //
    // 这不是审美问题：种子色是按浅色底挑的，直接放到深色背景上，
    // 同一个 #6B4BA1 对 #1B1B1F 的对比度只有 2.57 —— 当图标/文字色
    // 用时几乎糊在背景里。Material3 自己的深色方案也是这么做的
    // （深色主题的 primary 取 tone 80 的浅色调，而不是 seed 本身）。
    val primary = primaryFor(seed, base.background)
    val container = containerFor(primary, dark)
    return base.copy(
        primary = primary,
        onPrimary = Contrast.inkFor(primary),
        primaryContainer = container,
        onPrimaryContainer = Contrast.inkFor(container),
        secondary = primary,
        onSecondary = Contrast.inkFor(primary),
    )
}

/**
 * 让种子色在给定背景上可读。
 *
 * 浅色模式下种子色本身就够暗，原样返回；深色模式下沿 HSV 的 V 轴
 * 逐步提亮，直到与背景对比度达到 4.5（AA 正文标准）。
 * 同时小幅降饱和：单纯提亮会让某些色（如靛蓝）发灰发白，
 * 降一点饱和能让提亮后的色相更接近原意。
 *
 * 找不到达标值就返回白色 —— 白对任何深色底都远超 4.5，
 * 这是兜底，不是正常路径。
 */
private fun primaryFor(seed: Color, background: Color): Color {
    if (Contrast.ratio(seed, background) >= 4.5f) return seed

    val hsv = rgbToHsv(seed.red, seed.green, seed.blue)
    val h = hsv[0]
    val s0 = hsv[1]

    // 先只提亮（保持饱和），再逐步降饱和；两层循环覆盖
    // 「提亮不够」和「提亮后发灰」两类情况
    for (satScale in listOf(1f, 0.9f, 0.8f, 0.7f, 0.6f, 0.5f, 0.4f)) {
        val s = s0 * satScale
        var v = hsv[2]
        while (v <= 1.0001f) {
            val c = hsvToColor(h, s, v)
            if (Contrast.ratio(c, background) >= 4.5f) return c
            v += 0.02f
        }
    }
    return Color.White
}

/** 同色相、低饱和的容器色，避免卡片过艳导致正文对比度不可控。*/
private fun containerFor(seed: Color, dark: Boolean): Color {
    val hsv = rgbToHsv(seed.red, seed.green, seed.blue)
    return if (dark) hsvToColor(hsv[0], hsv[1] * 0.18f, 0.26f)
    else hsvToColor(hsv[0], hsv[1] * 0.12f, 0.96f)
}

private fun rgbToHsv(r: Float, g: Float, b: Float): FloatArray {
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val d = max - min
    val h = when {
        d == 0f -> 0f
        max == r -> (60f * ((g - b) / d) + 360f) % 360f
        max == g -> 60f * ((b - r) / d) + 120f
        else -> 60f * ((r - g) / d) + 240f
    }
    val s = if (max == 0f) 0f else d / max
    return floatArrayOf(h, s, max)
}

private fun hsvToColor(h: Float, s: Float, v: Float): Color {
    val c = v * s
    val hh = (h % 360f) / 60f
    val x = c * (1f - abs(hh % 2f - 1f))
    val (r1, g1, b1) = when (hh.toInt()) {
        0 -> Triple(c, x, 0f)
        1 -> Triple(x, c, 0f)
        2 -> Triple(0f, c, x)
        3 -> Triple(0f, x, c)
        4 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val m = v - c
    return Color(
        red = (r1 + m).coerceIn(0f, 1f),
        green = (g1 + m).coerceIn(0f, 1f),
        blue = (b1 + m).coerceIn(0f, 1f),
    )
}

/** 成功语义色：绿在任何主题下都应表达"成功"，故不随主题变化（规范 §1.2）。*/
val SemanticSuccess: Color = Color(0xFF3FB950)
