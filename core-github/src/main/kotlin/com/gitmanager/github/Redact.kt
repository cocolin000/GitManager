package com.gitmanager.github

/**
 * 敏感信息脱敏（对应规范 §1.1.1）。
 *
 * 为什么要做这件事：异常信息里经常带原始响应体或 URL，而它们可能包含
 * access_token、Authorization 头、query 里的 token。这些字符串最终会
 * 显示在界面上、写进崩溃日志、被用户导出反馈——等于把密钥公开发布。
 *
 * 规则：
 *  - token 形态的串（ghp_/gho_/github_pat_...）只留前 4 位
 *  - 长的不透明串（疑似 token）只留首尾各 3 位
 *  - 响应体只保留可读的错误字段，不留整段原始 JSON
 */
object Redact {

    /** token 前缀形态，命中即打码。*/
    private val TOKEN_PATTERN = Regex(
        "(gh[pousr]_[A-Za-z0-9_]{10,}|github_pat_[A-Za-z0-9_]{10,})"
    )

    /** JSON 里可能承载密钥的字段名。*/
    private val SENSITIVE_KEYS = Regex(
        "\"(access_token|refresh_token|token|client_secret|password|authorization)\"\\s*:\\s*\"([^\"]*)\"",
        RegexOption.IGNORE_CASE
    )

    /** Authorization: Bearer xxx 形式。*/
    private val BEARER = Regex(
        "(Bearer\\s+)([A-Za-z0-9_\\-\\.]{8,})",
        RegexOption.IGNORE_CASE
    )

    /**
     * 对外可见的原因：日志模块（app 层）必须用同一套规则脱敏。
     * 日志会把 URL、异常正文写进可导出的缓冲区，两处规则不一致
     * 就等于留了一条泄漏通道。
     */
    fun text(input: String?): String {
        if (input.isNullOrBlank()) return ""

        var s = input
        s = s.replace(SENSITIVE_KEYS) { m ->
            "\"${m.groupValues[1]}\":\"${maskValue(m.groupValues[2])}\""
        }
        s = s.replace(BEARER) { m ->
            "${m.groupValues[1]}${maskValue(m.groupValues[2])}"
        }
        s = s.replace(TOKEN_PATTERN) { m -> maskValue(m.value) }
        return s
    }

    /**
     * 从响应体里提取对人类有用的错误信息，丢弃其余内容。
     *
     * 直接 take(200) 整段 JSON 的问题是：成功的 OAuth 响应里
     * access_token 恰好在前 200 字符内。
     */
    fun errorSummary(body: String?, maxLen: Int = 160): String {
        if (body.isNullOrBlank()) return "（无响应体）"

        // 优先取已知错误字段
        val keys = listOf("error_description", "error", "message")
        for (k in keys) {
            val m = Regex("\"$k\"\\s*:\\s*\"([^\"]*)\"").find(body)
            if (m != null) {
                val v = text(m.groupValues[1])
                if (v.isNotBlank()) return v.take(maxLen)
            }
        }

        // 兜底：整体脱敏后截断
        return text(body).take(maxLen)
    }

    private fun maskValue(v: String): String = when {
        v.isBlank() -> v
        v.length <= 8 -> "*".repeat(v.length)
        else -> v.take(4) + "*".repeat((v.length - 7).coerceAtLeast(3)) + v.takeLast(3)
    }
}
