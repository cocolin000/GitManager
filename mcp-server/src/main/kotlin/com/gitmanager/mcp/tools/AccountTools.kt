package com.gitmanager.mcp

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 账号与额度。*/
fun registerAccountTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "get_current_user",
            description = """
                返回当前 GITHUB_TOKEN 所属的 GitHub 账号信息（登录名、显示名、仓库数）。
                也用于确认令牌是否有效：如果令牌失效会返回明确的错误。
            """.trimIndent(),
            inputSchema = emptySchema(),
            handler = {
                val u = env.github.getCurrentUser()
                jsonResult(buildJsonObject {
                    put("login", u.login)
                    u.name?.let { put("name", it) }
                    u.email?.let { put("email", it) }
                    put("public_repos", u.publicRepos)
                    u.totalPrivateRepos?.let { put("private_repos", it) }
                })
            },
        )
    )

    registry.register(
        Tool(
            name = "get_rate_limit",
            description = """
                返回 GitHub API 剩余额度。
                注意有**两个独立的额度池**：core（所有常规接口）和 search（搜索接口，
                只有每分钟 30 次，与 core 互不影响）。搜索报错时先看 search 这一项。
            """.trimIndent(),
            inputSchema = emptySchema(),
            handler = {
                val d = env.github.rateLimitDetail()
                jsonResult(buildJsonObject {
                    put("core", buildJsonObject {
                        put("limit", d.core.limit)
                        put("remaining", d.core.remaining)
                        put("resets_at", isoTime(d.core.reset))
                    })
                    put("search", buildJsonObject {
                        put("limit", d.search.limit)
                        put("remaining", d.search.remaining)
                        put("resets_at", isoTime(d.search.reset))
                    })
                })
            },
        )
    )
}

/** Unix 秒 → ISO-8601（UTC）。0 表示服务端没给。*/
private fun isoTime(unixSeconds: Long): String? {
    if (unixSeconds <= 0L) return null
    return java.time.Instant.ofEpochSecond(unixSeconds).toString()
}
