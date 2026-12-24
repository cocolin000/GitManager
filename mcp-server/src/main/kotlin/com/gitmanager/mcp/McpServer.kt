package com.gitmanager.mcp

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * MCP 协议分发。
 *
 * 只实现 tools 能力需要的四个方法：
 *  `initialize` / `notifications/initialized` / `tools/list` / `tools/call`（外加 `ping`）
 *
 * 没有实现 resources、prompts、sampling —— 这个服务端只提供工具，
 * 声明没实现的能力会让客户端去调然后失败。
 */
class McpServer(
    private val registry: ToolRegistry,
    private val serverName: String = "gitmanager-mcp",
    private val serverVersion: String = "1.0.0",
    private val instructions: String? = null,
    /** 日志钩子：**必须写 stderr**，stdout 只能有协议消息。*/
    private val log: (String) -> Unit = {},
    /**
     * 异常 → 面向用户的文案。
     *
     * 默认文案里有一句「请检查 GITHUB_TOKEN 环境变量」——
     * 那是桌面 jar 的场景。App 内的 MCP 服务用的是登录令牌，
     * 这句话是错的，所以要能替换。
     */
    private val errorMapper: (Throwable) -> String = ::humanizeError,
) {

    /**
     * 处理一条入站消息。
     *
     * @return 要写回客户端的响应；**通知返回 null**（不能回任何东西）
     */
    suspend fun handle(req: RpcRequest): JsonObject? {
        // 通知：不响应。客户端发完 notifications/initialized 就等响应的话
        // 会当成协议错误。
        if (req.isNotification) {
            log("收到通知 ${req.method}")
            return null
        }

        return when (req.method) {
            "initialize" -> {
                val result = initializeResult(req.params)
                // 客户端是谁、协商到哪个协议版本 —— 排"连上了但用不了"时第一个要看的
                log(
                    "initialize：客户端 ${clientLabel(req.params)}，" +
                        "协议 ${result["protocolVersion"]?.let { (it as? JsonPrimitive)?.content }}"
                )
                rpcResult(req.id, result)
            }
            "ping" -> rpcResult(req.id, buildJsonObject { })
            "tools/list" -> {
                // 只有 tools/list 没有 tools/call 的会话（客户端探测、只读客户端）
                // 也要留痕，否则日志里完全看不到它来过
                val list = registry.toListResult()
                log("tools/list：返回 ${registry.all().size} 个工具")
                rpcResult(req.id, list)
            }
            "tools/call" -> handleToolCall(req)
            else -> {
                log("未实现的方法：${req.method}")
                rpcError(
                    req.id, RpcError.METHOD_NOT_FOUND,
                    "未实现的方法：${req.method}"
                )
            }
        }
    }

    /**
     * 协议版本协商。
     *
     * 规范要求：支持客户端请求的版本就原样返回；不支持则返回
     * 一个**自己支持**的版本，由客户端决定是否继续。
     *
     * 这里报的版本是真实实现的基线（tools 能力自 2024-11 起就没变过），
     * 不假装支持更新的版本 —— 假装会让客户端用上新特性而服务端跟不上。
     */
    private fun initializeResult(params: JsonObject?): JsonObject {
        val requested = (params?.get("protocolVersion") as? JsonPrimitive)?.content
        val negotiated = when {
            requested == null -> DEFAULT_PROTOCOL_VERSION
            requested in SUPPORTED_PROTOCOL_VERSIONS -> requested
            else -> DEFAULT_PROTOCOL_VERSION
        }
        return buildJsonObject {
            put("protocolVersion", negotiated)
            put("capabilities", buildJsonObject {
                put("tools", buildJsonObject { })
            })
            put("serverInfo", buildJsonObject {
                put("name", serverName)
                put("version", serverVersion)
            })
            instructions?.let { put("instructions", it) }
        }
    }

    private suspend fun handleToolCall(req: RpcRequest): JsonObject {
        val params = req.params
        val name = (params?.get("name") as? JsonPrimitive)?.content
        if (name == null) {
            // 缺 name 是**协议层**错误：连要调哪个工具都不知道，模型没法自查
            log("tools/call 缺少 name 参数")
            return rpcError(req.id, RpcError.INVALID_PARAMS, "tools/call 缺少 name 参数")
        }

        val tool = registry.find(name)
        if (tool == null) {
            // 规范建议工具不存在时回 JSON-RPC 错误而不是工具结果
            // 记下来：多半是客户端拿的是旧工具表（比如写开关刚被关掉），
            // 日志里能看到它到底想调什么
            log("tools/call 未知工具：$name")
            return rpcError(
                req.id, RpcError.INVALID_PARAMS,
                "不存在的工具：$name。可用工具：${registry.all().joinToString(", ") { it.name }}"
            )
        }

        val argsObj = params["arguments"] as? JsonObject ?: buildJsonObject { }
        val startedAt = System.nanoTime()

        val result: JsonObject = try {
            // 先按发给模型的那份 schema 校验，schema 与校验永远一致
            validateAgainstSchema(tool.inputSchema, argsObj)
            val args = Args(argsObj)
            val text = tool.handler(args)
            // **成功路径也要留痕**：以前只记失败，事后想知道
            // "AI 到底调了什么、传了什么参数"是查不到的。
            // 参数一起记（不含令牌），出问题时才追得回来龙去脉。
            log("工具 $name 成功（${elapsedMs(startedAt)}ms）：${argSummary(argsObj)} → ${text.length} 字符")
            toolTextResult(text)
        } catch (e: ToolException) {
            // 参数/业务错误 → isError 结果，模型能读懂并改正
            // 不写"参数错误"：ToolException 里也有业务性拒绝（比如仓库被占用、
            // 危险操作需验证），一律叫参数错误会把人往错误的方向带
            log("工具 $name 失败（${elapsedMs(startedAt)}ms）：${e.message}")
            toolTextResult(e.message ?: "参数错误", isError = true)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("工具 $name 内部异常（${elapsedMs(startedAt)}ms）：${e.message}")
            toolTextResult(errorMapper(e), isError = true)
        }

        return rpcResult(req.id, result)
    }

    companion object {
        /** 主版本：tools 能力与 wire format 以此为准。*/
        const val DEFAULT_PROTOCOL_VERSION = "2025-06-18"

        /** 明确支持的版本。客户端请求其中任意一个，都原样回声。*/
        val SUPPORTED_PROTOCOL_VERSIONS = listOf(
            "2025-06-18",
            "2025-03-26",
            "2024-11-05",
        )
    }
}

