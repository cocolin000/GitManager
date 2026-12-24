package com.gitmanager.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「关于」分组里那两份说明（开源许可 / 免责声明）的数据完整性。
 *
 * 纯数据测试，但它守的是**许可合规**：清单里漏了组件、或者链接写坏了，
 * 界面上看不出来（点开才知道打不开），只有测试能拦住。
 */
class AboutDialogsTest {

    @Test
    fun `许可清单没有重名条目`() {
        val names = THIRD_PARTY_LICENSES.map { it.name }
        assertEquals("清单里有重复条目：$names", names.size, names.toSet().size)
    }

    @Test
    fun `每条许可都有名称、许可名和链接`() {
        THIRD_PARTY_LICENSES.forEach { e ->
            assertTrue("空名称：$e", e.name.isNotBlank())
            assertTrue("空许可名：$e", e.license.isNotBlank())
            assertTrue("空链接：$e", e.url.isNotBlank())
        }
    }

    @Test
    fun `链接都是 https`() {
        val all = THIRD_PARTY_LICENSES.map { it.url } + APP_LICENSE_URL
        all.forEach { url ->
            assertTrue("许可链接必须是 https（明文 http 会被系统拦掉）：$url", url.startsWith("https://"))
        }
    }

    @Test
    fun `许可名只用许可清单里那几种`() {
        // 出现新的许可种类时要来这里确认一遍，而不是悄悄显示一个没见过的名字
        val known = setOf(
            "Apache License 2.0",
            "Eclipse Distribution License 1.0",
            "BSD 2-Clause",
            "MIT",
        )
        val unexpected = THIRD_PARTY_LICENSES.map { it.license }.filter { it !in known }
        assertTrue("出现了意料之外的许可名：$unexpected", unexpected.isEmpty())
    }

    @Test
    fun `免责声明每条都有内容`() {
        assertTrue("免责声明不该是空的", DISCLAIMER_PARAGRAPHS.isNotEmpty())
        DISCLAIMER_PARAGRAPHS.forEachIndexed { i, p ->
            assertTrue("第 $i 条是空的", p.isNotBlank())
        }
    }

    @Test
    fun `免责声明提到了令牌和 MCP 这两个真实风险`() {
        // 这两条是最容易让用户吃亏的地方（令牌泄露 / MCP 监听端口），
        // 写漏了就等于免责声明没写
        val text = DISCLAIMER_PARAGRAPHS.joinToString("\n")
        assertTrue("没提令牌风险", text.contains("令牌"))
        assertTrue("没提 MCP 端口风险", text.contains("MCP"))
        assertTrue("没说明操作不可恢复", text.contains("不可恢复"))
    }
}
