package com.gitmanager.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * 应用内的 MCP HTTP 服务端（Transport: Streamable HTTP）。
 *
 * # 端点
 *
 * 只有一个：`POST /mcp`
 *  - 有 `id` 的请求 → `200` + `application/json` 的 JSON-RPC 响应
 *  - 通知（无 `id`） → `202 Accepted` 且**空 body**（规范要求）
 *  - `GET /mcp` → `405`（我们不提供 SSE 推送流，规范允许这样回）
 *  - 其它路径 → `404`
 *
 * # 两条必须做的安全校验
 *
 * 1. **`Authorization: Bearer <token>`** —— Android 上 `127.0.0.1` **不是**
 *    App 间隔离通道，任何有 INTERNET 权限的 App 都能连这个端口；
 *    我们同时监听局域网地址，同一网段的设备也能连。没有令牌等于敞开。
 * 2. **拒绝带 `Origin` 头的请求** —— 防 DNS rebinding 攻击。
 *    MCP 客户端（不是浏览器）不会发这个头，带了就说明来源可疑。
 *
 * # 为什么连一个请求就关连接
 *
 * 不做 keep-alive：少一个状态机就少一类 bug，而 MCP 客户端每次请求
 * 开一个新连接完全够用（消息频率低）。
 */
class McpHttpServer(
    private val port: Int,
    /** 当前访问令牌。每次请求实时读，重置令牌后立即生效不需重启服务 */
    private val tokenProvider: () -> String,
    /** 当前的 [McpServer]。工具开关变化后重建，这里每次取最新的 */
    private val serverProvider: () -> McpServer,
    /**
     * 是否要求带访问令牌。每次请求实时读（用户在设置里改完立即生效，不用重启）。
     *
     * 关掉时**不做任何鉴权** —— 能连到端口的就能调工具。所以 UI 上必须有警示，
     * 日志里也要留痕（见 [start]）。
     */
    private val authEnabled: () -> Boolean = { true },
    private val log: (String) -> Unit = {},
) {

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workers: java.util.concurrent.ExecutorService? = null

    @Volatile
    private var running = false

    /**
     * 开始监听。
     *
     * 绑定 `0.0.0.0` 而不是 `127.0.0.1`：这样 `127.0.0.1` 和本机局域网 IP
     * **两个地址都能访问**（用户要求）。
     *
     * @throws IOException 端口被占用等（调用方要把这句话显示给用户，不能静默）
     */
    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port), 8)
        serverSocket = ss
        running = true
        workers = Executors.newFixedThreadPool(4)
        if (!authEnabled()) {
            // 开局就在日志里留一笔：日志是事后判断"当时到底有没有设防"的唯一依据
            log("警告：访问令牌已关闭，任何能连到该端口的设备都可以调用工具")
        }
        acceptThread = Thread({ acceptLoop(ss) }, "mcp-http-accept").apply {
            isDaemon = true
            start()
        }
        log("已监听 0.0.0.0:$port")
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { workers?.shutdownNow() }
        workers = null
        acceptThread?.interrupt()
        acceptThread = null
        log("已停止")
    }

    val isRunning: Boolean get() = running

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val socket = try {
                ss.accept()
            } catch (e: IOException) {
                // 关闭 serverSocket 会让 accept 抛异常，这是正常的退出路径
                if (running) log("accept 失败：${e.message}")
                break
            }
            try {
                workers?.execute { handleConnection(socket) }
            } catch (e: RejectedExecutionException) {
                runCatching { socket.close() }
            }
        }
    }

    private fun handleConnection(socket: Socket) {
        val startedAt = System.nanoTime()
        try {
            // 不允许客户端把连接挂着不动：4 个 worker 被占满就没人处理了
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            var request: HttpRequest? = null
            val response = try {
                val req = readHttpRequest(input)
                request = req
                route(req)
            } catch (e: HttpParseException) {
                log("请求格式不合法：${e.message}")
                simpleJson(400, """{"error":"请求格式不合法"}""")
            }

            // 访问日志：一次调用一行 —— 谁调的、调了什么、结果如何、多久。
            // 放在写完响应**之前**打：客户端拿到响应就断连时也不至于丢日志。
            // 只记方法和路径，不记头（Authorization 里是令牌）。
            val target = request?.let { "${it.method} ${it.path.substringBefore('?')}" }
                ?: "无法解析的请求"
            log(
                "$target → ${response.status}（${(System.nanoTime() - startedAt) / 1_000_000}ms）" +
                    "来自 ${socket.inetAddress?.hostAddress ?: "未知地址"}"
            )

            output.write(response.toBytes())
            output.flush()
        } catch (e: Exception) {
            // 连接被客户端断开是常态（比如客户端超时取消），不必大惊小怪
            log("连接处理结束：${e.message}")
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun route(req: HttpRequest): HttpResponse {
        val path = req.path.substringBefore('?')
        if (path != ENDPOINT) {
            return simpleJson(404, """{"error":"not found"}""")
        }

        // 防 DNS rebinding（MCP 规范明确要求校验 Origin）
        req.header("origin")?.let {
            log("拒绝带 Origin 的请求：$it")
            return simpleJson(403, """{"error":"不接受带 Origin 的跨源请求"}""")
        }

        when (req.method) {
            "GET" -> return HttpResponse(
                405,
                body = """{"error":"本服务不提供 SSE 流，请用 POST /mcp"}""",
                contentType = JSON_TYPE,
                headers = listOf("Allow" to "POST"),
            )
            // 无会话可终止，直接 200
            "DELETE" -> return HttpResponse(200, body = "{}", contentType = JSON_TYPE)
            "POST" -> Unit
            else -> return HttpResponse(
                405,
                body = """{"error":"只支持 POST"}""",
                contentType = JSON_TYPE,
                headers = listOf("Allow" to "POST"),
            )
        }

        // ---- 认证 ----
        // 用户关掉令牌开关（设置页有明确警示）时整段跳过
        if (authEnabled()) {
            val expected = tokenProvider()
            val given = bearerToken(req.header("authorization"))
            if (expected.isBlank() || given == null || !constantTimeEquals(given, expected)) {
                log("鉴权失败（缺令牌或令牌不符）")
                return HttpResponse(
                    401,
                    body = """{"error":"需要 Authorization: Bearer <令牌>"}""",
                    contentType = JSON_TYPE,
                    headers = listOf("WWW-Authenticate" to "Bearer"),
                )
            }
        }

        return dispatch(req)
    }

    /** 鉴权之后的处理：解析 JSON-RPC 并交给 [McpServer]。*/
    private fun dispatch(req: HttpRequest): HttpResponse {
        if (req.body.isBlank()) {
            return rpcErrorResponse(null, RpcError.INVALID_REQUEST, "请求体为空")
        }

        val rpc = parseRpcRequest(req.body)
            ?: return rpcErrorResponse(null, RpcError.PARSE_ERROR, "无法解析 JSON-RPC 请求")

        // 通知：按规范必须回 202 且没有 body
        if (rpc.isNotification) {
            log("收到通知 ${rpc.method}")
            return HttpResponse(202)
        }

        val response = runBlocking { serverProvider().handle(rpc) }
            ?: return HttpResponse(202)

        return HttpResponse(
            200,
            body = Json.encodeToString(JsonElement.serializer(), response),
            contentType = JSON_TYPE,
        )
    }

    private fun rpcErrorResponse(id: JsonElement?, code: Int, message: String): HttpResponse =
        HttpResponse(
            200,
            body = Json.encodeToString(
                JsonElement.serializer(),
                rpcError(id, code, message),
            ),
            contentType = JSON_TYPE,
        )

    private fun simpleJson(status: Int, body: String): HttpResponse =
        HttpResponse(status, body = body, contentType = JSON_TYPE)

    private fun bearerToken(headerValue: String?): String? {
        if (headerValue == null) return null
        val idx = headerValue.indexOf(' ')
        if (idx <= 0) return null
        if (!headerValue.substring(0, idx).equals("Bearer", ignoreCase = true)) return null
        return headerValue.substring(idx + 1).trim().ifEmpty { null }
    }

    /**
     * 定长比较，避免按字节提前返回带来的时序差异。
     *
     * 对一个本地端口来说这属于超出需要的谨慎，但成本只有一行。
     */
    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    companion object {
        const val ENDPOINT = "/mcp"
        const val JSON_TYPE = "application/json"
    }
}
