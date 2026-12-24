package com.gitmanager.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 工具调用出错。
 *
 * 抛它 = "这次的参数或请求有问题"，McpServer 会把它转成
 * `isError: true` 的**工具结果**（而不是 JSON-RPC 协议错误）：
 * 模型能看到这段话并自己改正后重试。
 *
 * 如果返回协议错误（-32602），多数客户端只会把它当传输层异常抛掉，
 * 模型拿不到可读的纠错信息。
 */
class ToolException(message: String) : Exception(message)

/** 工具入参读取器：统一做类型/范围校验，错误信息写成模型能看懂的话。*/
class Args(private val json: JsonObject) {

    private fun raw(name: String): JsonPrimitive? =
        json[name] as? JsonPrimitive

    fun string(name: String, required: Boolean = false, default: String? = null): String? {
        val p = raw(name)
        if (p == null) {
            if (required) throw ToolException("缺少必填参数 $name")
            return default
        }
        val v = p.content
        // 空串按"没传"处理：模型经常把可选字段填成 ""
        if (v.isBlank()) {
            if (required) throw ToolException("参数 $name 不能为空")
            return default
        }
        return v
    }

    fun int(
        name: String,
        required: Boolean = false,
        default: Int? = null,
        minimum: Int? = null,
        maximum: Int? = null,
    ): Int? {
        val p = raw(name)
        if (p == null) {
            if (required) throw ToolException("缺少必填参数 $name")
            return default
        }
        val v = p.intOrNull ?: throw ToolException(
            "参数 $name 必须是整数，收到的是 \"${p.content}\""
        )
        if (minimum != null && v < minimum) {
            throw ToolException("参数 $name 不能小于 $minimum（收到 $v）")
        }
        if (maximum != null && v > maximum) {
            throw ToolException("参数 $name 不能大于 $maximum（收到 $v）")
        }
        return v
    }

    fun boolean(name: String, default: Boolean = false): Boolean {
        val p = raw(name) ?: return default
        return p.booleanOrNull ?: default
    }

    /**
     * 可选字符串，**空串算"传了"**。
     *
     * [string] 把空串当"没传"，那对"清空正文"这种语义就是错的：
     * body="" 的意思是"把正文清空"，而不是"不改正文"。
     */
    fun stringAllowBlank(name: String): String? {
        val p = raw(name) ?: return null
        if (p is JsonNull) return null
        return p.content
    }

    /** 可选布尔：区分"没传"和"传了 false"。*/
    fun booleanOrNull(name: String): Boolean? {
        val p = raw(name) ?: return null
        if (p is JsonNull) return null
        return p.booleanOrNull
    }

    /**
     * 字符串数组参数（如 stage 的文件列表）。
     *
     * 单个字符串也接受（当成只有一项）：模型经常把 `["a.txt"]` 写成 `"a.txt"`，
     * 直接拒绝会让它反复试错，而这两种写法的意思是一样的。
     */
    fun stringList(name: String, required: Boolean = false): List<String>? {
        val el = json[name] ?: run {
            if (required) throw ToolException("缺少必填参数 $name")
            return null
        }
        val list: List<String> = when (el) {
            is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            is JsonPrimitive -> if (el.isString) listOf(el.content) else emptyList()
            else -> throw ToolException("参数 $name 必须是字符串数组")
        }
        val clean = list.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) {
            if (required) throw ToolException("参数 $name 不能为空")
            return null
        }
        return clean
    }

    /** 原始入参对象，用于 checkUnknownArgs。*/
    fun rawObject(): JsonObject = json

    /** owner/repo 成对读取：几乎所有 GitHub 接口都要这两个。*/
    fun ownerRepo(): Pair<String, String> {
        val owner = string("owner", required = true)!!
        val repo = string("repo", required = true)!!
        return owner to repo
    }
}

/**
 * 按 published inputSchema 校验入参：多传的键一律拒绝。
 *
 * 放在协议层统一做（而不是每个工具自己检查）有两个好处：
 *  1. 不可能和 schema 不一致 —— 校验的就是发给模型的那份
 *  2. 模型臆造字段名（很常见）时能立刻报错指出来，
 *     而不是静默忽略、让它以为参数生效了
 */
fun validateAgainstSchema(schema: JsonObject, args: JsonObject) {
    val props = schema["properties"] as? JsonObject ?: return
    val allowed = props.keys
    val unknown = args.keys - allowed
    if (unknown.isNotEmpty()) {
        throw ToolException(
            "不认识的参数：${unknown.joinToString(", ")}。" +
                if (allowed.isEmpty()) "本工具不接受任何参数。"
                else "可用参数：${allowed.joinToString(", ")}"
        )
    }
}
