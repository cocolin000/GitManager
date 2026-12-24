package com.gitmanager.mcp

import com.gitmanager.git.GitRepo
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * 仓库工作区里文件的读写。
 *
 * # 为什么必须有一组
 *
 * git 的 `stage`/`commit` 只能提交"工作区里已经存在的东西"。没有这一组，
 * AI 能看改动、能提交，却**改不了任何文件** —— 版本管理的一半能力
 * （"先改代码，再提交"）根本走不通。
 *
 * # 路径必须钳死在仓库目录内
 *
 * `rel` 是相对仓库根的路径。这里一律拿 `canonicalFile` 解析后校验前缀：
 * `../` 逃逸、绝对路径、指向仓库外的软链、`.git/` 里的文件，全部拒绝。
 * 只做字符串层面的 `contains("..")` 是拦不住软链的。
 *
 * # 大小上限
 *
 * 读默认 256KB（超了截断并告诉调用方），写 2MB。
 * 手机仓库里常有整包资源/二进制，不设限会把调用方的上下文和内存都撑爆。
 */

private const val READ_LIMIT = 256 * 1024
private const val WRITE_LIMIT = 2 * 1024 * 1024
private const val LIST_LIMIT = 200

/**
 * 把仓库相对路径解析成仓库内的真实文件，越界就抛。
 */
internal fun resolveInside(workTree: File, rel: String): File {
    val root = workTree.canonicalFile
    val raw = rel.trim().replace('\\', '/')
    if (raw.isEmpty() || raw == "." || raw == "/") {
        throw ToolException("需要传仓库内的文件路径（相对仓库根），不能是空路径")
    }
    if (File(raw).isAbsolute) {
        throw ToolException("请传相对仓库根的路径（如 app/build.gradle），不要传绝对路径：$rel")
    }
    val target = File(root, raw).canonicalFile
    if (target != root && !target.path.startsWith(root.path + File.separator)) {
        throw ToolException("路径越界：$rel（只能操作仓库目录内的文件）")
    }
    val gitDir = File(root, ".git")
    if (target.path == gitDir.path || target.path.startsWith(gitDir.path + File.separator)) {
        throw ToolException("不能操作 .git 目录里的文件（那是 git 自己的数据）")
    }
    return target
}

/** 看起来是二进制？（前 8KB 里有 NUL 字节即认为不是文本） */
private fun looksBinary(bytes: ByteArray): Boolean {
    val n = minOf(bytes.size, 8192)
    for (i in 0 until n) if (bytes[i] == 0.toByte()) return true
    return false
}

fun registerRepoFileReadTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "file_list",
            description = """
                列出**本地仓库**里某个目录的内容（相对仓库根，不传 = 仓库根）。
                .git 目录会被跳过。克隆完想看看仓库里有什么、或者
                不确定文件叫什么时先调这个。
                （注意区分：list_files 是查 GitHub 上的仓库，这个是查手机上这个仓库）
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("path", "目录（相对仓库根），不传 = 仓库根")
            },
            handler = { args ->
                gitOp("列目录") {
                    withRepo(env, args) { repo ->
                        val rel = args.string("path") ?: ""
                        val dir = if (rel.isBlank()) {
                            repo.workTree
                        } else {
                            resolveInside(repo.workTree, rel)
                        }
                        if (!dir.isDirectory) {
                            throw ToolException("不是一个目录：$rel")
                        }
                        val entries = dir.listFiles().orEmpty()
                            .filter { it.name != ".git" }
                            .sortedWith(compareBy({ !it.isDirectory }, { it.name }))
                            .take(LIST_LIMIT)
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("path", rel)
                            put(
                                "entries",
                                buildJsonArray {
                                    entries.forEach { f ->
                                        add(buildJsonObject {
                                            put("name", f.name)
                                            put("is_dir", f.isDirectory)
                                            if (!f.isDirectory) put("size", f.length())
                                        })
                                    }
                                },
                            )
                            if (dir.listFiles().orEmpty().size > LIST_LIMIT) {
                                put("truncated", true)
                            }
                        })
                    }
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "file_read",
            description = """
                读**本地仓库**里某个文件的文本内容（相对仓库根）。
                二进制文件会被拒绝；超过 256KB 会截断并标出 truncated。
                改代码之前先看原文件 —— 不看就写等于瞎改。
                （注意区分：read_file 是读 GitHub 上的文件，这个是读手机上工作区的）
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("path", "文件路径（相对仓库根，必填）", required = true)
            },
            handler = { args ->
                val rel = args.string("path", required = true)!!
                gitOp("读文件") {
                    withRepo(env, args) { repo ->
                        val f = resolveInside(repo.workTree, rel)
                        if (!f.isFile) throw ToolException("文件不存在：$rel")
                        val len = f.length()
                        if (len > READ_LIMIT) {
                            val bytes = f.inputStream().use { it.readNBytes(READ_LIMIT) }
                            if (looksBinary(bytes)) throw ToolException("这是二进制文件，不读：$rel")
                            jsonResult(buildJsonObject {
                                put("repo", repo.workTree.absolutePath)
                                put("path", rel)
                                put("size", len)
                                put("truncated", true)
                                put("content", String(bytes, Charsets.UTF_8))
                            })
                        } else {
                            val bytes = f.readBytes()
                            if (looksBinary(bytes)) throw ToolException("这是二进制文件，不读：$rel")
                            jsonResult(buildJsonObject {
                                put("repo", repo.workTree.absolutePath)
                                put("path", rel)
                                put("size", len)
                                put("truncated", false)
                                put("content", String(bytes, Charsets.UTF_8))
                            })
                        }
                    }
                }
            },
        )
    )
}

