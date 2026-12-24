package com.gitmanager.mcp

import com.gitmanager.git.GitRemote
import com.gitmanager.git.GitRepo
import com.gitmanager.git.OpResult
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 会改动仓库的 git 工具。
 *
 * 只有在用户打开「允许写操作」时才注册（见 ToolContext.registry）——
 * 不开的话 AI 最多只能看，改不了任何东西。
 *
 * 每个工具的描述里都写了「调用前先跟用户确认」：这些操作会真的改动
 * 用户的仓库，而模型不会自己意识到这一点。
 */
fun registerGitWriteTools(env: ToolEnv, registry: ToolRegistry) {

    // ------------------------------------------------------------ stage / unstage

    registry.register(
        Tool(
            name = "git_stage",
            description = """
                把工作区的改动放进暂存区（相当于 git add）。
                两种用法：传 paths（只暂存这几个文件），或 all=true（全部）。
                **提交前必须先暂存**，且尽量只暂存你要提交的那些文件 ——
                全部暂存会把用户没写完的半成品一起提交。
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                array("paths", "要暂存的文件路径（相对仓库根）。与 all=true 二选一")
                boolean("all", "暂存工作区全部改动（含删除）", default = false)
            },
            readOnly = false,
            handler = { args ->
                val all = args.boolean("all", default = false)
                val paths = args.stringList("paths")
                if (!all && paths == null) {
                    throw ToolException("请传 paths（要暂存的文件列表）或 all=true")
                }
                gitOp("暂存") {
                    withRepo(env, args) { repo ->
                        if (all) repo.stageAll() else repo.stage(paths!!)
                        stagedResult(repo)
                    }
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "git_unstage",
            description = """
                取消暂存（相当于 git restore --staged）。
                暂存错了要能撤回 —— 尤其是 all=true 之后发现不该全提交。
                只动暂存区，工作区内容不变。
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                array("paths", "要取消暂存的文件路径（相对仓库根）", required = true)
            },
            readOnly = false,
            handler = { args ->
                val paths = args.stringList("paths", required = true)!!
                gitOp("取消暂存") {
                    withRepo(env, args) { repo ->
                        repo.unstage(paths)
                        stagedResult(repo)
                    }
                }
            },
        )
    )

    // ------------------------------------------------------------ commit

    registry.register(
        Tool(
            name = "git_commit",
            description = """
                提交暂存区里的内容。message 必填（空提交信息会被拒绝）。
                **提交前先 repo_diff 看一眼改动**，别凭印象写 commit message。
                提交者身份按这个顺序取：参数 name/email → 仓库配置 → App 记住的身份。
                **这是写操作，调用前先跟用户确认提交信息。**
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("message", "提交信息（必填）", required = true)
                string("name", "提交者姓名，不传则用仓库配置或 App 记住的身份")
                string("email", "提交者邮箱，不传则用仓库配置或 App 记住的身份")
            },
            readOnly = false,
            handler = { args ->
                val message = args.string("message", required = true)!!
                val name = args.string("name")
                val email = args.string("email")
                gitOp("提交") {
                    withRepo(env, args) { repo ->
                        // JGit 允许空提交，但 AI 提交一个空 commit 几乎总是
                        // "忘了先 stage" —— 拦下来并告诉它怎么做
                        if (!repo.status().canCommit) {
                            throw ToolException(
                                "暂存区是空的，没有可提交的内容。先 git_stage 把改动放进暂存区再提交"
                            )
                        }
                        val (n, e) = resolveIdentity(env, repo, name, email)
                        val sha = repo.commit(message, n, e)
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("sha", sha)
                            put("short_sha", sha.take(7))
                            put("branch", repo.currentBranch())
                            put("message", message.lineSequence().first())
                        })
                    }
                }
            },
        )
    )

    // ------------------------------------------------------------ branch

    registry.register(
        Tool(
            name = "git_create_branch",
            description = """
                新建分支，默认建完就切过去（checkout=true）。
                改代码前先开一个 feature 分支是标准做法。
                start_point 指定从哪个提交/分支起，不传则从当前 HEAD。
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("name", "新分支名（必填）", required = true)
                boolean("checkout", "建完是否切过去，默认 true", default = true)
                string("start_point", "起点（提交 sha 或分支名），不传则从当前 HEAD")
            },
            readOnly = false,
            handler = { args ->
                val name = args.string("name", required = true)!!
                val checkout = args.boolean("checkout", default = true)
                val start = args.string("start_point")
                gitOp("创建分支") {
                    withRepo(env, args) { repo ->
                        val b = repo.createBranch(name, startPoint = start, checkout = checkout)
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("branch", b.name)
                            put("sha", b.sha.take(7))
                            put("checked_out", b.isCurrent)
                        })
                    }
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "git_checkout_branch",
            description = """
                切换到某个已存在的本地分支。
                工作区有未提交改动且会冲突时会被拒绝 —— 那种情况先 stash
                或在 App 里处理，别硬来。
                **这是写操作，调用前先跟用户确认。**
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("name", "要切换到的分支名（必填）", required = true)
            },
            readOnly = false,
            handler = { args ->
                val name = args.string("name", required = true)!!
                gitOp("切换分支") {
                    withRepo(env, args) { repo ->
                        repo.checkout(name)
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("branch", repo.currentBranch())
                            put("head", repo.status().head?.take(7))
                        })
                    }
                }
            },
        )
    )

    // ------------------------------------------------------------ 远端

    registry.register(
        Tool(
            name = "git_fetch",
            description = """
                从远端拉取引用（相当于 git fetch），**不动工作区**。
                想知道远端有什么变化、又不冒改动风险时先调这个。
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("remote", "远端名，默认 origin", default = "origin")
            },
            readOnly = false,
            handler = { args ->
                val remote = args.string("remote") ?: "origin"
                gitOp("fetch") {
                    withRepo(env, args) { repo ->
                        val r = GitRemote.fetch(repo, remote = remote, token = env.token)
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("remote", remote)
                            put("result", opMessage(r))
                        })
                    }
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "git_push",
            description = """
                把当前分支的提交推到远端。
                force=true 是**强制推送**：会覆盖远端历史，别人基于远端的提交
                可能直接丢失。除非用户明确要求，不要传 force。
                force=true 在 App 设置了安全密码时会直接拒绝 —— 那种情况
                请让用户在 App 里手动推。
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("remote", "远端名，默认 origin", default = "origin")
                boolean("force", "强制推送（危险，会覆盖远端历史）", default = false)
            },
            readOnly = false,
            // force=true 会覆盖远端历史，属于可能破坏数据的操作
            destructive = true,
            handler = { args ->
                val remote = args.string("remote") ?: "origin"
                val force = args.boolean("force", default = false)
                if (force && env.danger.requiresVerification(isDelete = false)) {
                    throw ToolException(
                        "强制推送在 App 里被设置为需要安全密码验证，MCP 通道无法验证。" +
                            "请让用户在 App 里手动执行强制推送。"
                    )
                }
                gitOp("push") {
                    withRepo(env, args) { repo ->
                        val r = GitRemote.push(
                            repo,
                            remote = remote,
                            token = env.token,
                            force = force,
                        )
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("remote", remote)
                            put("branch", repo.currentBranch())
                            put("forced", force)
                            put("result", opMessage(r))
                        })
                    }
                }
            },
        )
    )
}

// ------------------------------------------------------------ 内部工具

/** 暂存区现状（stage / unstage 返回同一形状）。*/
private fun stagedResult(repo: GitRepo): String {
    val st = repo.status()
    return jsonResult(buildJsonObject {
        put("repo", repo.workTree.absolutePath)
        put(
            "staged",
            buildJsonArray { st.stagedFiles.forEach { add(JsonPrimitive(it.path)) } },
        )
        put("can_commit", st.canCommit)
    })
}

/**
 * 提交者身份：参数 → 仓库配置 → App 记住的。
 *
 * 三处都没有就报错而不是瞎编一个 —— 用 "unknown" 提交会污染历史，
 * 而且用户事后很难注意到。
 */
private fun resolveIdentity(
    env: ToolEnv,
    repo: GitRepo,
    name: String?,
    email: String?,
): Pair<String, String> {
    if (name != null && email != null) return name to email

    val configured = repo.configuredIdentity()
    val remembered = env.repos?.defaultIdentity()

    val n = name ?: configured?.first ?: remembered?.first
    val e = email ?: configured?.second ?: remembered?.second

    if (n.isNullOrBlank() || e.isNullOrBlank()) {
        throw ToolException(
            "缺少提交者身份。请传 name 和 email 参数，" +
                "或者让用户在 App 里提交一次（App 会记住身份）。"
        )
    }
    return n to e
}

/** OpResult → 人话；失败和冲突都转成 ToolException（模型能看到并纠正）。*/
internal fun opMessage(r: OpResult): String = when (r) {
    is OpResult.Done -> r.message
    is OpResult.Failed -> throw ToolException(r.message)
    is OpResult.Conflicts ->
        throw ToolException(
            "有冲突未解决：${r.conflicts.joinToString("、") { it.path }}。冲突需要在 App 里处理。"
        )
}
