package com.gitmanager.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内嵌 HTML 与图片解析。
 *
 * 这批用例直接对应两个线上可复现的缺陷：
 *  - HTML 被整段丢弃（只剩「已省略」占位）
 *  - 图片只显示文字，且相对路径加载不出来
 */
class MarkdownHtmlTest {

    private val linkColor = Color(0xFF2F6FB0)
    private val base = "https://raw.githubusercontent.com/o/r/main/"

    private fun parse(md: String, baseUrl: String? = base) =
        MarkdownParser.parse(md, linkColor, baseUrl)

    /** 把块树摊平，方便断言「里面有没有某个块」。*/
    /** 把 ImageRow 拆回单张 Image，方便沿用原有断言。*/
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

    // ---------- HTML 不再被丢弃 ----------

    @Test
    fun html_paragraph_text_is_preserved() {
        val blocks = flatten(parse("<p align=\"center\">居中标题</p>"))
        val text = blocks.filterIsInstance<MdBlock.Paragraph>().joinToString {
            it.text.text
        }
        assertTrue("HTML 里的文字不能被丢弃，实际 $text", text.contains("居中标题"))
        assertFalse("不该再出现省略占位", text.contains("已省略"))
    }

    @Test
    fun html_bold_and_italic_keep_styling() {
        val blocks = flatten(parse("<p>这是<b>粗</b>和<i>斜</i></p>"))
        val p = blocks.filterIsInstance<MdBlock.Paragraph>().first()
        assertEquals("这是粗和斜", p.text.text)
        assertTrue("应保留样式跨度", p.text.spanStyles.size >= 2)
    }

    @Test
    fun html_link_is_styled() {
        val blocks = flatten(parse("<p>见<a href=\"https://e.com\">文档</a></p>"))
        val p = blocks.filterIsInstance<MdBlock.Paragraph>().first()
        assertTrue(p.text.text.contains("文档"))
        assertTrue(p.text.spanStyles.isNotEmpty())
    }

    @Test
    fun html_br_becomes_newline() {
        val blocks = flatten(parse("<p>第一行<br>第二行</p>"))
        val p = blocks.filterIsInstance<MdBlock.Paragraph>().first()
        assertTrue("br 应转换为换行，实际 ${p.text.text}", p.text.text.contains("\n"))
    }

    @Test
    fun html_script_and_style_are_removed() {
        val blocks = flatten(parse("<div><script>alert(1)</script><style>.a{}</style>正文</div>"))
        val text = blocks.filterIsInstance<MdBlock.Paragraph>().joinToString { it.text.text }
        assertTrue(text.contains("正文"))
        assertFalse("脚本内容不能出现在界面上", text.contains("alert"))
        assertFalse(text.contains(".a{}"))
    }

    // ---------- 图片 ----------

    @Test
    fun html_standalone_img_becomes_image_block() {
        val blocks = flatten(parse("<p align=\"center\"><img src=\"images/a.png\" alt=\"截图\"></p>"))
        val img = blocks.filterIsInstance<MdBlock.Image>().firstOrNull()
        assertTrue("HTML 里独立成段的图必须变成图片块", img != null)
        assertEquals("截图", img!!.alt)
        assertEquals("${base}images/a.png", img.url)
        assertTrue("align=center 应被识别", img.center)
    }

    @Test
    fun html_img_width_attribute_is_parsed() {
        val blocks = flatten(parse("<img src=\"a.png\" width=\"600\">"))
        val img = blocks.filterIsInstance<MdBlock.Image>().first()
        assertEquals(600, img.widthDip)
    }

    @Test
    fun percentage_width_is_ignored() {
        // width="100%" 不能当成 100dp，否则图会缩成一条
        val blocks = flatten(parse("<img src=\"a.png\" width=\"100%\">"))
        val img = blocks.filterIsInstance<MdBlock.Image>().first()
        assertEquals(null, img.widthDip)
    }

