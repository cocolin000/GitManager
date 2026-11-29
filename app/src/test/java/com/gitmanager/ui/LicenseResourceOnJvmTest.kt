package com.gitmanager.ui

import com.gitmanager.github.LicenseTemplate
import com.gitmanager.github.LicenseText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 许可证全文在 **app 模块的运行时**也能读到。
 *
 * 为什么单独在 app 模块测一遍：全文文件放在 core-github 的 resources 里，
 * core-github 自己的单测能读到（同一个 jar），但 app 打包时如果 resources
 * 没被合并进 APK，core-github 的测试**依然全绿**，只有真机上点"添加许可证"
 * 才会发现读不到。这里从 app 的测试运行时去读，覆盖的是合并后的 classpath。
 */
class LicenseResourceOnJvmTest {

    @Test
    fun `app 运行时能读到全部许可证全文`() {
        LicenseTemplate.entries.forEach { t ->
            val text = LicenseText.raw(t)
            assertNotNull("app 运行时读不到 ${t.key} 的全文", text)
            assertTrue("${t.key} 全文过短", text!!.length > 500)
        }
    }

    @Test
    fun `MIT 渲染结果在 app 模块下同样正确`() {
        val out = LicenseText.render(LicenseTemplate.Mit, "2026", "张三")
        assertNotNull(out)
        assertTrue(out!!.contains("2026"))
        assertTrue(out.contains("张三"))
        assertFalse("占位符必须换干净", out.contains("[year]"))
        assertFalse("占位符必须换干净", out.contains("[fullname]"))
    }
}
