package com.gitmanager.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * README 解析。
 *
 * 这些用例来自真实 README 的高频结构，不是构造出来的边界：
 * 解析错了会直接表现为「README 显示成一坨」。
 */
class MarkdownParserTest {

    private val linkColor = Color(0xFF2F6FB0)

    private fun parse(md: String) = MarkdownParser.parse(md, linkColor)

    @Test
    fun parses_headings_with_levels() {
        val blocks = parse("# 一级\n\n## 二级\n\n### 三级")
        assertEquals(3, blocks.size)
        assertEquals(1, (blocks[0] as MdBlock.Heading).level)
        assertEquals(2, (blocks[1] as MdBlock.Heading).level)
        assertEquals(3, (blocks[2] as MdBlock.Heading).level)
        assertEquals("一级", (blocks[0] as MdBlock.Heading).text.text)
    }

    @Test
    fun parses_fenced_code_block_with_language() {
        val blocks = parse("```kotlin\nval a = 1\n```")
        val code = blocks[0] as MdBlock.Code
        assertEquals("kotlin", code.language)
        assertEquals("val a = 1", code.code)
    }

    @Test
    fun code_block_keeps_markdown_chars_intact() {
        // 代码块里的 * 和 # 不能被当成 Markdown 语法
        val blocks = parse("```\n# 不是标题\n* 不是列表\n```")
        val code = blocks[0] as MdBlock.Code
        assertTrue(code.code.contains("# 不是标题"))
        assertTrue(code.code.contains("* 不是列表"))
    }

    @Test
    fun parses_bullet_list_items() {
        val blocks = parse("- 甲\n- 乙\n- 丙")
        val list = blocks[0] as MdBlock.BulletList
        assertEquals(3, list.items.size)
    }

    @Test
    fun parses_ordered_list_with_start_number() {
        val blocks = parse("3. 三\n4. 四")
        val list = blocks[0] as MdBlock.OrderedList
        assertEquals(3, list.start)
        assertEquals(2, list.items.size)
    }

    @Test
    fun parses_table_with_header_and_rows() {
        val md = """
            | 名称 | 说明 |
            |------|------|
            | A    | 甲   |
            | B    | 乙   |
        """.trimIndent()
        val table = parse(md).first { it is MdBlock.Table } as MdBlock.Table
        assertEquals(2, table.header.size)
        assertEquals("名称", table.header[0].text)
        assertEquals(2, table.rows.size)
        assertEquals("A", table.rows[0][0].text)
    }

    @Test
    fun parses_blockquote() {
        val blocks = parse("> 引用内容")
        val quote = blocks[0] as MdBlock.Quote
        assertTrue(quote.blocks.isNotEmpty())
    }

    @Test
    fun parses_thematic_break() {
        val blocks = parse("上面\n\n---\n\n下面")
        assertTrue(blocks.any { it is MdBlock.Rule })
    }

    @Test
    fun bold_and_italic_produce_styled_spans() {
        val blocks = parse("**粗体** 和 *斜体*")
        val text = (blocks[0] as MdBlock.Paragraph).text
        assertTrue("应包含粗体样式", text.spanStyles.isNotEmpty())
        assertEquals("粗体 和 斜体", text.text)
    }

    @Test
    fun inline_code_is_preserved() {
        val blocks = parse("执行 `git init` 初始化")
        val text = (blocks[0] as MdBlock.Paragraph).text
        assertTrue(text.text.contains("git init"))
        assertTrue("行内代码应有样式", text.spanStyles.isNotEmpty())
    }

    @Test
    fun links_keep_text_and_get_style() {
        val blocks = parse("见 [文档](https://example.com)")
        val text = (blocks[0] as MdBlock.Paragraph).text
        assertTrue(text.text.contains("文档"))
        assertTrue("链接应有样式", text.spanStyles.isNotEmpty())
    }

    @Test
    fun image_in_own_paragraph_becomes_image_block() {
        val blocks = parse("![截图](https://example.com/a.png)")
        // 段落内的图片统一进 ImageRow（便于和徽章并排时复用同一套布局）
        val row = blocks[0] as MdBlock.ImageRow
        assertEquals(1, row.images.size)
        assertEquals("截图", row.images[0].alt)
    }

    @Test
    fun inline_image_is_extracted_not_dropped() {
        // 「文字 + 图」混排时图不能被静默丢掉：
        // 文字进 Paragraph，图单独成块跟在后面
        val blocks = parse("文字前 ![图标](https://e.com/i.png) 文字后")
        val group = blocks[0] as MdBlock.Group
        val para = group.blocks.filterIsInstance<MdBlock.Paragraph>().first()
        assertTrue("文字要保留", para.text.text.contains("文字前"))
        // 混排时图以单张 Image 跟在文字后面（不是 ImageRow：它不成行）
        val img = group.blocks.filterIsInstance<MdBlock.Image>().first()
        assertTrue("图也要保留", img.url.contains("i.png"))
    }

    @Test
    fun empty_input_yields_no_blocks() {
        assertTrue(parse("").isEmpty())
        assertTrue(parse("   \n\n  ").isEmpty())
    }

    @Test
    fun nested_list_items_keep_content() {
        val md = """
            - 外层
              - 内层
        """.trimIndent()
        val list = parse(md)[0] as MdBlock.BulletList
        assertEquals(1, list.items.size)
        // 内层列表被包含在外层 item 的 blocks 里
        assertTrue(list.items[0].size >= 1)
    }

    @Test
    fun html_block_does_not_crash_and_leaves_placeholder() {
        val blocks = parse("<p align=\"center\">居中</p>")
        // 不渲染 HTML，但不能整段静默消失
        assertTrue(blocks.isNotEmpty())
    }

    @Test
    fun strikethrough_is_parsed() {
        val blocks = parse("~~删掉~~")
        val text = (blocks[0] as MdBlock.Paragraph).text
        assertEquals("删掉", text.text)
        assertTrue(text.spanStyles.isNotEmpty())
    }
}
