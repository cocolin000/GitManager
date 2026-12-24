package com.gitmanager.mcp

import com.gitmanager.github.Repo
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 仓库列表类工具。
 *
 * 输出只挑模型真正会用到的字段：GitHub 的仓库对象有 100+ 个字段
 * （permissions、license、urls、各种 _url……），全塞进去除了烧 token
 * 没有任何好处。
 */
fun registerRepoTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "list_repos",
            description = """
                列出当前账号可访问的仓库（含私有、协作、组织仓库），按最近更新排序。
                用于回答"我有哪些仓库""最近在做什么"之类的问题。
                返回精简字段：full_name / private / description / language /
                stars / open_issues / default_branch / updated_at。
            """.trimIndent(),
            inputSchema = schema {
                integer(
                    "page", "页码，从 1 开始", minimum = 1, default = 1
                )
                integer(
                    "per_page", "每页条数，最大 100", minimum = 1, maximum = 100, default = 30
                )
                string(
                    "sort", "排序字段",
                    enum = listOf("updated", "pushed", "created", "full_name"),
                    default = "updated"
                )
                string(
                    "affiliation", "仓库归属过滤",
                    enum = listOf("owner", "collaborator", "organization_member",
                        "owner,collaborator", "owner,organization_member",
                        "owner,collaborator,organization_member"),
                    default = "owner,collaborator,organization_member"
                )
            },
            handler = { args ->
                val page = args.int("page", default = 1, minimum = 1)!!
                val perPage = args.int("per_page", default = 30, minimum = 1, maximum = 100)!!
                val sort = args.string("sort", default = "updated")!!
                val affiliation = args.string(
                    "affiliation", default = "owner,collaborator,organization_member"
                )!!
                val repos = env.github.listMyRepos(
                    page = page, perPage = perPage, sort = sort, affiliation = affiliation
                )
                reposResult(repos, page, perPage)
            },
        )
    )

    registry.register(
        Tool(
            name = "search_repos",
            description = """
                在当前账号范围内搜索仓库（服务端会在查询后自动加上 user:@me 限定）。
                支持 GitHub 搜索语法，例如 "language:kotlin"、"stars:>10"、"push:>2024-01-01"。
                注意：搜索有**独立的额度池**（每分钟 30 次），与普通接口不同；
                额度用尽时返回的是限额错误而不是网络错误。
            """.trimIndent(),
            inputSchema = schema {
                string("query", "搜索关键字（可用 GitHub 搜索语法）", required = true)
                integer("page", "页码，从 1 开始", minimum = 1, default = 1)
                integer("per_page", "每页条数，最大 100", minimum = 1, maximum = 100, default = 30)
            },
            handler = { args ->
                val query = args.string("query", required = true)!!
                val page = args.int("page", default = 1, minimum = 1)!!
                val perPage = args.int("per_page", default = 30, minimum = 1, maximum = 100)!!
                val repos = env.github.searchRepos(query, page, perPage)
                reposResult(repos, page, perPage)
            },
        )
    )

    registry.register(
        Tool(
            name = "list_starred",
            description = "列出当前账号点过星星的仓库，按最近更新排序。",
            inputSchema = schema {
                integer("page", "页码，从 1 开始", minimum = 1, default = 1)
                integer("per_page", "每页条数，最大 100", minimum = 1, maximum = 100, default = 30)
            },
            handler = { args ->
                val page = args.int("page", default = 1, minimum = 1)!!
                val perPage = args.int("per_page", default = 30, minimum = 1, maximum = 100)!!
                reposResult(env.github.listStarred(page, perPage), page, perPage)
            },
        )
    )
}

/**
 * 仓库列表的统一输出。
 *
 * 带上 page/per_page：模型据此知道要不要翻下一页，
 * 否则它看到 30 条会以为这就是全部。
 */
private fun reposResult(repos: List<Repo>, page: Int, perPage: Int): String =
    jsonResult(buildJsonObject {
        put("page", page)
        put("per_page", perPage)
        // 返回条数 == per_page 说明还有下一页；少于则到底了
        put("has_more", repos.size == perPage)
        put("count", repos.size)
        put("items", buildJsonArray {
            repos.forEach { add(repoJson(it)) }
        })
    })

internal fun repoJson(r: Repo): JsonObject = buildJsonObject {
    put("full_name", r.fullName)
    put("private", r.private)
    r.description?.takeIf { it.isNotBlank() }?.let { put("description", it) }
    r.language?.takeIf { it.isNotBlank() }?.let { put("language", it) }
    put("stars", r.stars)
    put("forks", r.forks)
    put("open_issues", r.openIssues)
    put("default_branch", r.defaultBranch)
    r.updatedAt?.let { put("updated_at", it) }
    r.pushedAt?.let { put("pushed_at", it) }
    put("fork", r.fork)
}
