package com.gitmanager.mcp

import com.gitmanager.git.GitRemote
import com.gitmanager.git.GitRepo
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * 发布：打标签 → 推标签 → 建 Release → 传附件（APK 等）。
 *
 * # 顺序为什么是这样
 *
 * GitHub 的 Release 必须挂在一个 tag 上。两种走法：
 *  - 先本地 `git_tag_create` + `git_push_tags`，再 `create_release`
 *    —— tag 指向的就是本地那个提交，可控；
 *  - 直接 `create_release` 传一个新 tag 名：GitHub 会自己在**远端默认分支头**
 *    建 tag。本地如果已经领先/落后，这个 tag 就指错了地方。
 *
 * 所以工具描述里明确推荐第一种。
 *
 * # owner/repo 从哪来
 *
 * 不用调用方传 —— 从本地仓库的 origin 地址解析（`GitRemote.githubSlug`）。
 * 少一个参数，也少一处"填错仓库把版本发到别人项目里"的可能。
 *
 * # 网络调用不占 git 锁
 *
 * 建 release / 传附件是几十秒到几分钟的网络操作，持锁会把 App 那边的
 * git 操作全卡住。这里只在一开始短暂取锁读 origin，之后就在锁外调用。
 */
fun registerPublishTools(env: ToolEnv, registry: ToolRegistry) {

    registry.register(
        Tool(
            name = "git_tag_create",
            description = """
                在本地仓库打一个标签（默认打在 HEAD 上）。
                annotated=true（默认）是附注标签，会带说明 —— 发布用的版本标签
                一般都用附注的，GitHub 上也能看到说明。
                打完记得 git_push_tags 推上去，否则远端没有。
                **这是写操作，调用前先跟用户确认标签名。**
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("name", "标签名（必填），如 v1.2.0", required = true)
                string("message", "标签说明（附注标签用），不传则用标签名")
                boolean("annotated", "是否附注标签，默认 true", default = true)
                string("target", "打在哪个提交/分支上，不传 = 当前 HEAD")
            },
            readOnly = false,
            handler = { args ->
                val name = args.string("name", required = true)!!
                val message = args.string("message")
                val annotated = args.boolean("annotated", default = true)
                val target = args.string("target")
                gitOp("打标签") {
                    withRepo(env, args) { repo ->
                        val identity = resolveIdentityLoose(env, repo)
                        repo.createTag(
                            name = name,
                            message = message,
                            target = target,
                            annotated = annotated,
                            authorName = identity?.first,
                            authorEmail = identity?.second,
                        )
                        val tag = repo.tags().firstOrNull { it.name == name.trim() }
                        jsonResult(buildJsonObject {
                            put("repo", repo.workTree.absolutePath)
                            put("name", name.trim())
                            put("sha", tag?.sha?.take(7) ?: "")
                            put("annotated", annotated)
                        })
                    }
                }
            },
        )
    )

    registry.register(
        Tool(
            name = "git_push_tags",
            description = """
                把本地全部标签推到远端（refs/tags/* 全量推）。
                发布前必须先推标签 —— 否则 create_release 会让 GitHub
                在远端默认分支头上另建一个 tag，指向的提交可能不对。
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("remote", "远端名，默认 origin", default = "origin")
            },
            readOnly = false,
            handler = { args ->
                val remote = args.string("remote") ?: "origin"
                gitOp("推送标签") {
                    withRepo(env, args) { repo ->
                        val r = GitRemote.pushTags(repo, remote = remote, token = env.token)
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
            name = "create_release",
            description = """
                在 GitHub 上给**当前本地仓库**（按 origin 解析）创建一个 Release。
                推荐顺序：git_tag_create → git_push_tags → create_release
                （tag 已存在时 GitHub 直接用它；不存在时 GitHub 会在远端默认分支头
                自己建一个，可能指错提交）。
                draft=true 存为草稿（不公开）；prerelease=true 标为预发布。
                **这是写操作，调用前先跟用户确认 tag 名与版本说明。**
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("tag_name", "标签名（必填），如 v1.2.0", required = true)
                string("title", "发行版标题，不传则用 tag 名")
                string("body", "发布说明（Markdown）")
                boolean("draft", "存为草稿，默认 false", default = false)
                boolean("prerelease", "标为预发布，默认 false", default = false)
            },
            readOnly = false,
            handler = { args ->
                val tagName = args.string("tag_name", required = true)!!
                val (owner, name) = repoSlug(env, args)
                val release = env.detail.createRelease(
                    owner = owner,
                    repo = name,
                    tagName = tagName,
                    name = args.string("title"),
                    body = args.string("body"),
                    draft = args.boolean("draft", default = false),
                    prerelease = args.boolean("prerelease", default = false),
                )
                jsonResult(buildJsonObject {
                    put("owner", owner)
                    put("repo", name)
                    put("id", release.id)
                    put("tag_name", release.tagName)
                    put("name", release.displayName)
                    put("draft", release.draft)
                    put("prerelease", release.prerelease)
                    put("assets", release.assets.size)
                })
            },
        )
    )

    registry.register(
        Tool(
            name = "upload_asset",
            description = """
                把手机上的一个文件作为附件传到 Release 上（比如 APK）。
                用 tag_name（或 release_id）指定哪个 Release；
                传 APK 时内容类型会自动用 application/vnd.android.package-archive。
                文件路径必须是**设备上的绝对路径**（文件其实得已经在手机上）。
                asset_name 可以把 app-debug.apk 改名成有意义的版本名 ——
                它只影响 GitHub 上的显示名，本地文件不动。
                上传大文件很慢，要有耐心；失败就重试这一个附件即可。
                **这是写操作，调用前先跟用户确认。**
            """.trimIndent(),
            inputSchema = schema {
                repoParam()
                string("tag_name", "Release 的 tag 名（必填，除非传了 release_id）")
                integer("release_id", "Release 的 id，不传则按 tag_name 查找")
                string("file_path", "要上传的文件在设备上的绝对路径（必填）", required = true)
                string("asset_name", "上传后的文件名，不传用本地文件名")
                string("content_type", "MIME 类型，不传按扩展名猜")
            },
            readOnly = false,
            handler = { args ->
                val (owner, name) = repoSlug(env, args)
                val filePath = args.string("file_path", required = true)!!
                val file = File(filePath)
                if (!file.isAbsolute) throw ToolException("file_path 必须是绝对路径：$filePath")
                if (!file.exists() || !file.isFile) {
                    throw ToolException("文件不存在：$filePath")
                }
                if (file.length() > 2L * 1024 * 1024 * 1024) {
                    throw ToolException("文件超过 2GB（GitHub 的附件上限）：${file.length()} 字节")
                }

                val releaseId = args.int("release_id")?.toLong() ?: run {
                    val tag = args.string("tag_name")
                        ?: throw ToolException("请传 tag_name 或 release_id")
                    val list = env.detail.releases(owner, name).orEmpty()
                    val hit = list.firstOrNull { it.tagName == tag }
                        ?: throw ToolException(
                            "这个仓库里找不到 tag 为「$tag」的 Release。" +
                                if (list.isEmpty()) "还没有任何 Release，先 create_release。"
                                else "已有的：" + list.take(10).joinToString("、") { it.tagName }
                        )
                    hit.id
                }

                val assetName = args.string("asset_name") ?: file.name
                val ct = args.string("content_type") ?: guessContentType(assetName)
                val asset = env.detail.uploadAsset(
                    owner = owner,
                    repo = name,
                    releaseId = releaseId,
                    file = file,
                    contentType = ct,
                    assetName = assetName,
                )
                jsonResult(buildJsonObject {
                    put("owner", owner)
                    put("repo", name)
                    put("release_id", releaseId)
                    put("asset_id", asset.id)
                    put("name", asset.name)
                    put("size", asset.size)
                    put("content_type", asset.contentType ?: ct)
                    put("download_url", asset.downloadUrl ?: "")
                })
            },
        )
    )
}

/**
 * 从本地仓库的 origin 解析 GitHub 的 owner/repo。
 *
 * 只短暂持锁读一下 remotes —— 网络调用一律在锁外做。
 */
private fun repoSlug(env: ToolEnv, args: Args): Pair<String, String> {
    val remotes = gitOp("读取远端") {
        withRepo(env, args) { repo -> repo.remotes().map { it.name to it.url } }
    }
    val origin = remotes.firstOrNull { it.first == "origin" } ?: remotes.firstOrNull()
    val url = origin?.second
    return GitRemote.githubSlug(url) ?: throw ToolException(
        "本地仓库的 origin 不是 GitHub 地址（${url ?: "未配置"}），无法发布。" +
            "用 repo_set_remote 把 origin 设成 GitHub 仓库地址"
    )
}

/** 标签的 tagger：能拿到就用，拿不到就不设（JGit 会报缺身份，但附注标签也可以不带）。*/
private fun resolveIdentityLoose(env: ToolEnv, repo: GitRepo): Pair<String, String>? {
    repo.configuredIdentity()?.let { return it }
    return env.repos?.defaultIdentity()
}

private fun guessContentType(name: String): String = when {
    name.endsWith(".apk", ignoreCase = true) -> "application/vnd.android.package-archive"
    name.endsWith(".aab", ignoreCase = true) -> "application/octet-stream"
    name.endsWith(".zip", ignoreCase = true) -> "application/zip"
    name.endsWith(".jar", ignoreCase = true) -> "application/java-archive"
    name.endsWith(".txt", ignoreCase = true) -> "text/plain"
    name.endsWith(".json", ignoreCase = true) -> "application/json"
    else -> "application/octet-stream"
}