fun registerRepoFileWriteTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "file_write",
            description = """
                写入（覆盖）**本地仓库**里的一个文本文件（相对仓库根）。
                文件不存在就新建，父目录会自动建好。
                写完它就会出现在 repo_status / repo_diff 里，但要**先 git_stage
                再 git_commit** 才算提交。
                超过 2MB 拒绝；二进制请用别的途径（这里只能写文本）。
                **这是写操作，会真的改用户的代码，调用前先跟用户确认。**
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("path", "文件路径（相对仓库根，必填）", required = true)
                string("content", "文件内容（UTF-8 文本，必填）", required = true)
            },
            readOnly = false,
            handler = { args ->
                val rel = args.string("path", required = true)!!
                val content = args.stringAllowBlank("content")
                    ?: throw ToolException("缺少必填参数 content")
                if (content.toByteArray(Charsets.UTF_8).size > WRITE_LIMIT) {
                    throw ToolException("内容超过 2MB 上限，不写：$rel")
                }
                gitOp("写文件") {
                    withRepo(env, args) { repo ->
                        val f = resolveInside(repo.workTree, rel)
                        if (f.isDirectory) throw ToolException("这是个目录，不能当文件写：$rel")
                        f.parentFile?.mkdirs()
                        val existed = f.exists()
                        f.writeText(content, Charsets.UTF_8)
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("path", rel)
                            put("created", !existed)
                            put("bytes", f.length())
                        })
                    }
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "file_delete",
            description = """
                删除**本地仓库**里的一个文件（不能删目录）。
                删除后要 git_stage 才会进暂存区。
                **不可恢复 —— 没有回收站。调用前先跟用户确认。**
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("path", "要删的文件路径（相对仓库根，必填）", required = true)
            },
            readOnly = false,
            handler = { args ->
                val rel = args.string("path", required = true)!!
                // 删除是不可恢复的：App 里这类操作要输安全密码，
                // MCP 通道没法验证，只能拒绝
                if (env.danger.requiresVerification(isDelete = true)) {
                    throw ToolException(
                        "删除文件在 App 里被设置为需要安全密码验证，MCP 通道无法验证。" +
                            "请让用户在 App 里操作。"
                    )
                }
                gitOp("删除文件") {
                    withRepo(env, args) { repo ->
                        val f = resolveInside(repo.workTree, rel)
                        if (!f.exists()) throw ToolException("文件不存在：$rel")
                        if (f.isDirectory) throw ToolException("只能删文件，不能删目录：$rel")
                        val ok = f.delete()
                        if (!ok) throw ToolException("删除失败：$rel（可能没有权限）")
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("path", rel)
                            put("deleted", true)
                        })
                    }
                }
            },
        )
    )
}
