package com.gitmanager.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 生成 MCP 客户端可直接粘贴的配置片段。
 *
 * # 为什么要整段复制
 *
 * 手动配一个 Streamable HTTP 的 MCP 客户端要填三样：URL、认证头、
 * 传输类型。逐个复制粘贴容易漏（最常见是忘了 Authorization 头，
 * 然后客户端报 401，用户还以为服务没起来）。
 *
 * 一次复制整段 JSON，粘进客户端的 mcpServers 里即可。
 *
 * 用序列化器拼而不是字符串模板：令牌是随机 hex 不假，但 URL 里的端口、
 * 名称都可能变化，手拼迟早出转义问题。
 */
object McpClientConfig {

    /** 默认的服务器条目名（客户端里显示的名字）。*/
    const val DEFAULT_NAME = "gitmanager"

    /**
     * @param token null/空 = 服务端不校验令牌，这段配置里**不能**带
     *   Authorization 头（多带一个头对有的客户端反而是配置错误）。
     */
    fun json(url: String, token: String?, name: String = DEFAULT_NAME): String {
        val config = buildJsonObject {
            put("mcpServers", buildJsonObject {
                put(name, buildJsonObject {
                    put("type", "http")
                    put("url", url)
                    if (!token.isNullOrBlank()) {
                        put("headers", buildJsonObject {
                            put("Authorization", "Bearer $token")
                        })
                    }
                })
            })
        }
        return pretty.encodeToString(
            kotlinx.serialization.json.JsonObject.serializer(),
            config,
        )
    }

    private val pretty = Json { prettyPrint = true }
}
