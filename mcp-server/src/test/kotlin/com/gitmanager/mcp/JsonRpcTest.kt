package com.gitmanager.mcp

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JSON-RPC 2.0 的解析。
 *
 * 这里的坑全在"没有 id 的消息"上：MCP 的
 * `notifications/initialized` 是通知，**不能有任何响应**。
 * 判断错了客户端会直接报协议错误。
 */
class JsonRpcTest {

    @Test
    fun `解析普通的请求`() {
        val req = parseRpcRequest(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""
        )
        assertNotNull(req)
        assertEquals("tools/list", req!!.method)
        assertEquals(1, req.id?.jsonPrimitive?.content?.toInt())
        assertFalse("有 id 就不是通知", req.isNotification)
    }

    @Test
    fun `没有 id 就是通知`() {
        val req = parseRpcRequest(
            """{"jsonrpc":"2.0","method":"notifications/initialized"}"""
        )!!
        assertNull(req.id)
        assertTrue("没有 id 必须识别为通知", req.isNotification)
    }

    @Test
    fun `id 为 null 也算通知`() {
        // 规范禁止用 null 作为请求 id，视作通知
        val req = parseRpcRequest("""{"jsonrpc":"2.0","id":null,"method":"ping"}""")!!
        assertTrue(req.isNotification)
    }

    @Test
    fun `id 可以是字符串`() {
        val req = parseRpcRequest("""{"jsonrpc":"2.0","id":"abc-1","method":"ping"}""")!!
        assertEquals("abc-1", req.id?.jsonPrimitive?.content)
        assertFalse(req.isNotification)
    }

    @Test
    fun `不是 JSON 时返回 null`() {
        assertNull(parseRpcRequest("这不是 json"))
        assertNull(parseRpcRequest("{"))
        assertNull(parseRpcRequest(""))
    }

    @Test
    fun `缺少 method 时返回 null`() {
        assertNull(parseRpcRequest("""{"jsonrpc":"2.0","id":1}"""))
        assertNull(parseRpcRequest("""{"jsonrpc":"2.0","id":1,"method":123}"""))
    }

    @Test
    fun `params 缺失时为 null 而不是崩`() {
        val req = parseRpcRequest("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")!!
        assertNull(req.params)
    }

    @Test
    fun `成功响应带上 jsonrpc 版本与 id`() {
        val r = rpcResult(JsonPrimitive(7), JsonObject(emptyMap()))
        assertEquals("2.0", r["jsonrpc"]!!.jsonPrimitive.content)
        assertEquals("7", r["id"]!!.jsonPrimitive.content)
        assertNotNull(r["result"])
    }

    @Test
    fun `错误响应带 code 与 message`() {
        val r = rpcError(JsonPrimitive(1), RpcError.METHOD_NOT_FOUND, "未实现")
        assertEquals(-32601, r["error"]!!.jsonObject["code"]!!.jsonPrimitive.content.toInt())
        assertEquals("未实现", r["error"]!!.jsonObject["message"]!!.jsonPrimitive.content)
    }

    @Test
    fun `id 未知时错误响应里的 id 是 null`() {
        val r = rpcError(null, RpcError.PARSE_ERROR, "解析失败")
        assertEquals(JsonNull, r["id"])
    }
}
