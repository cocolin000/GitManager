package com.gitmanager.mcp

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 一个 MCP 工具。
 *
 * @param name 必须匹配 `^[a-zA-Z0-9_-]{1,64}$`（MCP 规范要求）
 * @param inputSchema JSON Schema，给模型看
 * @param handler 返回**文本**内容（会被包成 content[].text）
 */
data class Tool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val handler: suspend (Args) -> String,
    /**
     * 是否只读。
     *
     * 必须如实标注：客户端（和模型）靠这个决定要不要弹确认。
     * 写工具标成只读 = 让用户以为"只是看看"，实际改了数据。
     */
    val readOnly: Boolean = true,
    /**
     * 是否可能造成不可恢复的破坏。
     *
     * 目前只有 git_push（force=true 会覆盖远端历史）标了 true。
     * 更细的力度做不到 —— annotations 是按**工具**给的，不是按参数，
     * 所以只能诚实地把「这个工具可能会破坏」标出来。
     */
    val destructive: Boolean = false,
)

/**
 * 工具注册表。
 *
 * 只保留"注册"和"查找"，不做分发 —— 分发在 [McpServer]，
 * 这样注册表能脱离协议单独测。
 */
class ToolRegistry {

    private val tools = LinkedHashMap<String, Tool>()

    fun register(tool: Tool) {
        require(TOOL_NAME.matches(tool.name)) {
            "工具名不符合 MCP 规范（需匹配 ${TOOL_NAME.pattern}）：${tool.name}"
        }
        require(!tools.containsKey(tool.name)) { "工具名重复：${tool.name}" }
        tools[tool.name] = tool
    }

    /** 按注册顺序返回。tools/list 直接用它。*/
    fun all(): List<Tool> = tools.values.toList()

    fun find(name: String): Tool? = tools[name]

    /**
     * tools/list 的响应体。
     *
     * `annotations.readOnlyHint` 按工具自己的 [Tool.readOnly] 填：
     * 明确告知客户端哪些可以让模型放心调用（只读），哪些要弹确认。
     *
     * `destructiveHint` 按工具的 [Tool.destructive] 填。
     */
    fun toListResult(): JsonObject = buildJsonObject {
        put("tools", buildJsonArray {
            all().forEach { t ->
                add(buildJsonObject {
                    put("name", t.name)
                    put("description", t.description)
                    put("inputSchema", t.inputSchema)
                    put("annotations", buildJsonObject {
                        put("readOnlyHint", t.readOnly)
                        put("destructiveHint", t.destructive)
                        put("idempotentHint", t.readOnly)
                    })
                })
            }
        })
    }

    companion object {
        val TOOL_NAME = Regex("^[a-zA-Z0-9_-]{1,64}$")
    }
}

/** tools/call 的响应体：把文本结果包成 MCP 的 content 数组。*/
fun toolTextResult(text: String, isError: Boolean = false): JsonObject = buildJsonObject {
    put("content", buildJsonArray {
        add(buildJsonObject {
            put("type", "text")
            put("text", text)
        })
    })
    put("isError", isError)
}

/** 把任意 JsonElement 序列化成工具结果文本。*/
fun jsonResult(el: JsonElement): String = el.toPrettyJson()
