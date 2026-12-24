package com.gitmanager.mcp

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** GitHub Pages 状态（只读）。*/
fun registerPagesTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "get_pages_status",
            description = """
                查询仓库是否启用了 GitHub Pages，以及构建状态。
                注意：从未启用 Pages 的仓库返回 deployed=false —— 这是**正常状态**，
                不是错误。
                还会给出最近一次构建的状态，用来判断"启用后到底好没好"。
                提示：Pages 站点即使来自私有仓库也是公开可访问的；
                而免费账号无法为**私有仓库**启用 Pages。
            """.trimIndent(),
            inputSchema = schema {
                string("owner", "仓库所有者", required = true)
                string("repo", "仓库名", required = true)
            },
            handler = { args ->
                val (owner, repo) = args.ownerRepo()
                val site = env.pages.get(owner, repo)

                if (site == null) {
                    jsonResult(buildJsonObject {
                        put("deployed", false)
                        put("message", "该仓库尚未启用 GitHub Pages")
                        put("can_deploy_hint", "私有仓库在免费账号下无法启用 Pages；公开仓库可以。")
                    })
                } else {
                    val build = env.pages.latestBuild(owner, repo)
                    jsonResult(buildJsonObject {
                        put("deployed", true)
                        put("html_url", site.htmlUrl)
                        put("status", site.status)
                        put("status_text", site.statusText)
                        put("build_type", site.buildType)
                        site.cname?.let { put("cname", it) }
                        put("https_enforced", site.httpsEnforced)
                        put("public", site.public)
                        put("is_building", site.isBuilding)
                        put("is_errored", site.isErrored)
                        site.source?.let { s ->
                            put("source", buildJsonObject {
                                put("branch", s.branch)
                                put("path", s.path)
                            })
                        }
                        build?.let { b ->
                            put("latest_build", buildJsonObject {
                                put("status", b.status)
                                put("status_text", b.statusText)
                                put("duration_seconds", b.duration)
                                b.error?.message?.let { put("error", it) }
                            })
                        }
                    })
                }
            },
        )
    )
}
