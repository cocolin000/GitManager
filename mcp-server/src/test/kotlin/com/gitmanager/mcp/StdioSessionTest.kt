package com.gitmanager.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.PrintStream

/**
 * 端到端的 stdio 会话。
 *
 * # 为什么这个测试必须存在
 *
 * MCP 规范有一条硬要求：**stdout 只能有合法的 MCP 消息**。
 * 只要有一行日志或调试输出漏到 stdout，客户端就会解析失败，
 * 而现象是「服务端启动了但永远没响应」—— 没有任何错误提示，
 * 几乎无法从外部排查。
 *
 * 这个测试把整条 stdin/stdout 链路跑一遍，然后逐行校验输出：
 * 每一行都必须是合法 JSON、都带 jsonrpc 版本、通知不能产生输出。
 */
class StdioSessionTest {

    private fun run(input: String): Pair<List<String>, List<String>> {
        val registry = ToolRegistry().apply {
            register(
                Tool(
                    name = "echo",
                    description = "回显",
                    inputSchema = schema { string("text", "内容", required = true) },
                    handler = { it.string("text", required = true)!! },
                )
            )
        }
        val server = McpServer(registry, serverVersion = "1.0.0")

        val outBytes = ByteArrayOutputStream()
        val out = PrintStream(outBytes, true, "UTF-8")
        val reader = BufferedReader(
            InputStreamReader(ByteArrayInputStream(input.toByteArray(Charsets.UTF_8)), Charsets.UTF_8)
        )

        val logs = mutableListOf<String>()
        serve(server, reader, out, { logs += it })

        val lines = outBytes.toString("UTF-8")
            .split('\n')
            .filter { it.isNotBlank() }
        return lines to logs
    }

    @Test
    fun `完整握手加工具调用的输出全是合法 JSON-RPC`() {
        val input = """
            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}
            {"jsonrpc":"2.0","method":"notifications/initialized"}
            {"jsonrpc":"2.0","id":2,"method":"tools/list"}
            {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"echo","arguments":{"text":"你好"}}}
        """.trimIndent() + "\n"

        val (lines, _) = run(input)

        // 4 条请求里有 1 条是通知 → 只能有 3 行输出
        assertEquals("通知不能产生输出行", 3, lines.size)

        lines.forEach { line ->
            val obj = Json.parseToJsonElement(line) as JsonObject
            assertEquals("每行都必须是合法 JSON-RPC", "2.0",
                obj["jsonrpc"]!!.jsonPrimitive.content)
            // 一行一条消息，不能有内嵌换行
            assertTrue("不能有内嵌换行", !line.contains("\n"))
        }

        // 逐个确认 id 对应得好
        assertEquals("1", (Json.parseToJsonElement(lines[0]) as JsonObject)["id"]!!.jsonPrimitive.content)
        assertEquals("2", (Json.parseToJsonElement(lines[1]) as JsonObject)["id"]!!.jsonPrimitive.content)
        assertEquals("3", (Json.parseToJsonElement(lines[2]) as JsonObject)["id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `中文内容在输出里不乱码`() {
        val (lines, _) = run(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"echo","arguments":{"text":"中文测试"}}}""" + "\n"
        )
        val text = (Json.parseToJsonElement(lines[0]) as JsonObject)
            .getValue("result").jsonObject
            .getValue("content").let { it.toString() }
        assertTrue("UTF-8 编码不能丢：$text", text.contains("中文测试"))
    }

    @Test
    fun `畸形输入不会让服务崩掉后续请求`() {
        // 第一条是垃圾，第二条是正常请求 —— 第二条必须仍然得到响应
        val input = "这不是 json\n" +
            """{"jsonrpc":"2.0","id":9,"method":"tools/list"}""" + "\n"

        val (lines, _) = run(input)

        assertEquals(2, lines.size)
        val first = Json.parseToJsonElement(lines[0]) as JsonObject
        assertEquals(
            RpcError.PARSE_ERROR,
            first["error"]!!.jsonObject["code"]!!.jsonPrimitive.content.toInt()
        )
        val second = Json.parseToJsonElement(lines[1]) as JsonObject
        assertEquals("9", second["id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `空行被忽略`() {
        val input = "\n\n" +
            """{"jsonrpc":"2.0","id":1,"method":"ping"}""" + "\n\n"

        val (lines, _) = run(input)
        assertEquals(1, lines.size)
    }

    @Test
    fun `日志不写进 stdout`() {
        val (lines, logs) = run(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"echo","arguments":{"text":"x"}}}""" + "\n"
        )
        // 服务有日志输出（stdin 关闭时会记一条），日志都在 logs 里，不在 stdout
        assertEquals(1, lines.size)
        assertTrue("应该产生了日志", logs.isNotEmpty())
    }
}
