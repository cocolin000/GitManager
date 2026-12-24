package com.gitmanager.mcp

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 仓库内容浏览：分支、提交、文件、README。*/
fun registerRepoContentTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "list_branches",
            description = """
                列出仓库的分支，含每个分支最新的 commit sha 以及是否受保护。
                用于确定该读哪个分支的内容。
            """.trimIndent(),
            inputSchema = schema {
                string("owner", "仓库所有者（用户或组织）", required = true)
                string("repo", "仓库名", required = true)
                integer("page", "页码，从 1 开始", minimum = 1, default = 1)
                integer("per_page", "每页条数，最大 100", minimum = 1, maximum = 100, default = 30)
            },
            handler = { args ->
                val (owner, repo) = args.ownerRepo()
                val page = args.int("page", default = 1, minimum = 1)!!
                val perPage = args.int("per_page", default = 30, minimum = 1, maximum = 100)!!
                val list = env.detail.branches(owner, repo, page, perPage)
                jsonResult(buildJsonObject {
                    put("page", page)
                    put("per_page", perPage)
                    put("has_more", list.size == perPage)
                    put("count", list.size)
                    put("items", buildJsonArray {
                        list.forEach { b ->
                            add(buildJsonObject {
                                put("name", b.name)
                                put("protected", b.protected)
                                b.commit?.sha?.let { put("latest_commit", it) }
                            })
                        }
                    })
                })
            },
        )
    )

    registry.register(
        Tool(
            name = "list_commits",
            description = """
                列出提交记录（默认最新在前）。可指定分支，不指定则用默认分支。
                返回 sha / 首行消息 / 作者 / 时间 / html_url。
                注意：这里**不返回改动文件列表**（GitHub 列表接口不给），
                要看某次提交改了什么需要另一个接口。
            """.trimIndent(),
            inputSchema = schema {
                string("owner", "仓库所有者", required = true)
                string("repo", "仓库名", required = true)
                string("branch", "分支名或 commit sha；留空则用仓库的默认分支")
                integer("page", "页码，从 1 开始", minimum = 1, default = 1)
                integer("per_page", "每页条数，最大 100", minimum = 1, maximum = 100, default = 30)
            },
            handler = { args ->
                val (owner, repo) = args.ownerRepo()
                val branch = args.string("branch")
                val page = args.int("page", default = 1, minimum = 1)!!
                val perPage = args.int("per_page", default = 30, minimum = 1, maximum = 100)!!
                val list = env.detail.commits(owner, repo, branch, page, perPage)
                jsonResult(buildJsonObject {
                    put("page", page)
                    put("per_page", perPage)
                    put("has_more", list.size == perPage)
                    put("count", list.size)
                    put("items", buildJsonArray {
                        list.forEach { c ->
                            add(buildJsonObject {
                                put("sha", c.sha)
                                put("message", c.summary)
                                put("author", c.authorName)
                                c.commit?.author?.date?.let { put("date", it) }
                                c.htmlUrl?.let { put("html_url", it) }
                            })
                        }
                    })
                })
            },
        )
    )

    registry.register(
        Tool(
            name = "get_readme",
            description = """
                读取仓库 README 的 Markdown 原文。
                没有 README 的仓库返回 found=false（这不是错误）。
            """.trimIndent(),
            inputSchema = schema {
                string("owner", "仓库所有者", required = true)
                string("repo", "仓库名", required = true)
            },
            handler = { args ->
                val (owner, repo) = args.ownerRepo()
                val text = env.detail.readme(owner, repo)
                if (text == null) {
                    jsonResult(buildJsonObject {
                        put("found", false)
                        put("message", "该仓库没有 README 文件")
                    })
                } else {
                    jsonResult(buildJsonObject {
                        put("found", true)
                        put("content", truncate(text, README_LIMIT))
                        if (text.length > README_LIMIT) {
                            put("truncated", true)
                            put("total_chars", text.length)
                        }
                    })
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "list_files",
            description = """
                列出仓库某个目录下的内容（文件与子目录）。
                path 留空则列仓库根目录。
                返回 name / path / type（file 或 dir）/ size。
                注意：该接口对目录返回数组、对文件返回单个对象 ——
                如果误把文件路径传给这个工具，会得到"不是目录"的提示，
                改用 read_file 即可。
            """.trimIndent(),
            inputSchema = schema {
                string("owner", "仓库所有者", required = true)
                string("repo", "仓库名", required = true)
                string("path", "目录路径，如 app/src/main；留空表示仓库根目录")
                string("ref", "分支名 / tag / commit sha；留空用默认分支")
            },
            handler = { args ->
                val (owner, repo) = args.ownerRepo()
                val path = args.string("path", default = "")!!
                val ref = args.string("ref")

                val entries = env.detail.contentList(owner, repo, path, ref)
                if (entries == null) {
                    jsonResult(buildJsonObject {
                        put("found", false)
                        put("message", "路径不存在：${if (path.isBlank()) "（根目录）" else path}")
                    })
                } else {
                    jsonResult(buildJsonObject {
                        put("found", true)
                        put("path", path.ifBlank { "/" })
                        put("count", entries.size)
                        put("items", buildJsonArray {
                            entries.sortedWith(
                                compareBy({ it.sortKey.first }, { it.sortKey.second })
                            ).forEach { e ->
                                add(buildJsonObject {
                                    put("name", e.name)
                                    put("path", e.path)
                                    put("type", e.type)
                                    if (!e.isDir) put("size", e.size)
                                })
                            }
                        })
                    })
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "read_file",
            description = """
                读取仓库里某个文件的文本内容（GitHub 返回的是 base64，这里已解码）。
                适合看源码、配置、文档。
                超过 1MB 的文件 GitHub 不返回内容，会提示用 download_url 打开。
                超过 ${FILE_LIMIT} 字符的内容会被截断并标注。
            """.trimIndent(),
            inputSchema = schema {
                string("owner", "仓库所有者", required = true)
                string("repo", "仓库名", required = true)
                string("path", "文件路径，如 app/build.gradle", required = true)
                string("ref", "分支名 / tag / commit sha；留空用默认分支")
            },
            handler = { args ->
                val (owner, repo) = args.ownerRepo()
                val path = args.string("path", required = true)!!
                val ref = args.string("ref")

                val file = env.detail.contentFile(owner, repo, path, ref)
                when {
                    file == null -> jsonResult(buildJsonObject {
                        put("found", false)
                        put("message", "文件不存在：$path")
                    })

                    file.isDir -> jsonResult(buildJsonObject {
                        put("found", false)
                        put("message", "$path 是目录，请用 list_files 查看目录内容")
                    })

                    else -> {
                        val raw = file.content
                        if (raw == null) {
                            jsonResult(buildJsonObject {
                                put("found", true)
                                put("path", file.path)
                                put("size", file.size)
                                put("content_available", false)
                                file.downloadUrl?.let { put("download_url", it) }
                                put(
                                    "message",
                                    "该文件超过 1MB，GitHub 不返回内容。可用 download_url 下载。"
                                )
                            })
                        } else {
                            val decoded = decodeBase64(raw, file.encoding)
                            jsonResult(buildJsonObject {
                                put("found", true)
                                put("path", file.path)
                                put("size", file.size)
                                put("content", truncate(decoded, FILE_LIMIT))
                                if (decoded.length > FILE_LIMIT) {
                                    put("truncated", true)
                                    put("total_chars", decoded.length)
                                }
                            })
                        }
                    }
                }
            },
        )
    )
}

/** README 的截断上限（字符）。*/
private const val README_LIMIT = 8000

/** 单文件内容的截断上限（字符）。*/
private const val FILE_LIMIT = 20000

/**
 * 解码 GitHub 的 base64 内容。
 *
 * GitHub 返回的 base64 带换行（每 60 字符一个 \n），
 * 用普通 decoder 会直接抛异常 —— 必须用 MIME decoder。
 */
internal fun decodeBase64(content: String, encoding: String?): String {
    if (encoding != null && encoding != "base64") return content
    return try {
        val bytes = java.util.Base64.getMimeDecoder().decode(content)
        String(bytes, Charsets.UTF_8)
    } catch (e: IllegalArgumentException) {
        // 解码失败时返回原文，总比抛异常好
        content
    }
}

/** 超长内容截断并标注，避免把模型的上下文撑爆。*/
internal fun truncate(text: String, limit: Int): String =
    if (text.length <= limit) text else text.take(limit) + "\n…（内容过长，已截断）"