/** 一次工具调用的耗时（毫秒）。网络类工具（clone/push/上传）看这个最直接。*/
private fun elapsedMs(startedAt: Long): Long = (System.nanoTime() - startedAt) / 1_000_000

/**
 * 客户端自报的身份（initialize 的 clientInfo）。
 *
 * 客户端可以不填，所以「未知客户端」是正常情况，不是错误。
 */
private fun clientLabel(params: JsonObject?): String {
    val info = params?.get("clientInfo") as? JsonObject ?: return "未知客户端"
    val name = (info["name"] as? JsonPrimitive)?.content ?: "未知客户端"
    val version = (info["version"] as? JsonPrimitive)?.content
    return if (version.isNullOrBlank()) name else "$name $version"
}

/**
 * 入参的紧凑摘要（审计日志用）。
 *
 * 截断到 200 字符：参数可能是一整篇 issue 正文，全量写进日志会把
 * 「运行日志」页刷爆，也会让日志文件涨得很快。
 */
internal fun argSummary(args: JsonObject): String {
    val s = args.toString()
    return if (s.length <= 200) s else s.take(199) + "…"
}

/**
 * 把异常翻译成模型能用的文案。
 *
 * 绝不能吐栈追踪：模型看不懂，而且会把上下文塞满。
 * 也不能把原始响应体带出来 —— 里面可能有令牌片段（见 Redact）。
 */
internal fun humanizeError(e: Throwable): String = when (e) {
    is com.gitmanager.github.AuthError.BadCredentials ->
        "GitHub 凭据无效或已过期。请检查 GITHUB_TOKEN 环境变量。"

    is com.gitmanager.github.AuthError.RateLimited ->
        "GitHub API 限额已用尽，请稍后再试。"

    is com.gitmanager.github.AuthError.InsufficientScope ->
        e.message ?: "当前令牌缺少访问该资源的权限。"

    is com.gitmanager.github.AuthError.Network ->
        "网络错误：${e.message}"

    else -> e.message?.takeIf { it.isNotBlank() } ?: "执行失败（${e.javaClass.simpleName}）"
}
