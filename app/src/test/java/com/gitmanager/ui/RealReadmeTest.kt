package com.gitmanager.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真实 README 形态的端到端解析。
 *
 * 这些片段抄自常见开源项目的 README 结构（徽章行、居中标题、
 * 截图、折叠日志），不是构造的边界用例——用户实际看到的就是这些。
 */
class RealReadmeTest {

    private val linkColor = Color(0xFF2F6FB0)
    private val base = "https://raw.githubusercontent.com/coil-kt/coil/main/"

    private fun parse(md: String) = MarkdownParser.parse(md, linkColor, base)

    private fun flatten(blocks: List<MdBlock>): List<MdBlock> = blocks.flatMap { b ->
        when (b) {
            is MdBlock.Group -> flatten(b.blocks)
            is MdBlock.ImageRow -> listOf(b) + b.images
            is MdBlock.Quote -> listOf(b) + flatten(b.blocks)
            is MdBlock.BulletList -> listOf(b) + flatten(b.items.flatten())
            is MdBlock.OrderedList -> listOf(b) + flatten(b.items.flatten())
            else -> listOf(b)
        }
    }

    /** 一张典型的 Android 库 README 头部。*/
    private val headerReadme = """
        <h1 align="center">Coil</h1>

        <p align="center">
          <a href="https://github.com/coil-kt/coil/actions"><img src="https://img.shields.io/badge/build-passing-green" alt="Build"></a>
          <a href="https://kotlinlang.org"><img src="https://img.shields.io/badge/kotlin-1.9-blue" alt="Kotlin"></a>
        </p>

        <p align="center">
          <img src="screenshots/demo.gif" width="480" alt="Demo">
        </p>

        **Coil** 是一个 Android 图片加载库。

        ## 快速开始

        ```kotlin
        implementation("io.coil-kt:coil:2.5.0")
        ```

        <details>
          <summary>更新日志</summary>

          - v2.5.0 支持 KMP
          - v2.4.0 修复内存泄漏
        </details>

        | 特性 | 支持 |
        | --- | --- |
        | KMP | ✅ |
    """.trimIndent()

    @Test
    fun renders_h1_title_from_html() {
        val blocks = flatten(parse(headerReadme))
        val texts = blocks.filterIsInstance<MdBlock.Paragraph>().map { it.text.text }
        assertTrue("HTML h1 标题要渲染出来", texts.any { it.contains("Coil") })
    }

    @Test
    fun renders_both_badge_images() {
        val imgs = flatten(parse(headerReadme)).filterIsInstance<MdBlock.Image>()
        val badgeCount = imgs.count { it.url.contains("img.shields.io") }
        assertTrue("两个徽章都要显示，实际 $badgeCount", badgeCount == 2)
    }

    @Test
    fun renders_demo_gif_with_relative_path() {
        val imgs = flatten(parse(headerReadme)).filterIsInstance<MdBlock.Image>()
        val demo = imgs.firstOrNull { it.url.contains("demo.gif") }
        assertTrue("截图必须被识别（这是 README 最核心的内容）", demo != null)
        assertTrue(
            "相对路径要拼成 raw 绝对地址，否则加载失败：${demo!!.url}",
            demo.url.startsWith("https://raw.githubusercontent.com/"),
        )
        assertTrue("width=480 要解析出来", demo.widthDip == 480)
    }

    @Test
    fun code_block_language_preserved_in_mixed_doc() {
        val codes = flatten(parse(headerReadme)).filterIsInstance<MdBlock.Code>()
        assertTrue("代码块要保留", codes.any { it.code.contains("io.coil-kt") })
        assertTrue("语言标记要保留", codes.any { it.language == "kotlin" })
    }

    @Test
    fun markdown_table_survives_alongside_html() {
        val tables = flatten(parse(headerReadme)).filterIsInstance<MdBlock.Table>()
        assertTrue("表格要渲染", tables.isNotEmpty())
        assertTrue(tables[0].rows.isNotEmpty())
    }

    @Test
    fun details_changelog_content_visible() {
        val all = flatten(parse(headerReadme))
        val texts = all.filterIsInstance<MdBlock.Paragraph>().joinToString(" ") { it.text.text } +
            all.filterIsInstance<MdBlock.BulletList>()
                .joinToString(" ") { l ->
                    l.items.flatten()
                        .filterIsInstance<MdBlock.Paragraph>()
                        .joinToString(" ") { it.text.text }
                }
        assertTrue("折叠区内容不能丢，实际：$texts", texts.contains("修复内存泄漏"))
    }

    @Test
    fun no_placeholder_text_leaks_into_output() {
        // 「已省略」占位是老实现留下的，新版不应再出现
        val all = flatten(parse(headerReadme))
        val text = all.filterIsInstance<MdBlock.Paragraph>().joinToString { it.text.text }
        assertFalse("不该再有 'HTML 已省略' 占位：$text", text.contains("HTML 已省略"))
    }

    @Test
    fun whole_document_does_not_throw() {
        parse(headerReadme)
    }
}
