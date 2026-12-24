package com.gitmanager.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MCP 协议分发。
 *
 * 只用一个假工具，不碰网络 —— 这里要验证的是协议行为，不是 GitHub 调用。
 */
class McpServerTest {

    private fun registry(): ToolRegistry = ToolRegistry().apply {
        register(
            Tool(
                name = "echo",
                description = "回显传入的 text",
                inputSchema = schema {
                    string("text", "要回显的内容", required = true)
                },
                handler = { args -> args.string("text", required = true)!! },
            )
        )
        register(
            Tool(
                name = "boom",
                description = "总是抛 ToolException",
                inputSchema = emptySchema(),
                handler = { throw ToolException("参数不合法的说明") },
            )
        )
        register(
            Tool(
                name = "crash",
                description = "总是抛普通异常",
                inputSchema = emptySchema(),
                handler = { throw IllegalStateException("内部炸了") },
            )
        )
    }

    private fun server() = McpServer(registry(), serverVersion = "9.9.9")

    private fun call(name: String, args: JsonObject = buildJsonObject { }) =
        RpcRequest(
            id = JsonPrimitive(1),
            method = "tools/call",
            params = buildJsonObject {
                put("name", name)
                put("arguments", args)
            },
        )

    // ---------- initialize ----------

    @Test
    fun `initialize 返回协议版本与服务端信息`() = runBlocking {
        val resp = server().handle(
            RpcRequest(
                id = JsonPrimitive(1),
                method = "initialize",
                params = buildJsonObject {
                    put("protocolVersion", "2025-06-18")
                    put("capabilities", buildJsonObject { })
                    put("clientInfo", buildJsonObject { put("name", "test"); put("version", "1") })
                },
            )
        )!!
        val result = resp["result"]!!.jsonObject
        assertEquals("2025-06-18", result["protocolVersion"]!!.jsonPrimitive.content)
        assertEquals("gitmanager-mcp", result["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("9.9.9", result["serverInfo"]!!.jsonObject["version"]!!.jsonPrimitive.content)
        // 必须声明 tools 能力，否则客户端不会调 tools/list
        assertNotNull(result["capabilities"]!!.jsonObject["tools"])
    }

    @Test
    fun `initialize 对客户端请求的旧版本原样回声`() = runBlocking {
        // 规范：支持就原样返回，不要擅自升级
        val resp = server().handle(
            RpcRequest(
                id = JsonPrimitive(1),
                method = "initialize",
                params = buildJsonObject { put("protocolVersion", "2024-11-05") },
            )
        )!!
        assertEquals(
            "2024-11-05",
            resp["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content
        )
    }

    @Test
    fun `initialize 对不认识的版本回落到自己支持的版本`() = runBlocking {
        val resp = server().handle(
            RpcRequest(
                id = JsonPrimitive(1),
                method = "initialize",
                params = buildJsonObject { put("protocolVersion", "1999-01-01") },
            )
        )!!
        assertEquals(
            McpServer.DEFAULT_PROTOCOL_VERSION,
            resp["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content
        )
    }

    @Test
    fun `initialize 没有 params 也不崩`() = runBlocking {
        val resp = server().handle(RpcRequest(JsonPrimitive(1), "initialize", null))!!
        assertNotNull(resp["result"])
    }

    // ---------- 通知 ----------

    @Test
    fun `notifications initialised 不返回任何内容`() = runBlocking {
        // 这条错了客户端会当成协议错误
        val resp = server().handle(
            RpcRequest(id = null, method = "notifications/initialized", params = null)
        )
        assertNull("通知必须没有响应", resp)
    }

    @Test
    fun `任意 notifications 前缀的方法都不响应`() = runBlocking {
        val resp = server().handle(
            RpcRequest(id = null, method = "notifications/cancelled", params = null)
        )
        assertNull(resp)
    }

    // ---------- ping ----------

    @Test
    fun `ping 返回空结果`() = runBlocking {
        val resp = server().handle(RpcRequest(JsonPrimitive(1), "ping", null))!!
        assertEquals(JsonObject(emptyMap()), resp["result"])
    }

    // ---------- 未知方法 ----------

    @Test
    fun `未知方法返回 -32601`() = runBlocking {
        val resp = server().handle(RpcRequest(JsonPrimitive(1), "resources/list", null))!!
        val err = resp["error"]!!.jsonObject
        assertEquals(RpcError.METHOD_NOT_FOUND, err["code"]!!.jsonPrimitive.content.toInt())
        assertNull("未知方法不能有 result", resp["result"])
    }

    // ---------- tools/list ----------

    @Test
    fun `tools list 返回全部工具且带 schema`() = runBlocking {
        val resp = server().handle(RpcRequest(JsonPrimitive(1), "tools/list", null))!!
        val tools = resp["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(3, tools.size)
        val echo = tools.map { it.jsonObject }.first { it["name"]!!.jsonPrimitive.content == "echo" }
        assertEquals("object", echo["inputSchema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val props = echo["inputSchema"]!!.jsonObject["properties"]!!.jsonObject
        assertTrue("必须有 text 字段", props.containsKey("text"))
        // 只读标注：客户端据此可以不弹确认框
        assertEquals(
            "true",
            echo["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.content
        )
    }

    // ---------- tools/call ----------

    @Test
    fun `工具调用成功返回文本内容`() = runBlocking {
        val resp = server().handle(
            call("echo", buildJsonObject { put("text", "你好") })
        )!!
        val result = resp["result"]!!.jsonObject
        val text = result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertEquals("你好", text)
        assertEquals("false", result["isError"]!!.jsonPrimitive.content)
    }

    @Test
    fun `未知工具返回 JSON-RPC 错误`() = runBlocking {
        val resp = server().handle(call("no_such_tool"))!!
        val err = resp["error"]!!.jsonObject
        assertEquals(RpcError.INVALID_PARAMS, err["code"]!!.jsonPrimitive.content.toInt())
        val msg = err["message"]!!.jsonPrimitive.content
        assertTrue("错误信息要列出可用工具：$msg", msg.contains("echo"))
    }

    @Test
    fun `缺 name 参数时返回 JSON-RPC 错误`() = runBlocking {
        val resp = server().handle(
            RpcRequest(JsonPrimitive(1), "tools/call", buildJsonObject { })
        )!!
        assertEquals(
            RpcError.INVALID_PARAMS,
            resp["error"]!!.jsonObject["code"]!!.jsonPrimitive.content.toInt()
        )
    }

    @Test
    fun `ToolException 变成 isError 结果而不是协议错误`() = runBlocking {
        // 参数错要让模型看到并能重试，走协议错误的话模型拿不到可读信息
        val resp = server().handle(call("boom"))!!
        val result = resp["result"]!!.jsonObject
        assertEquals("true", result["isError"]!!.jsonPrimitive.content)
        val text = result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertEquals("参数不合法的说明", text)
        assertNull("这不该是协议层错误", resp["error"])
    }

    @Test
    fun `普通异常也变成 isError 且不吐栈追踪`() = runBlocking {
        val resp = server().handle(call("crash"))!!
        val result = resp["result"]!!.jsonObject
        assertEquals("true", result["isError"]!!.jsonPrimitive.content)
        val text = result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue("要带上原因：$text", text.contains("内部炸了"))
        assertFalse("不能把栈追踪给模型：$text", text.contains("at com.gitmanager"))
    }

    @Test
    fun `缺少必填参数时给出可读的 isError`() = runBlocking {
        val resp = server().handle(call("echo", buildJsonObject { }))!!
        val result = resp["result"]!!.jsonObject
        assertEquals("true", result["isError"]!!.jsonPrimitive.content)
        val text = result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue("要点明缺哪个参数：$text", text.contains("text"))
    }

    @Test
    fun `多传参数被拒绝`() = runBlocking {
        // 模型臆造字段名很常见，静默忽略会让它以为参数生效了
        val resp = server().handle(
            call("echo", buildJsonObject {
                put("text", "hi")
                put("unknown_field", 1)
            })
        )!!
        val result = resp["result"]!!.jsonObject
        assertEquals("true", result["isError"]!!.jsonPrimitive.content)
        val text = result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue("要点明哪个参数不认识：$text", text.contains("unknown_field"))
    }

    @Test
    fun `arguments 缺失时按空对象处理`() = runBlocking {
        val resp = server().handle(
            RpcRequest(
                JsonPrimitive(1), "tools/call",
                buildJsonObject { put("name", "echo") },
            )
        )!!
        // 不会崩，而是走"缺必填参数"的 isError
        assertEquals("true", resp["result"]!!.jsonObject["isError"]!!.jsonPrimitive.content)
    }

    // ---------- 审计日志 ----------

    @Test
    fun `成功的工具调用也要写日志`() = runBlocking {
        // 以前只记失败，事后想知道"AI 到底调了什么"是查不到的
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        srv.handle(call("echo", buildJsonObject { put("text", "hi") }))
        assertTrue(
            "成功调用必须留痕：$logs",
            logs.any { it.contains("echo") && it.contains("成功") },
        )
    }

    @Test
    fun `日志里带上入参摘要`() = runBlocking {
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        srv.handle(call("echo", buildJsonObject { put("text", "可定位的参数") }))
        assertTrue(
            "日志里要有参数，否则追不回来龙去脉：$logs",
            logs.any { it.contains("可定位的参数") },
        )
    }

    @Test
    fun `超长入参在日志里被截断`() = runBlocking {
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        val huge = "x".repeat(5000)
        srv.handle(call("echo", buildJsonObject { put("text", huge) }))
        val line = logs.first { it.contains("echo") }
        // 一整篇 issue 正文全写进日志会把「运行日志」页刷爆
        assertTrue("日志行应当被截断（实际 ${line.length} 字符）", line.length < 600)
    }
    // ---------- 调用日志：不止 tools/call ----------

    @Test
    fun `initialize 的日志里带上客户端身份与协商版本`() = runBlocking {
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        srv.handle(
            RpcRequest(
                id = JsonPrimitive(1),
                method = "initialize",
                params = buildJsonObject {
                    put("protocolVersion", "2025-03-26")
                    put("clientInfo", buildJsonObject { put("name", "claude-code"); put("version", "0.2.9") })
                },
            )
        )
        val line = logs.firstOrNull { it.contains("initialize") }
        assertNotNull("initialize 必须留痕（连上来但没用工具也要看得到）：$logs", line)
        assertTrue("要有客户端名：$line", line!!.contains("claude-code"))
        assertTrue("要有协商后的协议版本：$line", line.contains("2025-03-26"))
    }

    @Test
    fun `initialize 没带 clientInfo 也不炸`() = runBlocking {
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        srv.handle(RpcRequest(id = JsonPrimitive(1), method = "initialize", params = null))
        assertTrue(logs.any { it.contains("initialize") && it.contains("未知客户端") })
    }

    @Test
    fun `tools_list 也留痕`() = runBlocking {
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        srv.handle(RpcRequest(id = JsonPrimitive(1), method = "tools/list", params = null))
        val line = logs.firstOrNull { it.contains("tools/list") }
        assertNotNull("tools/list 必须留痕：$logs", line)
        assertTrue("要带工具数量：$line", line!!.contains("3"))
    }

    @Test
    fun `未知工具的调用也留痕`() = runBlocking {
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        srv.handle(call("no_such_tool"))
        assertTrue(
            "调了不存在的工具要记下它想调什么：$logs",
            logs.any { it.contains("no_such_tool") },
        )
    }

    @Test
    fun `缺 name 的 tools_call 也留痕`() = runBlocking {
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        srv.handle(
            RpcRequest(
                id = JsonPrimitive(1),
                method = "tools/call",
                params = buildJsonObject { put("arguments", buildJsonObject { }) },
            )
        )
        assertTrue(logs.any { it.contains("tools/call") && it.contains("name") })
    }

    @Test
    fun `未实现的方法也留痕`() = runBlocking {
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        srv.handle(RpcRequest(id = JsonPrimitive(1), method = "resources/list", params = null))
        assertTrue(logs.any { it.contains("resources/list") })
    }

    @Test
    fun `工具调用日志带耗时`() = runBlocking {
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        srv.handle(call("echo", buildJsonObject { put("text", "hi") }))
        val line = logs.first { it.contains("echo") }
        assertTrue("要有耗时（毫秒）：$line", Regex("""（\d+ms）""").containsMatchIn(line))
    }

    @Test
    fun `失败的调用日志同样带耗时`() = runBlocking {
        val logs = mutableListOf<String>()
        val srv = McpServer(registry(), log = { logs.add(it) })
        srv.handle(call("crash"))
        val line = logs.first { it.contains("crash") }
        assertTrue("失败的也要有耗时：$line", Regex("""（\d+ms）""").containsMatchIn(line))
    }
}
