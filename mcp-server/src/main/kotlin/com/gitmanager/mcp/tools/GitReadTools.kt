package com.gitmanager.mcp

import com.gitmanager.git.FileState
import com.gitmanager.git.GitRepo
import com.gitmanager.git.RepoLocks
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant

/**
 * 本地仓库（git）工具。
 *
 * # 这个文件是干什么的
 *
 * 让别的 AI 通过 App 做**代码版本管理**：看状态 → 暂存 → 提交 → 推上去。
 * 和 tools/RepoTools.kt 那批（GitHub 平台接口）不是一回事 ——
 * 那边查的是 GitHub 上的仓库信息，这边动的是手机上真实的工作区。
 *
 * # 分只读 / 写两组注册
 *
 * 只读那批（list_local_repos / repo_status / repo_diff / repo_log /
 * repo_list_branches）始终可用；写那批（stage / commit / 分支 / fetch / push）
 * 要用户在「MCP 服务」页打开「允许写操作」才会注册。
 *
 * # 每条路径都过同一把锁
 *
 * [RepoLocks]：App 的 gitThread 也在这把锁上（见 LocalRepoViewModel）。
 * 两边不同步的后果是 `index.lock exists` 或读到半个 index。
 */

internal const val LOCK_TIMEOUT_MS = 8_000L

internal const val GIT_UNAVAILABLE =
    "当前环境不提供本地仓库操作（桌面 stdio 版只有 GitHub 只读工具）。"

/** 给每个工具都加一个可选的 repo 参数。*/
internal fun SchemaBuilder.repoParam() {
    string(
        "repo",
        "本地仓库的绝对路径，或 App 最近列表里的仓库名（目录名）。" +
            "不传 = App 里当前打开的那个仓库。不确定时先调 list_local_repos。",
    )
}

/**
 * 解析 repo → 取锁 → 打开仓库 → 执行 → 关闭。
 *
 * 拿不到锁说明 App 正在 clone/push 之类的长操作，直接回一句明确的
 * 「稍后重试」比挂到超时好 —— 模型看到「超时」不知道下一步该干嘛。
 */
internal fun <T : Any> withRepo(env: ToolEnv, args: Args, block: (GitRepo) -> T): T {
    val src = env.repos ?: throw ToolException(GIT_UNAVAILABLE)
    val dir = RepoTarget.resolve(args.string("repo"), src)
    val result = RepoLocks.tryWithLock(LOCK_TIMEOUT_MS) {
        openChecked(dir).use { block(it) }
    }
    return result ?: throw ToolException(
        "仓库正被占用：App 里正在执行 git 操作（比如 clone/push），请稍后重试。"
    )
}

private fun openChecked(dir: File): GitRepo = try {
    GitRepo.openOrInit(dir)
} catch (e: Exception) {
    throw ToolException("打不开仓库 ${dir.absolutePath}：${e.message ?: e.javaClass.simpleName}")
}

/** 把底层异常翻成一句模型看得懂的话（JGit 的原始异常大多是英文栈信息）。*/
internal inline fun <T> gitOp(what: String, block: () -> T): T = try {
    block()
} catch (e: ToolException) {
    throw e
} catch (e: Exception) {
    throw ToolException("$what 失败：${e.message ?: e.javaClass.simpleName}")
}

internal fun isoTimeMillis(millis: Long): String? =
    if (millis <= 0L) null else Instant.ofEpochMilli(millis).toString()

// ============================================================ 只读

