package com.gitmanager.mcp

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Release 浏览（只读）。*/
fun registerReleaseTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "list_releases",
            description = """
                列出仓库的发行版（Release），最新的在前，含发布说明与资产列表。
                从未发过版的仓库返回空列表（这不是错误）。
                draft=true 的是草稿（未发布，只有协作者可见）。
            """.trimIndent(),
            inputSchema = schema {
                string("owner", "仓库所有者", required = true)
                string("repo", "仓库名", required = true)
                integer(
                    "per_page", "最多返回多少条（GitHub 上限 100）",
                    minimum = 1, maximum = 100, default = 30
                )
            },
            handler = { args ->
                val (owner, repo) = args.ownerRepo()
                val perPage = args.int("per_page", default = 30, minimum = 1, maximum = 100)!!
                // releases() 在 404（从未发版）时返回 null
                val list = env.detail.releases(owner, repo, perPage).orEmpty()
                jsonResult(buildJsonObject {
                    put("count", list.size)
                    put("items", buildJsonArray {
                        list.forEach { r ->
                            add(buildJsonObject {
                                put("tag_name", r.tagName)
                                put("name", r.displayName)
                                put("draft", r.draft)
                                put("prerelease", r.prerelease)
                                r.publishedAt?.let { put("published_at", it) }
                                r.author?.login?.let { put("author", it) }
                                put("body", truncate(r.body ?: "", RELEASE_BODY_LIMIT))
                                if ((r.body ?: "").length > RELEASE_BODY_LIMIT) put("truncated", true)
                                put("assets", buildJsonArray {
                                    r.assets.forEach { a ->
                                        add(buildJsonObject {
                                            put("name", a.name)
                                            put("size", a.size)
                                            put("downloads", a.downloadCount)
                                            a.downloadUrl?.let { put("download_url", it) }
                                        })
                                    }
                                })
                            })
                        }
                    })
                })
            },
        )
    )
}

private const val RELEASE_BODY_LIMIT = 4000
