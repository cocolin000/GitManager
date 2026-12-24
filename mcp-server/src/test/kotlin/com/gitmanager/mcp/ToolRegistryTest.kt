package com.gitmanager.mcp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 注册出来的**真实工具集**的结构校验。
 *
 * 这里不加假工具 —— 要验的就是"实际跑起来的这 14 个"：
 * 名字合规、描述不为空、schema 自洽。
 *
 * 模型是照着 tools/list 的 JSON Schema 调工具的，
 * schema 里少一个 required 或写错名字，表现是"模型老是调错参数"，
 * 而报错要等它真的调用时才出现。
 */
class ToolRegistryTest {

    private fun registry(): ToolRegistry =
        ToolContext(ToolEnv(token = "dummy", httpClient = OkHttpClient())).registry()

    @Test
    fun `所有工具名符合 MCP 规范`() {
        // 规范：^[a-zA-Z0-9_-]{1,64}$
        registry().all().forEach {
            assertTrue("名字不合规：${it.name}", ToolRegistry.TOOL_NAME.matches(it.name))
        }
    }

    @Test
    fun `没有重名工具`() {
        val names = registry().all().map { it.name }
        assertEquals("工具名不能重复", names.size, names.toSet().size)
    }

    @Test
    fun `每个工具都有非空的描述`() {
        registry().all().forEach {
            assertTrue("${it.name} 缺描述", it.description.isNotBlank())
        }
    }

    @Test
    fun `每个工具的 inputSchema 都是合法的对象 schema`() {
        registry().all().forEach { t ->
            val s = t.inputSchema
            assertEquals("${t.name} 的 schema 必须 type=object", "object",
                s["type"]!!.jsonPrimitive.content)
            assertTrue("${t.name} 缺 properties", s.containsKey("properties"))
            assertTrue("${t.name} 的 properties 要是对象", s["properties"] is JsonObject)
        }
    }

    @Test
    fun `required 字段必须在 properties 里`() {
        // 写了 required 但 properties 里没有 —— 模型会看到一个
        // 不存在却"必须传"的参数
        registry().all().forEach { t ->
            val props = t.inputSchema["properties"]!!.jsonObject.keys
            val required = t.inputSchema["required"]?.jsonArray?.map {
                it.jsonPrimitive.content
            }.orEmpty()
            required.forEach { r ->
                assertTrue("${t.name} 的 required 里有 $r，但 properties 里没有", r in props)
            }
        }
    }

    @Test
    fun `每个参数都写了 type 和 description`() {
        registry().all().forEach { t ->
            t.inputSchema["properties"]!!.jsonObject.forEach { (name, prop) ->
                val p = prop.jsonObject
                assertTrue("${t.name}.$name 缺 type", p.containsKey("type"))
                assertTrue(
                    "${t.name}.$name 缺 description（模型靠它理解参数）",
                    p["description"]?.jsonPrimitive?.content?.isNotBlank() == true
                )
            }
        }
    }

    @Test
    fun `枚举参数的值不是空的`() {
        registry().all().forEach { t ->
            t.inputSchema["properties"]!!.jsonObject.forEach { (name, prop) ->
                prop.jsonObject["enum"]?.let { e ->
                    assertTrue("${t.name}.$name 的 enum 为空", e.jsonArray.isNotEmpty())
                }
            }
        }
    }

    @Test
    fun `至少注册了预期的只读工具`() {
        val names = registry().all().map { it.name }.toSet()
        listOf(
            "get_current_user", "get_rate_limit",
            "list_repos", "search_repos", "list_starred",
            "list_branches", "list_commits", "get_readme", "list_files", "read_file",
            "list_issues", "get_issue",
            "list_releases", "get_pages_status",
        ).forEach {
            assertTrue("缺少工具 $it", it in names)
        }
    }

    @Test
    fun `全部工具都标注为只读`() {
        // 这批工具全是只读的，annotation 要如实反映
        val resp = registry().toListResult()
        resp["tools"]!!.jsonArray.forEach { t ->
            val ann = t.jsonObject["annotations"]!!.jsonObject
            assertEquals("true", ann["readOnlyHint"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun `查不到的工具返回 null`() {
        assertNull(registry().find("不存在"))
    }
}
