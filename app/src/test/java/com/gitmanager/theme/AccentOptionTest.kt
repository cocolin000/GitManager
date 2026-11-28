package com.gitmanager.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 主题色选项的守护测试。
 *
 * 主题色是"看起来没问题但实际可能不可读"的典型：
 * 选一个亮黄做 primary，派生出来的 onPrimary 白字对比度会掉到 1.5，
 * 编译期查不出、肉眼在小屏上也不明显。
 *
 * 所以这里对**每一个**选项、在浅色和深色两种模式下，
 * 都实测对比度。新增颜色若不达标会直接失败。
 */
class AccentOptionTest {

    /** WCAG AA：正文 4.5，大字/图标 3.0 */
    private val AA_NORMAL = 4.5f
    private val AA_LARGE = 3.0f

    @Test
    fun `默认色是蓝色且 key 稳定`() {
        assertEquals("blue", AccentOption.Default.key)
        // key 是持久化到 SharedPreferences 的，改了会导致老用户设置丢失
        assertEquals("blue", AccentOption.Blue.key)
    }

    @Test
    fun `所有 key 唯一`() {
        val keys = AccentOption.entries.map { it.key }
        assertEquals("key 重复会让设置还原到错误的颜色", keys.size, keys.toSet().size)
    }

    @Test
    fun `所有 label 非空且唯一`() {
        AccentOption.entries.forEach {
            assertTrue("${it.name} 缺 label", it.label.isNotBlank())
        }
        val labels = AccentOption.entries.map { it.label }
        assertEquals("label 重复会让用户无法区分", labels.size, labels.toSet().size)
    }

    @Test
    fun `未知 key 回落到默认而不抛异常`() {
        assertEquals(AccentOption.Default, AccentOption.fromKey(null))
        assertEquals(AccentOption.Default, AccentOption.fromKey(""))
        assertEquals(AccentOption.Default, AccentOption.fromKey("不存在的颜色"))
        // 大小写不同也算未知（key 是精确匹配的持久化值）
        assertEquals(AccentOption.Default, AccentOption.fromKey("BLUE"))
    }

    @Test
    fun `从 key 能还原每一项`() {
        AccentOption.entries.forEach {
            assertEquals(it, AccentOption.fromKey(it.key))
        }
    }

    @Test
    fun `每个主题色的 onPrimary 在浅色模式下对比度达标`() {
        AccentOption.entries.forEach { option ->
            val scheme = schemeFor(seed = option.color, dark = false)
            val ratio = Contrast.ratio(scheme.primary, scheme.onPrimary)
            assertTrue(
                "${option.label}：primary/onPrimary 对比度 $ratio < $AA_NORMAL",
                ratio >= AA_NORMAL,
            )
        }
    }

    @Test
    fun `每个主题色的 onPrimary 在深色模式下对比度达标`() {
        AccentOption.entries.forEach { option ->
            val scheme = schemeFor(seed = option.color, dark = true)
            val ratio = Contrast.ratio(scheme.primary, scheme.onPrimary)
            assertTrue(
                "${option.label}（深色）：primary/onPrimary 对比度 $ratio < $AA_NORMAL",
                ratio >= AA_NORMAL,
            )
        }
    }

    @Test
    fun `每个主题色的容器色与其中文字对比度达标`() {
        // 容器色用于卡片/条幅底色，里面的字必须读得清
        AccentOption.entries.forEach { option ->
            for (dark in listOf(false, true)) {
                val scheme = schemeFor(seed = option.color, dark = dark)
                val ratio = Contrast.ratio(
                    scheme.primaryContainer, scheme.onPrimaryContainer
                )
                assertTrue(
                    "${option.label}（dark=$dark）：container 对比度 $ratio < $AA_NORMAL",
                    ratio >= AA_NORMAL,
                )
            }
        }
    }

    @Test
    fun `主题色在浅色模式下与背景有足够区分`() {
        // primary 用在文字/图标上时，必须能从背景里分辨出来（至少要到大字标准）
        AccentOption.entries.forEach { option ->
            val scheme = schemeFor(seed = option.color, dark = false)
            val ratio = Contrast.ratio(scheme.primary, scheme.background)
            assertTrue(
                "${option.label}（浅色）：primary 与背景对比度 $ratio < $AA_LARGE",
                ratio >= AA_LARGE,
            )
        }
    }

    @Test
    fun `主题色在深色模式下与背景有足够区分`() {
        AccentOption.entries.forEach { option ->
            val scheme = schemeFor(seed = option.color, dark = true)
            val ratio = Contrast.ratio(scheme.primary, scheme.background)
            assertTrue(
                "${option.label}（深色）：primary 与背景对比度 $ratio < $AA_LARGE",
                ratio >= AA_LARGE,
            )
        }
    }

    @Test
    fun `切换主题色会真正改变 primary`() {
        // 防止某个选项的色值与默认一致，导致"点了没反应"
        val defaultPrimary = schemeFor(seed = AccentOption.Default.color, dark = false).primary
        AccentOption.entries.filter { it != AccentOption.Default }.forEach { option ->
            val p = schemeFor(seed = option.color, dark = false).primary
            assertTrue("${option.label} 与默认色相同，切换后看不出变化", p != defaultPrimary)
        }
    }

    @Test
    fun `schemeFor 在两种模式下都返回完整配色`() {
        for (dark in listOf(false, true)) {
            val s = schemeFor(seed = AccentOption.Purple.color, dark = dark)
            assertNotNull(s.primary)
            assertNotNull(s.surface)
            assertNotNull(s.background)
        }
    }
}