    @Test
    fun relative_image_url_resolved_against_base() {
        val blocks = flatten(parse("![图](./docs/x.jpg)"))
        val img = blocks.filterIsInstance<MdBlock.Image>().first()
        assertTrue(
            "相对路径必须转成绝对地址，否则加载不出来，实际 ${img.url}",
            img.url.startsWith("https://raw.githubusercontent.com/"),
        )
        assertTrue(img.url.endsWith("docs/x.jpg"))
    }

    @Test
    fun absolute_image_url_is_untouched() {
        val blocks = flatten(parse("![图](https://cdn.example.com/a.png)"))
        val img = blocks.filterIsInstance<MdBlock.Image>().first()
        assertEquals("https://cdn.example.com/a.png", img.url)
    }

    @Test
    fun root_relative_image_keeps_host() {
        // /assets/a.png 是仓库根路径，不能拼成 base + /assets（会多一层）
        val blocks = flatten(parse("<img src=\"/assets/a.png\">"))
        val img = blocks.filterIsInstance<MdBlock.Image>().first()
        assertTrue("应以域名开头，实际 ${img.url}", img.url.startsWith("https://"))
        assertTrue(img.url.endsWith("/assets/a.png"))
    }

    @Test
    fun data_uri_image_is_not_rewritten() {
        val blocks = flatten(parse("<img src=\"data:image/png;base64,AAA\">"))
        val img = blocks.filterIsInstance<MdBlock.Image>().first()
        assertTrue(img.url.startsWith("data:"))
    }

    @Test
    fun image_without_base_url_stays_relative() {
        val blocks = flatten(parse("![图](images/a.png)", baseUrl = null))
        val img = blocks.filterIsInstance<MdBlock.Image>().first()
        assertEquals("images/a.png", img.url)
    }

    @Test
    fun html_details_content_is_not_dropped() {
        val blocks = flatten(
            parse("<details><summary>更新日志</summary>v1.2 修复了崩溃</details>")
        )
        val text = blocks.filterIsInstance<MdBlock.Paragraph>().joinToString { it.text.text }
        assertTrue("折叠区内容不能丢，实际 $text", text.contains("修复了崩溃") || text.contains("更新日志"))
    }

    @Test
    fun html_list_and_table_are_converted() {
        val ul = flatten(parse("<ul><li>甲</li><li>乙</li></ul>"))
        val list = ul.filterIsInstance<MdBlock.BulletList>().firstOrNull()
        assertTrue("HTML 列表应转成列表块", list != null)
        assertEquals(2, list!!.items.size)

        val table = flatten(
            parse("<table><tr><th>名</th></tr><tr><td>甲</td></tr></table>")
        ).filterIsInstance<MdBlock.Table>().firstOrNull()
        assertTrue("HTML 表格应转成表格块", table != null)
    }

    @Test
    fun badge_style_html_is_readable() {
        // README 顶部常见的徽章行：多个 <img> 并排
        val md = """
            <p align="center">
              <img src="https://img.shields.io/badge/a-1-blue" alt="a">
              <img src="https://img.shields.io/badge/b-2-green" alt="b">
            </p>
        """.trimIndent()
        val imgs = flatten(parse(md)).filterIsInstance<MdBlock.Image>()
        assertEquals("两个徽章都要显示", 2, imgs.size)
    }

    @Test
    fun malformed_html_does_not_crash() {
        // jsoup 会补齐未闭合标签。要求：不抛异常，且文字没丢
        val blocks = flatten(parse("<p><b>未闭合文字 <img src=\"x.png\">"))
        val text = blocks.filterIsInstance<MdBlock.Paragraph>().joinToString { it.text.text }
        val imgs = blocks.filterIsInstance<MdBlock.Image>()
        assertTrue("文字不能因标签未闭合而丢失，实际 '$text'", text.contains("未闭合文字"))
        assertTrue("图应被识别出来", imgs.any { it.url.contains("x.png") })
    }
}
