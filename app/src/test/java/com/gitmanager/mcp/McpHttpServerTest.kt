package com.gitmanager.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/**
 * Streamable HTTP 传输层（起真实服务 + 真实 HTTP 客户端）。
 *
 * 这一层最容易出的两类问题，都必须在这种"整链路"的测试里才能抓住：
 *  - 鉴权/来源校验漏掉 → 任何本机 App 都能调你的 GitHub 令牌
 *  - 状态码不符合 MCP 规范 → 客户端会把它当成协议错误（比如通知回了 200+body）
 */
class McpHttpServerTest {

    private val token = "test-token-0123456789"

    private lateinit var server: McpHttpServer
    private var port: Int = 0
    private val extraServers = mutableListOf<McpHttpServer>()

    private val jsonMedia = "application/json".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    @Before
    fun setUp() {
        port = freePort()
        server = McpHttpServer(
            port = port,
            tokenProvider = { token },
            serverProvider = { McpServer(registry = registry()) },
            log = {},
        )
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
        extraServers.forEach { it.stop() }
        extraServers.clear()
    }

    /** 用指定注册表另起一个实例，返回它的端口。*/
    private fun startWith(reg: ToolRegistry): Int {
        val p = freePort()
        val s = McpHttpServer(
            port = p,
            tokenProvider = { token },
            serverProvider = { McpServer(registry = reg) },
            log = {},
        )
        s.start()
        extraServers += s
        return p
    }

    private fun registry(): ToolRegistry = ToolRegistry().apply {
        register(
            Tool(
                name = "demo_tool",
                description = "演示工具",
                inputSchema = buildJsonObject { },
                handler = { "ok" },
            )
        )
    }

    private fun url(path: String = "/mcp") = "http://127.0.0.1:$port$path"

    private fun post(body: String, auth: String? = "Bearer $token", url: String = url()): okhttp3.Response {
        val builder = Request.Builder().url(url).post(body.toRequestBody(jsonMedia))
        if (auth != null) builder.header("Authorization", auth)
        return client.newCall(builder.build()).execute()
    }

    // ------------------------------------------------------------ 鉴权

    @Test
    fun `没有令牌应当 401`() {
        post("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""", auth = null).use { resp ->
            assertEquals(401, resp.code)
        }
    }

    @Test
    fun `错误令牌应当 401`() {
        post("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""", auth = "Bearer wrong").use { resp ->
            assertEquals(401, resp.code)
        }
    }

    @Test
    fun `非 Bearer 方案应当 401`() {
        // 只认 Bearer；Basic xxx 之类一律不行
        post("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""", auth = "Basic $token").use { resp ->
            assertEquals(401, resp.code)
        }
    }

    @Test
    fun `Bearer 大小写不敏感`() {
        post("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""", auth = "bearer $token").use { resp ->
            assertEquals(200, resp.code)
        }
    }

    // ------------------------------------------------------------ 协议语义

