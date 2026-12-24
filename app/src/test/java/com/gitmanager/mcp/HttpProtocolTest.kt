package com.gitmanager.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * HTTP 报文解析。
 *
 * 这个解析器是**唯一的入口**：它错了，后面所有的鉴权与 JSON-RPC 都白搭
 * （比如 body 读少了 → JSON 解析失败 → 客户端看到"协议错误"，
 * 但真正的原因是这里）。
 */
class HttpProtocolTest {

    private fun parse(raw: String) = readHttpRequest(ByteArrayInputStream(raw.toByteArray()))

    @Test
    fun `标准 POST 请求能被解析`() {
        val raw = "POST /mcp HTTP/1.1\r\n" +
            "Host: 127.0.0.1:8848\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: 17\r\n" +
            "\r\n" +
            "{\"jsonrpc\":\"2.0\"}"

        val req = parse(raw)
        assertEquals("POST", req.method)
        assertEquals("/mcp", req.path)
        assertEquals("application/json", req.header("content-type"))
        assertEquals("127.0.0.1:8848", req.header("host"))
        assertEquals("{\"jsonrpc\":\"2.0\"}", req.body)
    }

    @Test
    fun `头名不区分大小写`() {
        // 客户端大小写五花八门（Authorization / authorization 都见过）
        val raw = "POST /mcp HTTP/1.1\r\nAuthorization: Bearer abc\r\nContent-Length: 0\r\n\r\n"
        assertEquals("Bearer abc", parse(raw).header("AUTHORIZATION"))
        assertEquals("Bearer abc", parse(raw).header("authorization"))
    }

    @Test
    fun `没有 body 的请求（GET）应当正常解析`() {
        val req = parse("GET /mcp HTTP/1.1\r\nHost: x\r\n\r\n")
        assertEquals("GET", req.method)
        assertEquals("", req.body)
    }

    @Test
    fun `query 保留在 path 里由调用方处理`() {
        assertEquals("/mcp?x=1", parse("GET /mcp?x=1 HTTP/1.1\r\n\r\n").path)
    }

    @Test
    fun `请求行无版本号时应当报错`() {
        try {
            parse("BOGUS\r\n\r\n")
            fail("非法请求行应当抛异常")
        } catch (e: HttpParseException) {
            // 期望
        }
    }

    @Test
    fun `头格式错误应当报错`() {
        try {
            parse("POST /mcp HTTP/1.1\r\nBadHeaderNoColon\r\n\r\n")
            fail("非法头应当抛异常")
        } catch (e: HttpParseException) {
            // 期望
        }
    }

    @Test
    fun `chunked 请求体应当被正确拼接`() {
        val raw = "POST /mcp HTTP/1.1\r\n" +
            "Transfer-Encoding: chunked\r\n" +
            "\r\n" +
            "4\r\n{\"js\r\n" +
            "D\r\nonrpc\":\"2.0\"}\r\n" + // 13 字节 = 0xD
            "0\r\n\r\n"                       // 结束块
        assertEquals("{\"jsonrpc\":\"2.0\"}", parse(raw).body)
    }

    @Test
    fun `下划线大小写混合的 method 会归一化`() {
        assertEquals("POST", parse("post /mcp HTTP/1.1\r\n\r\n").method)
    }

    @Test
    fun `响应带 Content-Length 与 Connection close`() {
        val bytes = HttpResponse(200, body = "{\"ok\":true}", contentType = "application/json").toBytes()
        val text = String(bytes, Charsets.UTF_8)
        assertTrue(text.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(text.contains("Content-Length: 11\r\n"))
        assertTrue(text.contains("Connection: close\r\n"))
        assertTrue(text.endsWith("\r\n\r\n{\"ok\":true}"))
    }

    @Test
    fun `Content-Length 按字节数算而不是字符数`() {
        // 中文的 UTF-8 字节数远大于字符数 —— 按字符数算会导致
        // 客户端读到半个汉字就断，或者一直等后续字节
        val bytes = HttpResponse(200, body = "中文", contentType = "text/plain").toBytes()
        val text = String(bytes, Charsets.UTF_8)
        assertTrue(text.contains("Content-Length: 6\r\n"))
    }

    @Test
    fun `202 无内容响应仍有 Content-Length 0`() {
        val text = String(HttpResponse(202).toBytes(), Charsets.UTF_8)
        assertTrue(text.startsWith("HTTP/1.1 202 Accepted\r\n"))
        assertTrue(text.contains("Content-Length: 0\r\n"))
    }

    @Test
    fun `响应可以附加自定义头`() {
        val text = String(
            HttpResponse(401, headers = listOf("WWW-Authenticate" to "Bearer")).toBytes(),
            Charsets.UTF_8,
        )
        assertTrue(text.contains("WWW-Authenticate: Bearer\r\n"))
    }

    @Test
    fun `空流返回空结果而不是崩溃`() {
        try {
            assertNull(readHttpRequest(ByteArrayInputStream(ByteArray(0))))
        } catch (e: HttpParseException) {
            // 抛异常也是可接受的：调用方按 400 处理
            assertNotNull(e.message)
        }
    }
}
