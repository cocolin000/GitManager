package com.gitmanager.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 工具入参的 JSON Schema 构建器。
 *
 * 手写而不是从反射生成：MCP 的 schema 是给**模型**看的，
 * 描述文字的质量直接决定模型调得对不对。自动生成的描述
 * （"the owner parameter"）等于没有描述。
 */
class SchemaBuilder {
    private val props = mutableListOf<Pair<String, JsonObject>>()
    private val required = mutableListOf<String>()

    private fun add(name: String, schema: JsonObject, isRequired: Boolean) {
        props += name to schema
        if (isRequired) required += name
    }

    /**
     * 字符串参数。
     *
     * @param enum 限定取值。模型对枚举很敏感，写了就会照这个来；
     *   不写则可能传 `all-files` 这种自造值。
     */
    fun string(
        name: String,
        description: String,
        required: Boolean = false,
        enum: List<String>? = null,
        default: String? = null,
    ) = add(
        name,
        buildJsonObject {
            put("type", "string")
            put("description", description)
            if (enum != null) put("enum", buildJsonArray { enum.forEach { add(JsonPrimitive(it)) } })
            if (default != null) put("default", default)
        },
        required,
    )

    /** 整数参数。min/max 既写进 schema，也在 Args 里实际校验。*/
    fun integer(
        name: String,
        description: String,
        required: Boolean = false,
        minimum: Int? = null,
        maximum: Int? = null,
        default: Int? = null,
    ) = add(
        name,
        buildJsonObject {
            put("type", "integer")
            put("description", description)
            if (minimum != null) put("minimum", minimum)
            if (maximum != null) put("maximum", maximum)
            if (default != null) put("default", default)
        },
        required,
    )

    /** 布尔参数。*/
    fun boolean(
        name: String,
        description: String,
        required: Boolean = false,
        default: Boolean? = null,
    ) = add(
        name,
        buildJsonObject {
            put("type", "boolean")
            put("description", description)
            if (default != null) put("default", default)
        },
        required,
    )

    /** 字符串数组参数。*/
    fun array(
        name: String,
        description: String,
        required: Boolean = false,
    ) = add(
        name,
        buildJsonObject {
            put("type", "array")
            put("description", description)
            put("items", buildJsonObject { put("type", "string") })
        },
        required,
    )

    fun build(): JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject { props.forEach { (k, v) -> put(k, v) } },
        )
        if (required.isNotEmpty()) {
            put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
        }
        // 多传参数一律拒绝：模型偶尔会臆造字段名，静默忽略会让它以为
        // 参数生效了，实际没有 —— 报错能逼它自查
        put("additionalProperties", false)
    }
}

fun schema(block: SchemaBuilder.() -> Unit): JsonObject =
    SchemaBuilder().apply(block).build()

/** 无参数工具的 schema。*/
fun emptySchema(): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", buildJsonObject { })
    put("additionalProperties", false)
}

private val prettyJson = Json { prettyPrint = true }

/**
 * 序列化成可读 JSON。
 *
 * 用 pretty 而不是紧凑：工具结果是给模型读的，
 * 缩进能让它更容易理解结构（尤其嵌套的仓库/分支/提交）。
 */
fun JsonElement.toPrettyJson(): String =
    prettyJson.encodeToString(JsonElement.serializer(), this)
