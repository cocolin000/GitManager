package com.gitmanager.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 软换行 → 硬换行。
 *
 * 这层的每一行输出都会原样进到服务端，所以两种错误都不能接受：
 *  - 该转的没转：用户在输入框里按了回车，显示时还是挤成一行（原始报障）
 *  - 不该转的转了：代码块被塞进行尾空格、空行多出无意义空白、
 *    已经写好的反斜杠变成"反斜杠+空格"（反而破坏原意）
 */
class ReleaseBodyTextTest {

    @Test
    fun `单个换行必须变成硬换行`() {
        // 这是用户报的核心问题
        assertEquals("第一行  \n第二行", ReleaseBodyText.hardenLineBreaks("第一行\n第二行"))
    }

    @Test
    fun `多行连续内容每行都加`() {
        assertEquals(
            "A  \nB  \nC",
            ReleaseBodyText.hardenLineBreaks("A\nB\nC"),
        )
    }

    @Test
    fun `空行表示分段 不加行尾空格`() {
        // 空行本身产生段落间距，再加空格只会留垃圾
        assertEquals(
            "第一段  \n第二行\n\n第三段",
            ReleaseBodyText.hardenLineBreaks("第一段\n第二行\n\n第三段"),
        )
    }

    @Test
    fun `已经是硬换行的不再处理`() {
        // 用户懂 Markdown，自己加了两个空格，不能变成四个
        val src = "A  \nB"
        assertEquals(src, ReleaseBodyText.hardenLineBreaks(src))
    }

    @Test
    fun `行尾反斜杠的不再加空格`() {
        // 反斜杠已是硬换行；再加空格会得到 "A\  "，
        // 反斜杠转义了空格，换行反而失效
        val src = "A\\\nB"
        assertEquals(src, ReleaseBodyText.hardenLineBreaks(src))
    }

    @Test
    fun `代码块内部不改动`() {
        // 代码里的换行本来就是真换行，加行尾空格会污染代码
        val src = "说明文字\n```\nline1\nline2\n```\n后面"
        val out = ReleaseBodyText.hardenLineBreaks(src)
        assertEquals(
            "说明文字  \n```\nline1\nline2\n```\n后面",
            out,
        )
    }

    @Test
    fun `围栏标记行本身也不加`() {
        val out = ReleaseBodyText.hardenLineBreaks("```\ncode\n```")
        assertEquals("```\ncode\n```", out)
    }

    @Test
    fun `三个反引号的围栏也能识别`() {
        val src = "```kotlin\nval a = 1\n```"
        assertEquals(src, ReleaseBodyText.hardenLineBreaks(src))
    }

    @Test
    fun `空字符串原样返回`() {
        assertEquals("", ReleaseBodyText.hardenLineBreaks(""))
    }

    @Test
    fun `单行不加任何东西`() {
        assertEquals("就一行", ReleaseBodyText.hardenLineBreaks("就一行"))
    }

    @Test
    fun `行尾反斜杠加空格也认作已硬换行`() {
        // 更严格地说：行尾是 "  " 或 "\\" 都算已处理
        val src = "A\\  \nB"
        assertEquals(src, ReleaseBodyText.hardenLineBreaks(src))
    }

    // ---------------- forSubmit ----------------

    @Test
    fun `空白正文提交为 null`() {
        assertNull(ReleaseBodyText.forSubmit(""))
        assertNull(ReleaseBodyText.forSubmit("   \n  \n"))
    }

    @Test
    fun `正常正文保留并转换`() {
        assertEquals("A  \nB", ReleaseBodyText.forSubmit("A\nB"))
    }

    @Test
    fun `纯空白行之间不产生误导性内容`() {
        // 只有空格的行，转换后仍是空白，forSubmit 会判空
        assertNull(ReleaseBodyText.forSubmit("\n\n"))
    }
}