fun registerGitReadTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "list_local_repos",
            description = """
                列出 App 里打开过的本地仓库（最近的在前），以及当前正在看的那个。
                **不确定该操作哪个仓库时先调这个** —— 其他 git 工具的 repo 参数
                用的就是这里的 path（也可以只传 name）。
                branch 拿不到时不显示（可能正被 App 占用）。
            """.trimIndent(),
            inputSchema = emptySchema(),
            handler = {
                val src = env.repos ?: throw ToolException(GIT_UNAVAILABLE)
                val recent = src.recent()
                val cur = src.current()
                jsonResult(buildJsonObject {
                    put("current", cur ?: "")
                    put(
                        "repos",
                        buildJsonArray {
                            recent.forEach { p ->
                                val dir = File(p)
                                val ok = GitRepo.isRepo(dir)
                                add(buildJsonObject {
                                    put("name", dir.name)
                                    put("path", p)
                                    put("is_repo", ok)
                                    put("is_current", p == cur)
                                    if (ok) branchOf(dir)?.let { put("branch", it) }
                                })
                            }
                        },
                    )
                })
            },
        )
    )

    registry.register(
        Tool(
            name = "repo_status",
            description = """
                本地仓库的当前状态：分支、HEAD、相对上游的领先/落后、
                以及工作区里每个文件的状态。
                **任何写操作之前先看这个**：不知道现在脏不脏就 commit/push 会出事。
                staged=true 是已暂存；can_commit=true 才提交得出来。
                operation 不是 None 说明正处在合并/变基/冲突中。
            """.trimIndent(),
            inputSchema = schema { repoParam() },
            handler = { args ->
                gitOp("读取仓库状态") {
                    withRepo(env, args) { repo ->
                        val st = repo.status()
                        val cur = repo.branches().firstOrNull { it.isCurrent && !it.isRemote }
                        val op = repo.operation()
                        val conflicts = runCatching { repo.conflicts() }.getOrDefault(emptyList())
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("branch", st.branch)
                            put("head", st.head?.take(7))
                            put("empty", st.empty)
                            put("upstream", cur?.upstream)
                            put("ahead", cur?.ahead ?: 0)
                            put("behind", cur?.behind ?: 0)
                            put("operation", op.name)
                            put("can_commit", st.canCommit)
                            put(
                                "files",
                                buildJsonArray {
                                    st.files.forEach { f ->
                                        add(buildJsonObject {
                                            put("path", f.path)
                                            put("state", f.state.name)
                                            put("staged", f.staged)
                                            put("has_unstaged", f.hasUnstaged)
                                        })
                                    }
                                },
                            )
                            put(
                                "conflicts",
                                buildJsonArray {
                                    conflicts.forEach { add(JsonPrimitive(it.path)) }
                                },
                            )
                        })
                    }
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "repo_diff",
            description = """
                工作区里**尚未提交**的改动，unified diff 文本（含已暂存与未暂存）。
                写 commit message 之前看这个 —— 不看就写等于瞎编。
                未跟踪的新文件**不在 diff 里**（否则没配 .gitignore 的仓库会撑爆输出），
                它们会单独列在开头，要先 git_stage 才进 diff。
                path 参数可以只看一个文件；输出过长会被截断并提示。
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("path", "只看某个文件（相对仓库根），不传则看全部")
            },
            handler = { args ->
                gitOp("读取改动") {
                    withRepo(env, args) { repo ->
                        val path = args.string("path")
                        val d = repo.workingDiff(path)
                        val untracked = repo.status().files
                            .filter { it.state == FileState.Untracked }
                            .map { it.path }

                        buildString {
                            appendLine("# ${repo.workTree.absolutePath} 工作区未提交改动（vs HEAD）")
                            if (d.text.isBlank() && untracked.isEmpty()) {
                                appendLine("（工作区是干净的，没有未提交改动）")
                            }
                            if (untracked.isNotEmpty()) {
                                appendLine("未跟踪文件（不在下面的 diff 里，需先 git_stage）：")
                                untracked.forEach { appendLine("  ?? $it") }
                            }
                            if (d.text.isNotBlank()) appendLine(d.text)
                            if (d.truncated) {
                                appendLine(
                                    "⚠️ diff 超过输出上限，上面是截断后的内容。" +
                                        "可以传 path 只看某个文件。"
                                )
                            }
                        }
                    }
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "repo_log",
            description = """
                提交历史（最近的在前）。
                写 commit message 前先翻两条 —— 对齐这个仓库的写法风格。
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                integer("limit", "返回条数，默认 20，最多 100", minimum = 1, maximum = 100, default = 20)
                integer("skip", "跳过多少条（翻页用），默认 0", minimum = 0, default = 0)
            },
            handler = { args ->
                val limit = args.int("limit", default = 20, minimum = 1, maximum = 100)!!
                val skip = args.int("skip", default = 0, minimum = 0)!!
                gitOp("读取提交历史") {
                    withRepo(env, args) { repo ->
                        val list = repo.log(skip, limit)
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("branch", repo.currentBranch())
                            put(
                                "commits",
                                buildJsonArray {
                                    list.forEach { c ->
                                        add(buildJsonObject {
                                            put("sha", c.sha)
                                            put("short_sha", c.shortSha)
                                            put("subject", c.subject)
                                            if (c.body.isNotBlank()) put("body", truncate(c.body, 500))
                                            put("author", c.authorName)
                                            put("time", isoTimeMillis(c.timeMillis))
                                        })
                                    }
                                },
                            )
                        })
                    }
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "repo_list_branches",
            description = """
                本地与远程分支列表，含当前分支、上游、领先/落后提交数。
                建分支前先看有没有重名。
            """.trimIndent(),
            inputSchema = schema { repoParam() },
            handler = { args ->
                gitOp("读取分支") {
                    withRepo(env, args) { repo ->
                        val bs = repo.branches()
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("current", repo.currentBranch())
                            put(
                                "branches",
                                buildJsonArray {
                                    bs.forEach { b ->
                                        add(buildJsonObject {
                                            put("name", b.name)
                                            put("remote", b.isRemote)
                                            put("current", b.isCurrent)
                                            put("sha", b.sha.take(7))
                                            b.upstream?.let { put("upstream", it) }
                                            put("ahead", b.ahead)
                                            put("behind", b.behind)
                                        })
                                    }
                                },
                            )
                        })
                    }
                }
            },
        )
    )
}

private fun branchOf(dir: File): String? = runCatching {
    RepoLocks.tryWithLock(300) {
        val b = GitRepo.openOrInit(dir).use { it.currentBranch() }
        b ?: "-"      // tryWithLock 要非空返回；"-" 表示游离 HEAD
    }
}.getOrNull()?.takeIf { it != "-" }
