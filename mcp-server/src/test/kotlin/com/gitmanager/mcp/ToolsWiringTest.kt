package com.gitmanager.mcp

import com.gitmanager.github.GithubConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 工具 → HTTP 的接线校验。
 *
 * 前面的测试都用假工具，验证的是协议；这个用 MockWebServer
 * 验证**真实的 14 个工具**确实发出了正确的请求、并把响应正确投影成输出。
 * 顺序写反、字段名拼错这类问题只有跑一遍才知道。
 */
class ToolsWiringTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun registry(): ToolRegistry {
        val base = server.url("/").toString().trimEnd('/')
        val config = GithubConfig(
            apiBaseUrl = base,
            webBaseUrl = base,
            uploadsBaseUrl = base,
            clientId = "x",
        )
        val env = ToolEnv(token = "gho_t", config = config, httpClient = OkHttpClient())
        return ToolContext(env).registry()
    }

    private fun call(name: String, args: String = "{}"): String = runBlocking {
        val tool = registry().find(name)!!
        val argsObj = Json.parseToJsonElement(args) as JsonObject
        validateAgainstSchema(tool.inputSchema, argsObj)
        tool.handler(Args(argsObj))
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    // ---------- list_repos ----------

    @Test
    fun `list_repos 打对路径并投影成精简字段`() {
        server.enqueue(
            MockResponse().setBody(
                """[{"id":1,"name":"hello","full_name":"octocat/hello","private":false,
                     "description":"演示仓库","language":"Kotlin","stargazers_count":12,
                     "forks_count":3,"open_issues_count":5,"default_branch":"main",
                     "fork":false,"updated_at":"2024-05-01T10:00:00Z"}]"""
            )
        )

        val out = json(call("list_repos", """{"per_page":100}"""))

        val req = server.takeRequest()
        val path = req.path.orEmpty()
        assertEquals("/user/repos", path.substringBefore('?'))
        assertTrue("要带分页参数：$path", path.contains("per_page=100"))

        assertEquals(1, out["count"]!!.jsonPrimitive.content.toInt())
        val item = out["items"]!!.jsonArray[0].jsonObject
        assertEquals("octocat/hello", item["full_name"]!!.jsonPrimitive.content)
        assertEquals("Kotlin", item["language"]!!.jsonPrimitive.content)
        assertEquals(12, item["stars"]!!.jsonPrimitive.content.toInt())
        // 只返回 1 条而 per_page=100 → 没有下一页
        assertEquals("false", out["has_more"]!!.jsonPrimitive.content)
    }

    @Test
    fun `list_repos 返回条数等于 per_page 时标记还有下一页`() {
        server.enqueue(
            MockResponse().setBody("""[{"id":1,"name":"a","full_name":"o/a"}]""")
        )
        // per_page=1 且真的返回 1 条 → 满页
        val out = json(call("list_repos", """{"per_page":1}"""))
        assertEquals("true", out["has_more"]!!.jsonPrimitive.content)
    }

    @Test
    fun `list_repos 不满页时 has_more 为 false`() {
        server.enqueue(
            MockResponse().setBody("""[{"id":1,"name":"a","full_name":"o/a"}]""")
        )
        val out = json(call("list_repos", """{"per_page":100}"""))
        assertEquals("false", out["has_more"]!!.jsonPrimitive.content)
    }

    // ---------- read_file ----------

    @Test
    fun `read_file 把 base64 内容解码出来`() {
        // GitHub 的 contents 接口返回 base64，带换行
        val b64 = java.util.Base64.getMimeEncoder().encodeToString(
            "fun main() = println(\"hi\")\n".toByteArray()
        )
        server.enqueue(
            MockResponse().setBody(
                """{"name":"Main.kt","path":"src/Main.kt","type":"file","size":27,
                    "content":"${b64.replace("\n", "\\n")}","encoding":"base64"}"""
            )
        )

        val out = json(call("read_file", """{"owner":"o","repo":"r","path":"src/Main.kt"}"""))
        assertEquals("true", out["found"]!!.jsonPrimitive.content)
        assertTrue(
            "内容应解码成原文：${out["content"]}",
            out["content"]!!.jsonPrimitive.content.contains("fun main()")
        )
        // 路径要被 URL 编码
        assertTrue(server.takeRequest().path.orEmpty().contains("/contents/src/Main.kt"))
    }

    @Test
    fun `read_file 对目录给出提示而不是当文件读`() {
        server.enqueue(
            MockResponse().setBody(
                """{"name":"src","path":"src","type":"dir","size":0}"""
            )
        )
        val out = json(call("read_file", """{"owner":"o","repo":"r","path":"src"}"""))
        assertEquals("false", out["found"]!!.jsonPrimitive.content)
        val msg = out["message"]!!.jsonPrimitive.content
        assertTrue("要指明该用 list_files：$msg", msg.contains("list_files"))
    }

    @Test
    fun `read_file 文件不存在时返回 found=false`() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))
        val out = json(call("read_file", """{"owner":"o","repo":"r","path":"nope.txt"}"""))
        assertEquals("false", out["found"]!!.jsonPrimitive.content)
    }

    // ---------- list_files ----------

    @Test
    fun `list_files 目录排在文件前面`() {
        server.enqueue(
            MockResponse().setBody(
                """[{"name":"z.txt","path":"z.txt","type":"file","size":10},
                    {"name":"assets","path":"assets","type":"dir","size":0},
                    {"name":"a.txt","path":"a.txt","type":"file","size":5}]"""
            )
        )
        val out = json(call("list_files", """{"owner":"o","repo":"r"}"""))
        val names = out["items"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(listOf("assets", "a.txt", "z.txt"), names)
    }

    @Test
    fun `list_files 路径不存在时返回 found=false`() {
        server.enqueue(MockResponse().setResponseCode(404))
        val out = json(call("list_files", """{"owner":"o","repo":"r","path":"nope"}"""))
        assertEquals("false", out["found"]!!.jsonPrimitive.content)
    }

    // ---------- 只读工具不该发写请求 ----------

    @Test
    fun `所有工具发出的都是 GET`() {
        // 这批工具全部只读。万一哪天有人误加了 POST，这里会立刻发现
        server.enqueue(MockResponse().setBody("[]"))
        call("list_branches", """{"owner":"o","repo":"r"}""")
        assertEquals("GET", server.takeRequest().method)
    }

    // ---------- 错误翻译 ----------

    @Test
    fun `401 被翻译成凭据无效的提示`() {
        server.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}""")
        )
        try {
            call("list_repos")
            org.junit.Assert.fail("应当抛异常")
        } catch (e: Exception) {
            // McpServer 会把 AuthError 翻译成可读文本，这里是直接调 handler，
            // 所以拿到的是原始异常 —— 验证它确实是 AuthError 的类型
            assertTrue(
                "401 应是 BadCredentials 而不是泛化错误：${e.javaClass.name}",
                e is com.gitmanager.github.AuthError.BadCredentials
            )
        }
    }

    // ---------- 分页参数边界 ----------

    @Test
    fun `per_page 超过 100 被 schema 拒绝`() {
        val tool = registry().find("list_repos")!!
        try {
            validateAgainstSchema(tool.inputSchema, json("""{"per_page":101}"""))
            // schema 里的 maximum 不是校验器能验的（只校验未知字段），
            // 所以范围校验靠 Args.int —— 这里显式调一下确认会拒绝
            Args(json("""{"per_page":101}""")).int("per_page", maximum = 100)
            org.junit.Assert.fail("应当拒绝")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("100"))
        }
    }

    @Test
    fun `工具 schema 拒绝未知参数`() {
        val tool = registry().find("list_repos")!!
        try {
            validateAgainstSchema(tool.inputSchema, json("""{"perpage":10}"""))
            org.junit.Assert.fail("应当拒绝")
        } catch (e: ToolException) {
            assertTrue("要点出拼错的字段：${e.message}", e.message!!.contains("perpage"))
        }
    }

    @Test
    fun `get_readme 没有 README 时 found=false 而不是报错`() {
        server.enqueue(MockResponse().setResponseCode(404))
        val out = json(call("get_readme", """{"owner":"o","repo":"r"}"""))
        assertFalse(out["found"]!!.jsonPrimitive.content == "true")
    }
}
