package com.gitmanager.mcp

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Issue 浏览（只读）。*/
fun registerIssueTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "list_issues",
            description = """
                列出仓库的 issue。
                默认不包含 Pull Request —— GitHub 的 issues 接口会同时返回 PR，
                这里已按规范过滤掉（那些 PR 要用另一个接口看）。
                注意：列表中**不包含正文**（GitHub 列表接口不返回 body），
                要看正文用 get_issue。
            """.trimIndent(),
            inputSchema = schema {
                string("owner", "仓库所有者", required = true)
                string("repo", "仓库名", required = true)
                string(
                    "state", "筛选状态",
                    enum = listOf("open", "closed", "all"),
                    default = "open"
                )
                integer("page", "页码，从 1 开始", minimum = 1, default = 1)
                integer(
                    "per_page", "每页条数，最大 100",
                    minimum = 1, maximum = 100, default = 30
                )
            },
            handler = { args ->
                val (owner, repo) = args.ownerRepo()
                val state = args.string("state", default = "open")!!
                val page = args.int("page", default = 1, minimum = 1)!!
                val perPage = args.int("per_page", default = 30, minimum = 1, maximum = 100)!!
                val list = env.issues.list(owner, repo, state, page, perPage)
                jsonResult(buildJsonObject {
                    put("page", page)
                    put("per_page", perPage)
                    // 注意：因为要在客户端过滤掉 PR，每页 30 条可能返回不足 30 条。
                    // 所以只有"返回条数 == per_page"时才敢说还有下一页。
                    put("has_more", list.size == perPage)
                    put("count", list.size)
                    put("items", buildJsonArray {
                        list.forEach { i ->
                            add(buildJsonObject {
                                put("number", i.number)
                                put("title", i.oneLineTitle)
                                put("state", i.state)
                                put("comments", i.commentCount)
                                i.user?.login?.let { put("author", it) }
                                i.createdAt?.let { put("created_at", it) }
                                i.updatedAt?.let { put("updated_at", it) }
                                if (i.labels.isNotEmpty()) {
                                    put("labels", buildJsonArray {
                                        i.labels.forEach { l -> add(JsonPrimitive(l.name)) }
                                    })
                                }
                                put("locked", i.locked)
                            })
                        }
                    })
                })
            },
        )
    )

    registry.register(
        Tool(
            name = "get_issue",
            description = """
                读取单个 issue 的详情，包含正文。
                number 是 issue 编号（不是数据库 id），就是地址栏 /issues/123 里的那个数字。
            """.trimIndent(),
            inputSchema = schema {
                string("owner", "仓库所有者", required = true)
                string("repo", "仓库名", required = true)
                integer("number", "issue 编号（如 123）", required = true, minimum = 1)
            },
            handler = { args ->
                val (owner, repo) = args.ownerRepo()
                val number = args.int("number", required = true, minimum = 1)!!
                val i = env.issues.get(owner, repo, number)
                jsonResult(buildJsonObject {
                    put("number", i.number)
                    put("title", i.title)
                    put("state", i.state)
                    put("body", truncate(i.body ?: "", ISSUE_BODY_LIMIT))
                    if ((i.body ?: "").length > ISSUE_BODY_LIMIT) put("truncated", true)
                    i.user?.login?.let { put("author", it) }
                    put("comments", i.commentCount)
                    i.createdAt?.let { put("created_at", it) }
                    i.updatedAt?.let { put("updated_at", it) }
                    if (i.labels.isNotEmpty()) {
                        put("labels", buildJsonArray {
                            i.labels.forEach { l -> add(JsonPrimitive(l.name)) }
                        })
                    }
                    put("locked", i.locked)
                })
            },
        )
    )
}

private const val ISSUE_BODY_LIMIT = 6000