    @Test
    fun `合法请求返回 200 与 JSON-RPC 响应`() {
        post("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""").use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.header("Content-Type")!!.contains("application/json"))
            val body = Json.parseToJsonElement(resp.body!!.string()) as JsonObject
            assertEquals("2.0", body["jsonrpc"]!!.jsonPrimitive.content)
            assertEquals("1", body["id"]!!.jsonPrimitive.content)
            assertTrue(body.containsKey("result"))
        }
    }

    @Test
    fun `通知返回 202 且没有响应体`() {
        // 规范：只有通知时服务端必须回 202 且不带 body；
        // 回了 200 带 content 会被客户端当成协议错误
        post("""{"jsonrpc":"2.0","method":"notifications/initialized"}""").use { resp ->
            assertEquals(202, resp.code)
            assertEquals("", resp.body!!.string())
        }
    }

    @Test
    fun `GET 返回 405 并带 Allow 头`() {
        val resp = client.newCall(Request.Builder().url(url()).get().build()).execute()
        resp.use {
            assertEquals(405, it.code)
            assertEquals("POST", it.header("Allow"))
        }
    }

    @Test
    fun `未知路径返回 404`() {
        post("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""", url = url("/nope")).use { r ->
            assertEquals(404, r.code)
        }
    }

    @Test
    fun `带 Origin 头的请求一律拒绝`() {
        // 防 DNS rebinding：浏览器会带 Origin，MCP 客户端不会
        val req = Request.Builder().url(url())
            .header("Authorization", "Bearer $token")
            .header("Origin", "https://evil.example")
            .post("""{"jsonrpc":"2.0","id":1,"method":"initialize"}""".toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { assertEquals(403, it.code) }
    }

    @Test
    fun `无法解析的 JSON 返回 -32700`() {
        post("not json at all").use { resp ->
            assertEquals(200, resp.code)
            val body = Json.parseToJsonElement(resp.body!!.string()).jsonObject
            assertEquals(-32700, body["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        }
    }

    // ------------------------------------------------------------ 工具过滤

    @Test
    fun `停用的工具不出现在 tools_list 里`() {
        val filtered = filteredRegistry(registry().all(), setOf("demo_tool"))
        val p = startWith(filtered)
        post(
            """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""",
            url = "http://127.0.0.1:$p/mcp",
        ).use { resp ->
            val body = Json.parseToJsonElement(resp.body!!.string()).jsonObject
            val tools = body["result"]!!.jsonObject["tools"]!!.jsonArray
            assertTrue("停用的工具不该出现在 tools/list 里", tools.isEmpty())
        }
    }

    @Test
    fun `调用已停用的工具返回 JSON-RPC 错误`() {
        val filtered = filteredRegistry(registry().all(), setOf("demo_tool"))
        val p = startWith(filtered)
        post(
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"demo_tool","arguments":{}}}""",
            url = "http://127.0.0.1:$p/mcp",
        ).use { resp ->
            val body = Json.parseToJsonElement(resp.body!!.string()).jsonObject
            assertTrue("应当返回 error 而不是 result", body.containsKey("error"))
            assertEquals(-32602, body["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
        }
    }

    @Test
    fun `启用全部工具时 tools_list 含全部工具`() {
        post("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""").use { resp ->
            val body = Json.parseToJsonElement(resp.body!!.string()).jsonObject
            val tools = body["result"]!!.jsonObject["tools"]!!.jsonArray
            assertTrue(tools.any { it.jsonObject["name"]!!.jsonPrimitive.content == "demo_tool" })
            assertFalse(tools.isEmpty())
        }
    }
    // ------------------------------------------------------------ 访问日志

    /** 起一个会把日志收集起来的实例。*/
    private fun startLogging(): Pair<Int, java.util.concurrent.CopyOnWriteArrayList<String>> {
        val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val p = freePort()
        val s = McpHttpServer(
            port = p,
            tokenProvider = { token },
            serverProvider = { McpServer(registry = registry()) },
            log = { logs.add(it) },
        )
        s.start()
        extraServers += s
        return p to logs
    }

    @Test
    fun `访问日志记下方法 路径 状态码 耗时与来源`() {
        val (p, logs) = startLogging()
        post(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
            url = "http://127.0.0.1:$p/mcp",
        ).use { resp -> assertEquals(200, resp.code) }

        val line = logs.firstOrNull { it.startsWith("POST /mcp") }
        assertNotNull("每次调用都要有一行访问日志：$logs", line)
        assertTrue("要有状态码：$line", line!!.contains("→ 200"))
        assertTrue("要有耗时：$line", line.contains("ms"))
        assertTrue("要有来源地址：$line", line.contains("127.0.0.1"))
    }

    @Test
    fun `被鉴权拒绝的调用也进访问日志`() {
        val (p, logs) = startLogging()
        post(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
            auth = "Bearer wrong",
            url = "http://127.0.0.1:$p/mcp",
        ).use { resp -> assertEquals(401, resp.code) }

        assertTrue(
            "401 也要留一行（否则不知道有人在撞令牌）：$logs",
            logs.any { it.startsWith("POST /mcp") && it.contains("→ 401") },
        )
    }

    @Test
    fun `访问日志里不带令牌`() {
        val (p, logs) = startLogging()
        post(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
            url = "http://127.0.0.1:$p/mcp",
        ).use { }

        assertTrue(
            "令牌绝不能进日志（日志会被复制出去）：$logs",
            logs.none { it.contains(token) },
        )
    }

    @Test
    fun `路径不匹配的请求也留痕`() {
        val (p, logs) = startLogging()
        post(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
            url = "http://127.0.0.1:$p/other",
        ).use { resp -> assertEquals(404, resp.code) }

        assertTrue(
            "打错端口的客户端要看得到：$logs",
            logs.any { it.contains("/other") && it.contains("→ 404") },
        )
    }
    // ------------------------------------------------------------ 令牌开关

    @Test
    fun `关掉令牌校验后不带 Authorization 也能调用`() {
        val p = freePort()
        val s = McpHttpServer(
            port = p,
            tokenProvider = { token },
            serverProvider = { McpServer(registry = registry()) },
            authEnabled = { false },
            log = {},
        )
        s.start()
        extraServers += s

        post(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
            auth = null,
            url = "http://127.0.0.1:$p/mcp",
        ).use { resp -> assertEquals(200, resp.code) }
    }

    @Test
    fun `令牌开关实时生效 不用重启服务`() {
        // authEnabled 是每次请求现读的，用户改完设置立刻生效
        var require = true
        val p = freePort()
        val s = McpHttpServer(
            port = p,
            tokenProvider = { token },
            serverProvider = { McpServer(registry = registry()) },
            authEnabled = { require },
            log = {},
        )
        s.start()
        extraServers += s

        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""
        post(body, auth = null, url = "http://127.0.0.1:$p/mcp").use { resp ->
            assertEquals("开着校验时没令牌必须 401", 401, resp.code)
        }

        require = false
        post(body, auth = null, url = "http://127.0.0.1:$p/mcp").use { resp ->
            assertEquals("关掉后被立即放行", 200, resp.code)
        }

        require = true
        post(body, auth = null, url = "http://127.0.0.1:$p/mcp").use { resp ->
            assertEquals("再打开后立刻恢复拦截", 401, resp.code)
        }
    }
}
