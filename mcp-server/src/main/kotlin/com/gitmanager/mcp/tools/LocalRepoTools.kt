package com.gitmanager.mcp

import com.gitmanager.git.GitRemote
import com.gitmanager.git.GitRepo
import com.gitmanager.git.OpenResult
import com.gitmanager.git.RepoLocks
import com.gitmanager.github.CreateRepoRequest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * "从零把一个仓库跑起来"这一段：建远端仓库 → 克隆到本地 →（或）连上已有的本地仓库。
 *
 * 这些是**写操作**，跟着 `includeWrites` 一起开关 —— 建仓库/clone 会
 * 在用户的 GitHub 账号下留东西、在手机上落目录，不该由只读的 AI 干。
 *
 * 为什么和 GitWriteTools 分开放：那几个是"日常提交"，这几个是"仓库生命周期"，
 * 用的是 GitHub API + JGit 的克隆能力，和本地提交的路径不一样。
 */
fun registerLocalRepoTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "create_repo",
            description = """
                在当前登录的 GitHub 账号下新建一个仓库（POST /user/repos）。
                **只能在你自己名下的建，不能建到组织里。**
                auto_init=true 会让 GitHub 建一个初始提交 —— 本地 clone 之后
                两边历史会分叉，一般别开（除非你就是要个带 README 的仓库）。
                返回里的 clone_url 直接喂给 clone_repo 就行。
                注意：创建**非幂等**，失败不要盲目重试，先查一下到底建成了没有。
                **这是写操作，调用前先跟用户确认仓库名与可见性。**
            """.trimIndent(),
            inputSchema = schema {
                string("name", "仓库名（必填，仅 ASCII 字母数字和 . _ -）", required = true)
                string("description", "仓库描述")
                boolean("private", "是否私有，默认 false（公开）", default = false)
                boolean(
                    "auto_init",
                    "是否让 GitHub 建初始提交（会给仓库塞个 README）。默认 false",
                    default = false,
                )
                string("gitignore_template", "gitignore 模板名，如 Kotlin、Android、Node")
                string("license_template", "许可证模板 key，如 mit、apache-2.0")
            },
            readOnly = false,
            handler = { args ->
                val req = CreateRepoRequest(
                    name = args.string("name", required = true)!!,
                    description = args.string("description"),
                    `private` = args.boolean("private", default = false),
                    autoInit = args.boolean("auto_init", default = false),
                    gitignoreTemplate = args.string("gitignore_template"),
                    licenseTemplate = args.string("license_template"),
                )
                val r = env.github.createRepo(req)
                jsonResult(buildJsonObject {
                    put("full_name", r.fullName)
                    put("name", r.name)
                    put("private", r.private)
                    put("clone_url", r.cloneUrl ?: "")
                    put("default_branch", r.defaultBranch)
                })
            },
        )
    )

    registry.register(
        Tool(
            name = "clone_repo",
            description = """
                把远端仓库克隆到手机上。url 支持 https://… 、git@host:owner/repo，
                或 owner/repo 简写（用当前账号）。
                目标目录必须不存在或为空 —— 已有内容会被拒绝。
                默认落在 App 的克隆目录（Download/GitManager），也可以传 parent_dir 指定。
                克隆成功后这个仓库会被登记进 App 的最近列表，后续直接按名字就能操作。
                **大仓库在手机上很慢、也可能吃内存**，几十秒是正常的。
                **这是写操作，调用前先跟用户确认。**
            """.trimIndent(),
            inputSchema = schema {
                string("url", "仓库地址，或 owner/repo 简写（必填）", required = true)
                string("parent_dir", "克隆到哪个父目录（绝对路径），不传用 App 默认目录")
                string("name", "本地目录名，不传则按地址自动取")
                string("branch", "只克隆某个分支/标签，不传则用远端默认分支")
            },
            readOnly = false,
            handler = { args ->
                val src = env.repos ?: throw ToolException(GIT_UNAVAILABLE)
                val url = args.string("url", required = true)!!
                val branch = args.string("branch")
                val parent = args.string("parent_dir")?.let { File(it) }
                    ?: src.defaultCloneParent()

                if (!parent.isDirectory) {
                    throw ToolException(
                        "父目录不存在：${parent.absolutePath}。" +
                            "先确保目录存在（或传一个已存在的 parent_dir）"
                    )
                }
                val name = args.string("name")?.trim()
                    ?: resolveCloneName(url, parent)
                val target = File(parent, name)
                if (target.exists() && (target.list()?.isNotEmpty() == true)) {
                    throw ToolException(
                        "目标目录已存在且不为空：${target.absolutePath}。" +
                            "想用它请改用 repo_connect，或换一个目录名"
                    )
                }

                // 克隆**不取** RepoLocks：目标是新目录，和已打开的仓库没有共享状态；
                // 而克隆可能要几十秒，占着全局锁会把 App 那边的 git 操作全卡住。
                val r = GitRemote.clone(
                    url = url,
                    targetDir = target,
                    token = env.token,
                    branch = branch,
                )
                val ok = opMessage(r)

                // 登记进最近列表 —— 不登记的话下次按名字就找不到它
                src.remember(target.absolutePath)

                val branchNow = runCatching {
                    GitRepo.openOrInit(target).use { it.currentBranch() }
                }.getOrNull()
                jsonResult(buildJsonObject {
                    put("path", target.absolutePath)
                    put("name", target.name)
                    put("branch", branchNow ?: "")
                    put("result", ok)
                })
            },
        )
    )

    registry.register(
        Tool(
            name = "repo_connect",
            description = """
                把一个**已经存在于手机上**的 git 仓库登记进 App（出现在最近列表里）。
                "本地先有仓库、远端后建"的顺序，或者仓库是别的软件克隆的，
                都需要这一步 —— 不登记就只能靠绝对路径访问它。
                不会改动仓库内容，只是登记。
            """.trimIndent(),
            inputSchema = schema {
                string("path", "仓库目录的绝对路径（必填）", required = true)
            },
            readOnly = false,
            handler = { args ->
                val src = env.repos ?: throw ToolException(GIT_UNAVAILABLE)
                val path = args.string("path", required = true)!!
                val dir = File(path)
                if (!dir.isAbsolute) throw ToolException("path 必须是绝对路径：$path")

                when (val inspect = GitRepo.inspect(dir)) {
                    is OpenResult.Ok -> Unit
                    is OpenResult.NotARepo ->
                        throw ToolException("$path 不是一个 git 仓库（目录里没有 .git）")
                    is OpenResult.Corrupt ->
                        throw ToolException("仓库损坏，缺少：${inspect.missing.joinToString("、")}")
                    is OpenResult.NoPermission -> throw ToolException("没有访问 $path 的存储权限")
                    is OpenResult.Failed -> throw ToolException(inspect.message)
                }

                src.remember(dir.absolutePath)

                val info = RepoLocks.tryWithLock(LOCK_TIMEOUT_MS) {
                    GitRepo.openOrInit(dir).use { repo ->
                        val st = repo.status()
                        Triple(st.branch, st.head?.take(7), st.files.size)
                    }
                }
                jsonResult(buildJsonObject {
                    put("path", dir.absolutePath)
                    put("name", dir.name)
                    put("registered", true)
                    if (info != null) {
                        put("branch", info.first ?: "")
                        put("head", info.second ?: "")
                        put("changed_files", info.third)
                    }
                })
            },
        )
    )

    registry.register(
        Tool(
            name = "repo_set_remote",
            description = """
                给本地仓库设置（或修改）一个远端地址。
                "本地先建仓库、远端后创建"之后，需要用它把两者接起来
                （不设 origin 就 push 不上去）。
                地址会先做标准归一化（owner/repo 简写会补成 https 地址）。
                **这是写操作，调用前先跟用户确认。**
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("name", "远端名，默认 origin", default = "origin")
                string("url", "远端地址（必填），支持 owner/repo 简写", required = true)
            },
            readOnly = false,
            handler = { args ->
                val remote = args.string("name") ?: "origin"
                val raw = args.string("url", required = true)!!
                val normalized = normalizeForWrite(raw)
                gitOp("设置远端") {
                    withRepo(env, args) { repo ->
                        repo.setRemote(remote, normalized)
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("name", remote)
                            put("url", normalized)
                            put(
                                "remotes",
                                buildJsonArray {
                                    repo.remotes().forEach { rm ->
                                        add(buildJsonObject {
                                            put("name", rm.name)
                                            put("url", rm.url)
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

/**
 * 归一化远端地址。
 *
 * `GitRemote.normalizeUrl` 拒绝非 https/ssh 形式 —— 这里直接把它的话
 * 转成 ToolException，免得模型看到一句英文的 null。
 */
private fun normalizeForWrite(input: String): String =
    GitRemote.normalizeUrl(input)
        ?: throw ToolException(
            "地址格式不正确：$input。支持 https://… 、git@host:owner/repo，或 owner/repo 简写"
        )

/** 从地址里推出本地目录名（和 App 的克隆逻辑一致：owner/repo → repo）。*/
internal fun resolveCloneName(url: String, parent: File): String {
    val normalized = GitRemote.normalizeUrl(url) ?: url
    val slug = normalized.trimEnd('/').substringAfterLast('/').removeSuffix(".git")
    val candidate = slug.substringAfterLast(":").ifBlank { "repo" }
    var name = candidate
    var i = 1
    // 目录重名时加后缀 —— 和 App 里的行为保持一致
    while (File(parent, name).exists()) {
        i++
        name = "$candidate-$i"
    }
    return name
}
