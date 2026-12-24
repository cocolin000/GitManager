package com.gitmanager.mcp

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * JSON-RPC 2.0 的最小实现。
 *
 * # 为什么手写而不用官方 Kotlin SDK
 *
 * 官方 `io.modelcontextprotocol:kotlin-sdk` 要求 Kotlin 2.2+ 的 stdlib，
 * 而本项目固定在 Kotlin 1.9.22（还牵着 AGP 8.2 + Compose 1.5.10）。
 * 为一个协议层去升级整条工具链，风险和收益完全不成比例。
 *
 * 而这里需要的东西极少：MCP 的 tools 能力只用到
 * `initialize` / `tools/list` / `tools/call` / `ping` 四个方法，
 * 全是标准的 JSON-RPC 2.0 请求-响应。
 *
 * # 一个容易忽略的规范要求
 *
 * 通知（notification）**没有 `id`**，也**不能有任何响应**。
 * 客户端发 `notifications/initialized` 后如果收到一条回复，
 * 会当成协议错误。
 */
object RpcError {
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603
}

/**
 * 一条已解析的入站消息。
 *
 * @param id 为 null 表示这是**通知**（不需要响应）
 */
data class RpcRequest(
    val id: JsonElement?,
    val method: String,
    val params: JsonObject?,
) {
    val isNotification: Boolean get() = id == null
}

/**
 * 解析一条入站 JSON。
 *
 * @return 解析失败时返回 null（调用方按 -32700 Parse error 处理）
 */
fun parseRpcRequest(raw: String): RpcRequest? {
    val obj = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(raw) as? JsonObject
    }.getOrNull() ?: return null

    val method = (obj["method"] as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
        ?: return null

    // id 可以是数字或字符串；缺失/为 null 表示通知。
    // 注意 JsonNull 与"键不存在"要区分：`"id": null` 在 JSON-RPC 里
    // 被视为通知（规范禁止用它做请求 id）。
    val idEl = obj["id"]
    val id = if (idEl == null || idEl is JsonNull) null else idEl

    val params = obj["params"] as? JsonObject

    return RpcRequest(id = id, method = method, params = params)
}

/** 成功响应。*/
fun rpcResult(id: JsonElement?, result: JsonElement): JsonObject = buildJsonObject {
    put("jsonrpc", "2.0")
    put("id", id ?: JsonNull)
    put("result", result)
}

/** 错误响应。*/
fun rpcError(id: JsonElement?, code: Int, message: String): JsonObject = buildJsonObject {
    put("jsonrpc", "2.0")
    put("id", id ?: JsonNull)
    put("error", buildJsonObject {
        put("code", code)
        put("message", message)
    })
}
