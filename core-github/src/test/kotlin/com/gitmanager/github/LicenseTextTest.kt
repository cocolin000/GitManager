package com.gitmanager.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 许可证全文加载与占位符替换。
 *
 * 这块出错不会有任何运行时异常，只会静默写出一份错误的法律文本，
 * 所以必须逐条钉住：全文能读到、内容是真的、占位符被换干净了。
 */
class LicenseTextTest {

    @Test
    fun `每一份模板都能加载到非空全文`() {
        LicenseTemplate.entries.forEach { t ->
            val text = LicenseText.raw(t)
            assertNotNull("模板 ${t.key} 缺少全文文件", text)
            assertTrue("模板 ${t.key} 全文过短，可能是空文件", text!!.length > 500)
        }
    }

    @Test
    fun `MIT 全文包含授权与免责两段核心条款`() {
        val mit = LicenseText.raw(LicenseTemplate.Mit)!!
        // 这两段是 MIT 的全部实质内容，少任何一段都不构成有效授权
        assertTrue(mit.contains("Permission is hereby granted, free of charge"))
        assertTrue(mit.contains("THE SOFTWARE IS PROVIDED \"AS IS\""))
    }

    @Test
    fun `render 会替换掉年份和版权人`() {
        val out = LicenseText.render(LicenseTemplate.Mit, "2026", "张三")!!
        assertTrue("年份未替换", out.contains("2026"))
        assertTrue("版权人未替换", out.contains("张三"))
        // 关键：替换后不能有占位符残留，否则写出去的文件带着方括号占位
        assertFalse("仍有占位符残留", out.contains("[year]"))
        assertFalse("仍有占位符残留", out.contains("[fullname]"))
    }

    @Test
    fun `BSD 3 的占位符同样被替换`() {
        val out = LicenseText.render(LicenseTemplate.Bsd3, "2026", "Alice")!!
        assertFalse(out.contains("[year]"))
        assertFalse(out.contains("[fullname]"))
        assertTrue(out.contains("Alice"))
    }

    @Test
    fun `不需要版权信息的模板不做替换且保持原样`() {
        // Unlicense 原文里就没有署名占位符，替换不该动它
        val raw = LicenseText.raw(LicenseTemplate.Unlicense)!!
        val out = LicenseText.render(LicenseTemplate.Unlicense, "2026", "张三")!!
        assertEquals("无需署名的模板不应被改写", raw, out)
        assertFalse(LicenseText.needsCopyrightInfo(LicenseTemplate.Unlicense))
    }

    @Test
    fun `needsCopyrightInfo 与模板实际内容一致`() {
        // 这批是 GitHub 官方模板里确实带占位符的 4 个
        assertTrue(LicenseText.needsCopyrightInfo(LicenseTemplate.Mit))
        assertTrue(LicenseText.needsCopyrightInfo(LicenseTemplate.Apache2))
        assertTrue(LicenseText.needsCopyrightInfo(LicenseTemplate.Bsd2))
        assertTrue(LicenseText.needsCopyrightInfo(LicenseTemplate.Bsd3))
        // 这些不带
        assertFalse(LicenseText.needsCopyrightInfo(LicenseTemplate.Gpl3))
        assertFalse(LicenseText.needsCopyrightInfo(LicenseTemplate.Cc0))
        assertFalse(LicenseText.needsCopyrightInfo(LicenseTemplate.Mpl2))
    }

    @Test
    fun `空版权人回退到默认值而不是留空`() {
        val out = LicenseText.render(LicenseTemplate.Mit, "", "")!!
        assertFalse("版权人为空会写出无效文件", out.contains("[fullname]"))
        assertTrue(out.contains("The Authors"))
    }

    @Test
    fun `从 key 能反查到模板`() {
        assertEquals(LicenseTemplate.Mit, LicenseTemplate.fromKey("mit"))
        assertEquals(LicenseTemplate.Apache2, LicenseTemplate.fromKey("apache-2.0"))
        assertEquals(null, LicenseTemplate.fromKey("unknown-license"))
    }
}
