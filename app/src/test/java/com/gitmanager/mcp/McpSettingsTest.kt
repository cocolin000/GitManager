package com.gitmanager.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MCP 配置项的存储语义。
 *
 * 这些值直接决定「服务开没开 / 端口对不对 / 谁能连」，
 * 错了不会崩，只会安静地做错事。
 */
class McpSettingsTest {

    private fun store() = com.gitmanager.data.SettingsStore(
        com.gitmanager.data.TokenStore.InMemoryPrefs(),
        forTest = Unit,
    )

    @Test
    fun `默认关闭`() {
        // 本地起端口属于"用户没要求就不该开"的行为
        assertFalse(store().mcpEnabled)
    }

    @Test
    fun `端口默认值正确`() {
        assertEquals(8848, store().mcpPort)
    }

    @Test
    fun `端口越界时回落到默认值而不是抛出`() {
        // 存进去的值可能来自旧版本或被手改；读到坏值就崩会让用户连设置页都进不去
        val s = store()
        s.mcpPort = 80          // 特权端口，普通 App 绑不上
        assertEquals(8848, s.mcpPort)

        s.mcpPort = 70000
        assertEquals(8848, s.mcpPort)
    }

    @Test
    fun `端口边界值可用`() {
        val s = store()
        s.mcpPort = 1024
        assertEquals(1024, s.mcpPort)
        s.mcpPort = 65535
        assertEquals(65535, s.mcpPort)
    }

    @Test
    fun `令牌首次读取时生成并保持不变`() {
        val s = store()
        val t1 = s.mcpToken
        assertEquals(32, t1.length)          // 16 字节 hex
        assertEquals(t1, s.mcpToken)          // 读两次必须一样
    }

    @Test
    fun `两个存储实例生成的令牌不同`() {
        // 每台设备独立，不能是写死的常量
        assertNotEquals(store().mcpToken, store().mcpToken)
    }

    @Test
    fun `重置令牌后旧令牌失效`() {
        val s = store()
        val old = s.mcpToken
        val fresh = s.resetMcpToken()
        assertNotEquals(old, fresh)
        assertEquals(fresh, s.mcpToken)
    }

    @Test
    fun `停用工具集合默认是空的`() {
        // 空 = 全部启用（默认应该全部可用）
        assertTrue(store().mcpDisabledTools.isEmpty())
    }

    @Test
    fun `停用工具集合可存取`() {
        val s = store()
        s.mcpDisabledTools = setOf("read_file", "list_repos")
        assertEquals(setOf("read_file", "list_repos"), s.mcpDisabledTools)
    }
    // ---------- 访问令牌开关 ----------

    @Test
    fun `令牌校验默认开启`() {
        // 默认必须设防：关掉等于把端口敞开给同机/同网段的任何设备
        assertTrue(store().mcpRequireToken)
    }

    @Test
    fun `令牌开关可关掉并记住`() {
        val s = store()
        s.mcpRequireToken = false
        assertFalse(s.mcpRequireToken)
        s.mcpRequireToken = true
        assertTrue(s.mcpRequireToken)
    }

    // ---------- 客户端配置 ----------

    @Test
    fun `带令牌时配置里含 Bearer 头`() {
        val text = McpClientConfig.json("http://127.0.0.1:8848/mcp", "abc123")
        assertTrue(text.contains("http://127.0.0.1:8848/mcp"))
        assertTrue(text.contains("Bearer abc123"))
        assertTrue(text.contains("\"type\": \"http\""))
    }

    @Test
    fun `关掉令牌后配置里不该出现 Authorization`() {
        // 多带一个头对有的客户端反而是配置错误；而且令牌已经不作数了
        val text = McpClientConfig.json("http://127.0.0.1:8848/mcp", null)
        assertFalse("不该有 Authorization：$text", text.contains("Authorization"))
        assertTrue(text.contains("http://127.0.0.1:8848/mcp"))
    }

    @Test
    fun `空字符串令牌等同于不带令牌`() {
        val text = McpClientConfig.json("http://127.0.0.1:8848/mcp", "")
        assertFalse(text.contains("Authorization"))
    }
}
