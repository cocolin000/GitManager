package com.gitmanager.mcp

import com.gitmanager.github.GithubConfig
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具分组表与真实注册表的一致性。
 *
 * # 为什么必须有这条测试
 *
 * 界面上的每个工具开关都来自 [ToolGroups]。如果一个工具**没有登记**，
 * 它在界面上就没有开关 —— 用户既看不到它，也关不掉它。
 * 这种遗漏不会报错，只会静默地少一个开关，所以要用测试盯住。
 */
class ToolGroupsTest {

    /**
     * 真实注册表里的全部工具名。
     *
     * 带一个假的 LocalRepos + includeWrites=true：分组表登记的是
     * **全部**工具（含本地仓库的读写两组），只按只读注册表比会误报缺登记。
     */
    private fun realToolNames(): List<String> {
        val repos = object : LocalRepos {
            override fun recent(): List<String> = emptyList()
        }
        val env = ToolEnv(
            token = "test-token",
            config = GithubConfig(),
            httpClient = OkHttpClient(),
            repos = repos,
        )
        return ToolContext(env).registry(includeWrites = true).all().map { it.name }
    }

    @Test
    fun `所有工具都被登记到某个分组`() {
        val real = realToolNames().toSet()
        val missing = real - ToolGroups.registeredNames
        assertTrue("这些工具没有出现在任何分组里：$missing", missing.isEmpty())
    }

    @Test
    fun `分组里没有不存在的工具`() {
        val real = realToolNames().toSet()
        val extra = ToolGroups.registeredNames - real
        assertTrue("分组里出现了注册表里没有的工具：$extra", extra.isEmpty())
    }

    @Test
    fun `同一个工具不会出现在两个分组里`() {
        val names = (ToolGroups.SPECS + ToolGroups.LOCAL_READ_SPECS + ToolGroups.WRITE_SPECS)
            .flatMap { it.toolNames }
        assertEquals("工具在分组间重复", names.size, names.toSet().size)
    }

    @Test
    fun `写工具只能在写分组里`() {
        // 写工具混进只读分组，界面上就会出现"标着只读但能改仓库"的开关
        val readNames = ToolGroups.READ_SPECS.flatMap { it.toolNames }.toSet()
        assertTrue(
            "写工具不该出现在只读分组：${ToolGroups.WRITE_TOOL_NAMES intersect readNames}",
            (ToolGroups.WRITE_TOOL_NAMES intersect readNames).isEmpty(),
        )
    }

    @Test
    fun `登记数与真实工具数一致`() {
        // 双向断言：上面两条分别看"漏登记"和"多登记"，
        // 这条把两条合起来看总数，任何一边出问题都会在这里显形
        assertEquals(realToolNames().size, ToolGroups.registeredNames.size)
    }

    @Test
    fun `每个分组都有工具且标题非空`() {
        (ToolGroups.SPECS + ToolGroups.LOCAL_READ_SPECS + ToolGroups.WRITE_SPECS).forEach { spec ->
            assertTrue("分组标题为空", spec.title.isNotBlank())
            assertTrue("分组 ${spec.title} 是空的", spec.toolNames.isNotEmpty())
        }
    }

    @Test
    fun `描述压成一行且不超过长度上限`() {
        val long = "第一行描述\n第二行描述"
        val one = ToolGroups.oneLine(long, maxChars = 10)
        assertTrue(one.length <= 10)
        assertTrue(one.contains("第一行"))
        assertEquals(-1, one.indexOf('\n'))
    }

    @Test
    fun `短描述不被截断`() {
        assertEquals("短描述", ToolGroups.oneLine("短描述", maxChars = 46))
    }
}
