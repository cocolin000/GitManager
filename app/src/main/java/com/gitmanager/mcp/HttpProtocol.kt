package com.gitmanager.mcp

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 极简 HTTP/1.1 读写。
 *
 * # 为什么自己写
 *
 * App 里没有 HTTP **服务端**（OkHttp 只有客户端）。可选项：
 *  - 引 Ktor server：十几 MB 的依赖 + 一堆协程组件，为一个小端点不划算
 *  - 引 NanoHTTPD：几十 KB，但已多年不维护
 *  - 自己写：只需要 `POST /mcp` 一个端点，200 行左右
 *
 * # 为什么不依赖 android.*
 *
 * 这个文件是**纯 Kotlin**，不 import 任何 android 包 ——
 * 这样才能在 JVM 单测里直接跑（不需要 Robolectric）。
 * 日志通过 lambda 注入（同 mcp-server 的 `log` 参数套路）。
 */

/** 请求体上限。MCP 的 JSON-RPC 消息是几百字节到几 KB，1MB 足够宽松。*/
internal const val MAX_HTTP_BODY_BYTES = 1 shl 20

class HttpParseException(message: String) : Exception(message)

/**
 * 一个已解析的请求。
 *
 * @param path 含 query（如 `/mcp?x=1`）。调用方自己 substringBefore('?')
 */
data class HttpRequest(
    val method: String,
    val path: String,
    /** 头名已转小写，便于不区分大小写地取用 */
    val headers: Map<String, String>,
    val body: String,
) {
    fun header(name: String): String? = headers[name.lowercase()]
}

/**
 * 一个待写出的响应。
 *
 * 统一带 `Connection: close`：每个连接处理一条请求就关。
 * 不做 keep-alive —— 少一个状态机能写错，且 MCP 客户端一次请求一个连接完全够用。
 */
data class HttpResponse(
    val status: Int,
    val body: String = "",
    val contentType: String? = null,
    val headers: List<Pair<String, String>> = emptyList(),
) {
    fun toBytes(): ByteArray {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reasonPhrase(status)).append("\r\n")
        if (contentType != null) {
            sb.append("Content-Type: ").append(contentType).append("\r\n")
        }
        sb.append("Content-Length: ").append(body.toByteArray(Charsets.UTF_8).size).append("\r\n")
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("Connection: close\r\n")
        sb.append("\r\n")

        val head = sb.toString().toByteArray(Charsets.UTF_8)
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        return head + bodyBytes
    }

    companion object {
        fun reasonPhrase(code: Int): String = when (code) {
            200 -> "OK"
            202 -> "Accepted"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            413 -> "Payload Too Large"
            500 -> "Internal Server Error"
            else -> "Unknown"
        }
    }
}

/**
 * 从流里读一条请求。
 *
 * 逐字节读到 `\r\n` 为止 —— 头部就几百字节，够用且实现简单。
 * 请求体按 Content-Length（或 chunked）读。
 *
 * @throws HttpParseException 报文不合法（调用方回 400）
 */
fun readHttpRequest(input: InputStream): HttpRequest {
    val requestLine = readLine(input) ?: throw HttpParseException("空请求")
    // "POST /mcp HTTP/1.1"
    val parts = requestLine.split(' ')
    if (parts.size < 3) throw HttpParseException("请求行格式错误：$requestLine")
    val method = parts[0].uppercase()
    val path = parts[1]

    val headers = LinkedHashMap<String, String>()
    while (true) {
        val line = readLine(input) ?: break
        if (line.isEmpty()) break
        val i = line.indexOf(':')
        if (i <= 0) throw HttpParseException("头部格式错误：$line")
        headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        if (headers.size > 100) throw HttpParseException("头部数量过多")
    }

    val body = when {
        headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true ->
            readChunkedBody(input)

        else -> {
            val len = headers["content-length"]?.toIntOrNull() ?: 0
            if (len < 0) throw HttpParseException("Content-Length 非法")
            if (len > MAX_HTTP_BODY_BYTES) throw HttpParseException("请求体过大")
            readExactly(input, len).toString(Charsets.UTF_8)
        }
    }

    return HttpRequest(method = method, path = path, headers = headers, body = body)
}

/** 读一行（到 `\n` 为止，去掉末尾的 `\r`）。流结束返回 null。*/
private fun readLine(input: InputStream): String? {
    val sb = StringBuilder()
    while (true) {
        val b = input.read()
        if (b == -1) return if (sb.isEmpty()) null else sb.toString()
        if (b == '\n'.code) return sb.toString()
        if (b != '\r'.code) sb.append(b.toChar())
        if (sb.length > 16 * 1024) throw HttpParseException("行过长")
    }
}

private fun readExactly(input: InputStream, len: Int): ByteArray {
    val buf = ByteArray(len)
    var read = 0
    while (read < len) {
        val n = input.read(buf, read, len - read)
        if (n < 0) throw HttpParseException("请求体不完整")
        read += n
    }
    return buf
}

/**
 * 解码 `Transfer-Encoding: chunked`。
 *
 * 有的 HTTP 客户端在不知道长度时会用 chunked 发 body（比如流式构造的请求）。
 * 不支持的话会读到空 body，表现为"发了请求但服务端说没有内容"。
 */
private fun readChunkedBody(input: InputStream): String {
    val out = ByteArrayOutputStream()
    while (true) {
        val sizeLine = readLine(input) ?: throw HttpParseException("chunked 被截断")
        // 形如 "1a" 或 "1a;ext=value"
        val size = sizeLine.substringBefore(';').trim().toIntOrNull(16)
            ?: throw HttpParseException("chunked 长度非法：$sizeLine")
        if (size == 0) {
            // 读完 trailer 直到空行
            while (true) {
                val l = readLine(input) ?: break
                if (l.isEmpty()) break
            }
            break
        }
        if (out.size() + size > MAX_HTTP_BODY_BYTES) throw HttpParseException("请求体过大")
        out.write(readExactly(input, size))
        readLine(input) // 块后的 CRLF
    }
    return out.toString("UTF-8")
}
