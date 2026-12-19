package com.gitmanager.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 发布目录检查的判定。
 *
 * 这段决定用户点「启用」之后会不会拿到一个 404 站点。错的表现只是
 * 界面上换了一行小字，很容易没人发现 —— 所以单独测。
 */
class DirCheckTest {

    @Test
    fun `有 index_html 时判定为可发布`() {
        val r = DirCheck.judge(listOf("index.html", "style.css", "app.js"))
        assertTrue(r is DirCheck.Ready)
        assertFalse((r as DirCheck.Ready).hasJekyllConfig)
    }

    @Test
    fun `index_html 大小写不敏感`() {
        // 有些系统导出的就是 Index.HTML，GitHub 也会认
        assertTrue(DirCheck.judge(listOf("Index.HTML")) is DirCheck.Ready)
    }

    @Test
    fun `没有 index_html 时判定为不可发布`() {
        val r = DirCheck.judge(listOf("style.css", "app.js"))
        assertTrue(r is DirCheck.NoIndex)
        assertEquals(2, (r as DirCheck.NoIndex).entryCount)
        assertFalse(r.hasReadme)
    }

    @Test
    fun `有 README 但没有 index_html 时单独标记`() {
        // 这时站点会显示 README 渲染的结果 —— 和 404 是两回事，
        // 文案必须不同（一个有内容一个空白）
        val r = DirCheck.judge(listOf("README.md", "docs"))
        assertTrue(r is DirCheck.NoIndex)
        assertTrue((r as DirCheck.NoIndex).hasReadme)
    }

    @Test
    fun `README 的大小写形式都能被识别`() {
        listOf("README.md", "readme.md", "Readme.markdown", "README").forEach {
            val r = DirCheck.judge(listOf(it))
            assertTrue("应识别 $it", (r as DirCheck.NoIndex).hasReadme)
        }
    }

    @Test
    fun `空目录判为没有 index_html`() {
        val r = DirCheck.judge(emptyList())
        assertTrue(r is DirCheck.NoIndex)
        assertEquals(0, (r as DirCheck.NoIndex).entryCount)
    }

    @Test
    fun `检测到 jekyll 配置`() {
        val r = DirCheck.judge(listOf("index.html", "_config.yml"))
        assertTrue((r as DirCheck.Ready).hasJekyllConfig)
    }

    @Test
    fun `yml 与 yaml 两种后缀都算 jekyll 配置`() {
        assertTrue(
            (DirCheck.judge(listOf("index.html", "_config.yaml")) as DirCheck.Ready)
                .hasJekyllConfig
        )
    }

    @Test
    fun `目录里的子目录名不影响判定`() {
        // 子目录叫 index.html 也不该当首页（它是个目录）
        // 这里只能靠名字判断，所以按名字命中是预期行为 ——
        // 记录一下，避免以后改成按 type 判断时漏掉这个用例
        val r = DirCheck.judge(listOf("assets", "index.html"))
        assertTrue(r is DirCheck.Ready)
    }
}
