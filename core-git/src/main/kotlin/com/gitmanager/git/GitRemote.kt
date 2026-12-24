package com.gitmanager.git

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.MergeResult
import org.eclipse.jgit.api.errors.GitAPIException
import org.eclipse.jgit.api.errors.InvalidRemoteException
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.File
import java.io.IOException

/**
 * 远端操作（clone / fetch / pull / push）。
 *
 * ## 为什么单独一个文件
 * [GitRepo] 在注释里明确写着「不做网络操作」。那是一条有价值的设计约束：
 * 网络操作有超时、认证、部分失败这些和本地操作完全不同的失败模式，
 * 混进去会让 GitRepo 变成一个什么都干、什么都难测的上帝类。
 *
 * 但"完全不联网"又不满足需求。折中：网络操作独立成 [GitRemote]，
 * 同样受单线程 dispatcher 约束（见 LocalRepoViewModel），
 * 并且**所有网络失败都翻译成 [OpResult.Failed] 而不是抛异常** ——
 * 调用方是 UI，抛裸异常会直接 crash。
 *
 * ## 认证
 * GitHub 现在不接受账号密码。只有两种可用方式：
 *  - HTTPS + token 当用户名（密码留空或填 token），即 [UsernamePasswordCredentialsProvider]
 *  - SSH 密钥（本项目不支持，手机上管理私钥的体验太差）
 * 所以这里只做 HTTPS + token。
 */
/** 进度回调：给 UI 显示"正在接收对象 3/120"用，可为空 */
typealias Progress = (String) -> Unit

object GitRemote {

    /** 网络操作的超时（秒）。手机网络切基站/进电梯很常见，太小会频繁失败。 */
    private const val TIMEOUT_SECONDS = 30

    /**
     * clone 远端仓库到本地目录。
     *
     * @param targetDir 目标目录。要求**不存在或为空** ——
     *   非空目录上 clone 会失败或污染用户已有文件，这里提前挡住。
     * @param branch 指定分支/标签， 则用远端默认分支
     */
    fun clone(
        url: String,
        targetDir: File,
        token: String? = null,
        branch: String? = null,
        onProgress: Progress? = null,
    ): OpResult {
        val normalizedUrl = normalizeUrl(url)
            ?: return OpResult.Failed(
                "地址格式不正确。支持 https://… 、git@host:owner/repo，或 owner/repo 简写"
            )

        if (targetDir.exists()) {
            if (!targetDir.isDirectory) {
                return OpResult.Failed("目标路径已存在且不是目录：${targetDir.path}")
            }
            val children = targetDir.list()?.takeIf { it.isNotEmpty() }
            if (children != null) {
                // 刻意不自动清理：用户选的目录里可能有他自己的文件
                return OpResult.Failed("目标目录不是空的，请选一个空目录或新目录")
            }
        }

        return try {
            val cmd = Git.cloneRepository()
                .setURI(normalizedUrl)
                .setDirectory(targetDir)
                .setCloneAllBranches(true)
                .setTimeout(TIMEOUT_SECONDS)

            branch?.takeIf { it.isNotBlank() }?.let { cmd.setBranch(it) }
            credentialsFor(normalizedUrl, token)?.let { cmd.setCredentialsProvider(it) }
            onProgress?.let { cmd.setProgressMonitor(PmAdapter(it)) }

            cmd.call().use { git ->
                // repo.branch 在刚 clone 完时可能为 null（HEAD 还没解析成具体分支
                // 的短暂状态），所以直接从 HEAD 引用读，失败就当没有分支名
                val actualBranch = runCatching {
                    val head = git.repository.exactRef(Constants.HEAD)?.target
                    head?.let { org.eclipse.jgit.lib.Repository.shortenRefName(it.name) }
                }.getOrNull()
                OpResult.Done(
                    "已克隆到 ${targetDir.name}" +
                        (actualBranch?.takeIf { it.startsWith("refs/heads/") }
                            ?.removePrefix("refs/heads/")
                            ?.let { "，当前分支 $it" } ?: "")
                )
            }
        } catch (e: InvalidRemoteException) {
            deleteQuietly(targetDir)
            OpResult.Failed("仓库地址无效：${e.message}")
        } catch (e: TransportException) {
            deleteQuietly(targetDir)
            OpResult.Failed(translateTransportError(e))
        } catch (e: GitAPIException) {
            deleteQuietly(targetDir)
            OpResult.Failed("克隆失败：${e.message}")
        } catch (e: IOException) {
            deleteQuietly(targetDir)
            OpResult.Failed("读写失败：${e.message}")
        } catch (e: OutOfMemoryError) {
            // 手机上是真实风险：完整的大仓库历史能吃掉几个 G
            deleteQuietly(targetDir)
            OpResult.Failed("内存不足。这个仓库的历史数据太大，建议改用桌面端克隆")
        }
    }

    // ---------------------------------------------------------------- fetch

    /**
     * 拉取远端更新（不改工作区）。
     *
     * 和 pull 分开是有意的：fetch 永远安全（只更新远程跟踪分支），
     * 用户可以先看看远端有什么变化，再决定要不要 pull 进工作区。
     */
    fun fetch(
        repo: GitRepo,
        remote: String = "origin",
        token: String? = null,
        onProgress: Progress? = null,
    ): OpResult {
        val url = repo.remotes().firstOrNull { it.name == remote }?.url
            ?: return OpResult.Failed("没有配置远程仓库「$remote」，请先绑定")

        return try {
            repo.rawGit().fetch()
                .setRemote(remote)
                .setTimeout(TIMEOUT_SECONDS)
                .apply { credentialsFor(url, token)?.let { setCredentialsProvider(it) } }
                .apply { onProgress?.let { setProgressMonitor(PmAdapter(it)) } }
                .call()
                .let { result ->
                    val tracking = result.trackingRefUpdates.size
                    val msg = if (tracking == 0) {
                        "已是最新，没有新的提交"
                    } else {
                        "已获取 $tracking 个分支的更新"
                    }
                    OpResult.Done(msg)
                }
        } catch (e: TransportException) {
            OpResult.Failed(translateTransportError(e))
        } catch (e: GitAPIException) {
            OpResult.Failed("获取失败：${e.message}")
        } catch (e: IOException) {
            OpResult.Failed("读写失败：${e.message}")
        }
    }

    // ----------------------------------------------------------------- pull

    /**
     * 拉取并合并到当前分支。
     *
     * 冲突不在这里解决，直接把 [OpResult.Conflicts] 交给上层，
     * 复用 GitRepo 已有的冲突解决流程（和本地 merge 走同一套 UI）。
     */
    fun pull(
        repo: GitRepo,
        remote: String = "origin",
        token: String? = null,
        onProgress: Progress? = null,
    ): OpResult {
        val branch = repo.currentBranch()
            ?: return OpResult.Failed("当前处于游离 HEAD，无法 pull。请先切到一个分支")

        val url = repo.remotes().firstOrNull { it.name == remote }?.url
            ?: return OpResult.Failed("没有配置远程仓库「$remote」，请先绑定")

        return try {
            // 必须显式指定远端分支。
            // pull 的 setRemoteBranchName 指的是**远端**分支名，
            // 而本地 clone 出来的仓库未必配了 upstream ——
            // 只传 remote 时 JGit 会去查 branch.<name>.merge，
            // 查不到就什么都不合并，却返回"成功"（表现为"拉到最新了"但文件没变）。
            // 这里用同名分支作为合并源，并顺手把 upstream 补上。
            val remoteBranch = runCatching {
                repo.branches().firstOrNull { it.isCurrent }?.upstream
                    ?.substringAfter("$remote/", missingDelimiterValue = branch)
            }.getOrNull() ?: branch

            runCatching { repo.setUpstream(remote, branch) }

            val result = repo.rawGit().pull()
                .setRemote(remote)
                .setRemoteBranchName(remoteBranch)
                .setTimeout(TIMEOUT_SECONDS)
                .apply { credentialsFor(url, token)?.let { setCredentialsProvider(it) } }
                .apply { onProgress?.let { setProgressMonitor(PmAdapter(it)) } }
                .call()

            when (val merged = result.mergeResult?.mergeStatus) {
                null -> OpResult.Done("拉取完成")
                MergeResult.MergeStatus.ALREADY_UP_TO_DATE ->
                    OpResult.Done("已是最新")

                MergeResult.MergeStatus.FAST_FORWARD,
                MergeResult.MergeStatus.MERGED,
                -> OpResult.Done("已更新到最新")

                MergeResult.MergeStatus.CONFLICTING -> {
                    val files = repo.conflicts()
                    OpResult.Conflicts(
                        "拉取后有 ${files.size} 个文件冲突，需要手动解决",
                        files,
                    )
                }

                MergeResult.MergeStatus.FAILED ->
                    OpResult.Failed("合并失败，可能是本地有未提交的改动与新提交冲突")

                else ->
                    OpResult.Done("拉取完成（${merged.name}）")
            }
        } catch (e: TransportException) {
            OpResult.Failed(translateTransportError(e))
        } catch (e: GitAPIException) {
            OpResult.Failed("拉取失败：${e.message}")
        } catch (e: IOException) {
            OpResult.Failed("读写失败：${e.message}")
        }
    }

    // ----------------------------------------------------------------- push

    /**
     * 推送当前分支到远端。
     *
     * @param force 强制推送。只在用户明确选择时传 true ——
     *   它会覆盖远端历史，别人基于旧历史的工作会全部错乱。
     */
    fun push(
        repo: GitRepo,
        remote: String = "origin",
        token: String? = null,
        force: Boolean = false,
        setUpstream: Boolean = true,
        onProgress: Progress? = null,
    ): OpResult {
        val branch = repo.currentBranch()
            ?: return OpResult.Failed("当前处于游离 HEAD，无法推送。请先切到一个分支")

        val url = repo.remotes().firstOrNull { it.name == remote }?.url
            ?: return OpResult.Failed("没有配置远程仓库「$remote」，请先绑定")

        // 空仓库没有任何提交，推送会得到一个难懂的 "src refspec does not match"
        if (repo.status().head == null) {
            return OpResult.Failed("还没有任何提交，先提交一次再推送")
        }

        return try {
            repo.rawGit().push()
                .setRemote(remote)
                .setRefSpecs(RefSpec("refs/heads/$branch:refs/heads/$branch"))
                .setTimeout(TIMEOUT_SECONDS)
                .apply { credentialsFor(url, token)?.let { setCredentialsProvider(it) } }
                .apply { onProgress?.let { setProgressMonitor(PmAdapter(it)) } }
                .apply { if (force) setForce(true) }
                .call()
                .let { results ->
                    // call() 返回 Iterable<PushResult>，每个 PushResult 里有多个
                    // RemoteRefUpdate（一次可推多个 ref），所以要摊平再看状态
                    val updates = results.flatMap { it.remoteUpdates }
                    val rejected = updates.filter {
                        it.status != RemoteRefUpdate.Status.OK &&
                            it.status != RemoteRefUpdate.Status.UP_TO_DATE
                    }
                    if (rejected.isNotEmpty()) {
                        // 最典型的拒绝原因：远端有你本地没有的提交
                        val detail = rejected.joinToString("；") {
                            it.message?.trim()?.replace('\n', ' ') ?: it.status.name
                        }
                        OpResult.Failed("推送被拒绝：$detail。先 pull 合并远端改动再推送")
                    } else {
                        if (setUpstream) runCatching { repo.setUpstream(remote, branch) }
                        OpResult.Done("已推送到 $remote/$branch")
                    }
                }
        } catch (e: TransportException) {
            OpResult.Failed(translateTransportError(e))
        } catch (e: GitAPIException) {
            OpResult.Failed("推送失败：${e.message}")
        } catch (e: IOException) {
            OpResult.Failed("读写失败：${e.message}")
        }
    }

    /**
     * 删除远端分支。
     *
     * Git 协议里没有"删除分支"这个操作，它的实现是
     * **推送一个空的 refspec**：`push :refs/heads/foo`
     * 意思是"把远端的 refs/heads/foo 推成空"，也就是删掉它。
     *
     * ## 两道保护
     * 1. 默认分支不能删 —— GitHub 会直接拒绝，而且删掉会让仓库
     *    处于没有 HEAD 的怪异状态（克隆下来是空目录）。
     * 2. 当前所在分支不能删 —— 本地 HEAD 会指向一个不存在的远端分支，
     *    后续 push/pull 全部失败。这种"删完才发现自己踩了坑"的场景
     *    必须在操作前拦住。
     */
    fun deleteRemoteBranch(
        repo: GitRepo,
        branch: String,
        remote: String = "origin",
        token: String? = null,
    ): OpResult {
        val name = branch.trim().removePrefix("refs/heads/").removePrefix("$remote/")
        if (name.isBlank()) return OpResult.Failed("分支名不能为空")

        val url = repo.remotes().firstOrNull { it.name == remote }?.url
            ?: return OpResult.Failed("没有配置远程仓库「$remote」，请先绑定")

        val current = repo.currentBranch()
        if (name == current) {
            return OpResult.Failed("不能删除当前所在的分支「$name」，请先切到其他分支")
        }
        if (name in GitRepo.PROTECTED_BRANCHES) {
            return OpResult.Failed("「$name」是默认分支，不能删除远端分支。请先在 GitHub 上更换默认分支")
        }

        return try {
            repo.rawGit().push()
                .setRemote(remote)
                // 空 source = 删除该 ref
                .setRefSpecs(RefSpec(":refs/heads/$name"))
                .setTimeout(TIMEOUT_SECONDS)
                .apply { credentialsFor(url, token)?.let { setCredentialsProvider(it) } }
                .call()
                .let { results ->
                    val updates = results.flatMap { it.remoteUpdates }
                    val bad = updates.filter {
                        it.status != RemoteRefUpdate.Status.OK &&
                            it.status != RemoteRefUpdate.Status.UP_TO_DATE
                    }
                    if (bad.isNotEmpty()) {
                        val detail = bad.joinToString("；") {
                            it.message?.trim()?.replace('\n', ' ') ?: it.status.name
                        }
                        OpResult.Failed("删除失败：$detail")
                    } else {
                        OpResult.Done("已删除远端分支 $remote/$name")
                    }
                }
        } catch (e: TransportException) {
            OpResult.Failed(translateTransportError(e))
        } catch (e: GitAPIException) {
            OpResult.Failed("删除失败：${e.message}")
        } catch (e: IOException) {
            OpResult.Failed("删除失败：${e.message}")
        }
    }

    /**
     * 删除远端标签。
     *
     * 和删远端分支是同一套原理：Git 没有"删除 ref"这个操作，实际做法是
     * **推一个空的 refspec** —— `push :refs/tags/v1.0.0` 意思就是
     * "把远端的 refs/tags/v1.0.0 推成空"，也就是删掉它。
     * 它既不是 force push，也不会改写任何历史。
     *
     * 与分支的两点区别：
     * 1. 标签没有"当前所在"和"默认分支"的概念，所以没有那两道保护 ——
     *    删掉它不会让仓库结构坏掉，代价只是"这个版本号没了"。
     * 2. **远端本来就没有这个标签时，服务端不认为这是错误**：JGit 给出的
     *    状态是 [RemoteRefUpdate.Status.NON_EXISTING]（实测确认）。
     *    照搬 deleteRemoteBranch 的 `OK / UP_TO_DATE` 判断会把它当成失败，
     *    界面上就会冒出 "NON_EXISTING" 这种没人看得懂的英文状态名。
     *    这里按"成功（目标状态已达成）"处理，但消息要和真删掉区分开。
     *
     * ⚠ 在 GitHub 上，删掉被 Release 使用的标签会让那个 Release 变成草稿
     * （不会自动删除，也不会删附件）。这件事得由界面告诉用户，core 层只管删 ref。
     */
    fun deleteRemoteTag(
        repo: GitRepo,
        tag: String,
        remote: String = "origin",
        token: String? = null,
    ): OpResult {
        val name = tag.trim().removePrefix("refs/tags/").removePrefix("$remote/")
        if (name.isBlank()) return OpResult.Failed("标签名不能为空")

        val url = repo.remotes().firstOrNull { it.name == remote }?.url
            ?: return OpResult.Failed("没有配置远程仓库「$remote」，请先绑定")

        return try {
            repo.rawGit().push()
                .setRemote(remote)
                // 空 source = 删除该 ref
                .setRefSpecs(RefSpec(":refs/tags/$name"))
                .setTimeout(TIMEOUT_SECONDS)
                .apply { credentialsFor(url, token)?.let { setCredentialsProvider(it) } }
                .call()
                .let { results ->
                    val updates = results.flatMap { it.remoteUpdates }
                    val bad = updates.filter {
                        it.status != RemoteRefUpdate.Status.OK &&
                            it.status != RemoteRefUpdate.Status.UP_TO_DATE &&
                            it.status != RemoteRefUpdate.Status.NON_EXISTING
                    }
                    when {
                        bad.isNotEmpty() -> {
                            val detail = bad.joinToString("；") {
                                it.message?.trim()?.replace('\n', ' ') ?: it.status.name
                            }
                            OpResult.Failed("删除远端标签失败：$detail")
                        }
                        // 真的删掉了一个 ref：状态是 OK
                        updates.any { it.status == RemoteRefUpdate.Status.OK } ->
                            OpResult.Done("已删除远端标签 $remote/$name")
                        // NON_EXISTING（或服务端什么都没回）：远端本来就没有
                        else -> OpResult.Done("远端 $remote 本来就没有标签 $name")
                    }
                }
        } catch (e: TransportException) {
            OpResult.Failed(translateTransportError(e))
        } catch (e: GitAPIException) {
            OpResult.Failed("删除失败：${e.message}")
        } catch (e: IOException) {
            OpResult.Failed("删除失败：${e.message}")
        }
    }

    // ---------------------------------------------------------------- 工具

    /**
     * 已经带协议头的地址（交给 JGit 自己处理对应的 transport）。
     *
     * `//` 是可选的：`File.toURI()` 产生的是 `file:/path`（单斜杠，
     * 没有 authority 段），严格写成 `://` 会把它判成非法地址。
     * 手动输入的 `file:///path` 也要能过，所以两种都接受。
     */
    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    /** scp 风格的 SSH 地址：git@host:path */
    private val SCP_LIKE = Regex("^([A-Za-z0-9_.-]+)@([^:/]+):(.+)$")

    /**
     * 把用户填的仓库地址规范化。
     *
     * 接受几种常见写法：
     *  - `owner/repo`（GitHub 简写）→ `https://github.com/owner/repo`
     *  - `git@github.com:owner/repo.git` → 转成 HTTPS
     *    （本项目不支持 SSH 密钥，看到 SSH 地址必须转换，
     *      否则会卡在认证上并给出让人摸不着头脑的报错）
     *  - 已带协议的（`https://` / `http://` / `file://` …）原样保留，
     *    只去掉末尾多余的斜杠
     *
     * 为什么保留 `file://` 而不一律只认 http(s)：JGit 本身支持多种
     * transport，地址的合法性该由传输层判断，不该在这里硬编码白名单。
     * 硬编码的结果是"本地镜像/`git daemon` 都用不了"，
     * 而这类地址恰恰是没有网络时唯一的办法。
     *
     * @return 规范化后的地址，无法识别时返回 null
     */
    fun normalizeUrl(input: String): String? {
        val s = input.trim()
        if (s.isEmpty()) return null

        // scp 风格 SSH → HTTPS（必须在 SCHEME 判断之前：
        // git@host:path 没有 //，不会匹配 SCHEME）
        SCP_LIKE.find(s)?.let { m ->
            val user = m.groupValues[1]
            val host = m.groupValues[2]
            val path = m.groupValues[3].removeSuffix(".git")
            // 只转已知的托管站点：自建 git 服务器的 SSH 端口/路径
            // 无法可靠推断出 HTTPS 形式，转了反而弄坏地址
            if (user == "git" && host.contains("github.com")) {
                return "https://$host/$path"
            }
            return null
        }

        // 已带协议：原样保留，交给 JGit 的 transport 解析
        if (SCHEME.containsMatchIn(s)) {
            return s.removeSuffix("/")
        }

        // owner/repo 简写
        if (Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(s)) {
            return "https://github.com/$s"
        }

        return null
    }

    /**
     * 从远端地址推断 GitHub 的 owner/repo。
     *
     * 发布 release、上传附件都需要 owner/repo，而本地仓库只知道一个远端 URL。
     * 支持 HTTPS 与 scp 风格 SSH；非 github.com 的地址返回 null ——
     * 自建 Git 服务器的路径规则不可猜，猜错了会用错仓库（更糟）。
     *
     * @return (owner, repo)；不是 GitHub 地址或路径不足两段时返回 null
     */
    fun githubSlug(url: String?): Pair<String, String>? {
        val s = url?.trim().orEmpty()
        if (s.isEmpty()) return null

        val hostAndPath = when {
            s.startsWith("https://") || s.startsWith("http://") ->
                s.substringAfter("://")
            // scp 风格：git@github.com:owner/repo.git
            s.startsWith("git@") -> s.removePrefix("git@").replaceFirst(":", "/")
            else -> return null
        }
        val host = hostAndPath.substringBefore('/')
        if (!host.equals("github.com", ignoreCase = true) &&
            !host.equals("www.github.com", ignoreCase = true)
        ) {
            return null
        }
        // 去查询串/锚点，去掉 .git 后缀，空段过滤（防 https://github.com//a//b）
        val path = hostAndPath.substringAfter('/', "")
            .substringBefore('?')
            .substringBefore('#')
            .removeSuffix("/")
            .removeSuffix(".git")
        val parts = path.split('/').filter { it.isNotBlank() }
        if (parts.size < 2) return null
        return parts[0] to parts[1]
    }

    /**
     * 只对 GitHub 的 HTTPS 地址提供 token。
     *
     * 为什么要判断 host：token 是 GitHub 的凭据，
     * 发到别的服务器（比如用户自己搭的 Gitea、或者一个钓鱼地址）
     * 等于把 token 直接泄露出去。
     */
    private fun credentialsFor(url: String, token: String?): CredentialsProvider? {
        if (token.isNullOrBlank()) return null
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return null
        val isGitHub = host.equals("github.com", ignoreCase = true) ||
            host.endsWith(".github.com", ignoreCase = true)
        if (!isGitHub) return null
        // GitHub 的 HTTPS 认证：用户名随便填（习惯用 token 本身），密码填 token
        return UsernamePasswordCredentialsProvider(token, "")
    }

    /** 把 JGit 的英文异常翻成用户能看懂的中文 */
    private fun translateTransportError(e: TransportException): String {
        val raw = (e.cause?.message ?: e.message ?: "").lowercase()
        return when {
            "not authorized" in raw || "authentication" in raw || "401" in raw ->
                "认证失败：token 无效或已过期，也可能没有该仓库的访问权限"
            "403" in raw || "forbidden" in raw ->
                "没有权限：token 可能缺少必要的作用域（私有仓库需要 repo）"
            "not found" in raw || "404" in raw ->
                "仓库不存在，或你没有访问权限（私有仓库需要有权限的 token）"
            "unknownhost" in raw || "unable to resolve" in raw ->
                "无法解析域名，请检查网络或镜像设置"
            "timeout" in raw || "timed out" in raw ->
                "连接超时，请检查网络"
            "ssl" in raw || "certificate" in raw ->
                "TLS 握手失败，可能是代理或镜像的证书问题"
            "connection refused" in raw ->
                "连接被拒绝，代理或镜像地址可能不对"
            else -> "网络错误：${e.message}"
        }
    }

    /**
     * clone 失败后清理目标目录。
     *
     * JGit 会把半个仓库留在磁盘上（有 .git 但没有工作区文件），
     * 这个状态下打开会看到各种诡异的空仓库错误。
     * 只在**我们自己创建/确认是空的**目录上调用，不动用户已有内容。
     */
    private fun deleteQuietly(dir: File) {
        if (!dir.exists()) return
        runCatching {
            dir.listFiles()?.forEach {
                if (it.isDirectory) it.deleteRecursively() else it.delete()
            }
            dir.delete()
        }
    }

    /** 把 JGit 的 ProgressMonitor 转成一行文本回调 */
    private class PmAdapter(private val onProgress: Progress) : ProgressMonitor {
        private var lastEmit = 0L
        private var task = ""

        override fun start(totalTasks: Int) {}
        override fun beginTask(title: String?, totalWork: Int) {
            task = title.orEmpty()
        }

        override fun update(completed: Int) {
            // 限流：JGit 每收到一个对象就回调一次，
            // 不节流会把主线程刷爆（一个中等仓库几万个对象）
            val now = System.currentTimeMillis()
            if (now - lastEmit < 200) return
            lastEmit = now
            if (task.isNotBlank()) onProgress("$task $completed")
        }

        override fun endTask() {}
        override fun isCancelled(): Boolean = false
    }

    // -------------------------------------------------------------- 标签同步

    /**
     * 把本地标签推到远端。
     *
     * ## 为什么标签要单独推
     * `git push` 只推分支，标签不会跟着走 —— 这是新手最容易踩的坑：
     * 本地打了 v1.0.0、推送成功，然后去 GitHub 上看不到任何 Release 基础。
     * 所以标签页必须有一个显式的"推到远端"入口。
     *
     * 用一条覆盖全部标签的 refspec 一次性推送，比逐个 tag 推省往返；
     * 已存在的同名标签会被跳过（JGit 报 REJECTED_NONFASTFORWARD 之外的状态），
     * 这里统一按"已是最新"处理，因为用户意图是"让远端和本地一致"。
     *
     * @return 成功时 message 里带上推送数量，便于用户确认真的推了东西
     */
    fun pushTags(
        repo: GitRepo,
        remote: String = "origin",
        token: String? = null,
        onProgress: Progress? = null,
    ): OpResult {
        val url = repo.remotes().firstOrNull { it.name == remote }?.url
            ?: return OpResult.Failed("没有配置远程仓库「$remote」，请先绑定")

        val localTags = repo.tags()
        if (localTags.isEmpty()) {
            return OpResult.Failed("本地还没有标签。先在标签页新建一个（例如 v1.0.0）")
        }

        return try {
            val results = repo.rawGit().push()
                .setRemote(remote)
                .setRefSpecs(RefSpec("refs/tags/*:refs/tags/*"))
                .setTimeout(TIMEOUT_SECONDS)
                .apply { credentialsFor(url, token)?.let { setCredentialsProvider(it) } }
                .apply { onProgress?.let { setProgressMonitor(PmAdapter(it)) } }
                .call()

            val updates = results.flatMap { it.remoteUpdates }
            val rejected = updates.filter {
                it.status != RemoteRefUpdate.Status.OK &&
                    it.status != RemoteRefUpdate.Status.UP_TO_DATE
            }
            if (rejected.isNotEmpty()) {
                val detail = rejected.joinToString("；") {
                    it.message?.trim()?.replace('\n', ' ') ?: it.status.name
                }
                OpResult.Failed("有标签推送失败：$detail")
            } else {
                val pushed = updates.count { it.status == RemoteRefUpdate.Status.OK }
                OpResult.Done(
                    if (pushed == 0) "远端已是最新，没有需要推送的标签"
                    else "已推送 $pushed 个标签到 $remote"
                )
            }
        } catch (e: TransportException) {
            OpResult.Failed(translateTransportError(e))
        } catch (e: GitAPIException) {
            OpResult.Failed("推送标签失败：${e.message}")
        } catch (e: IOException) {
            OpResult.Failed("读写失败：${e.message}")
        }
    }

    /**
     * 从远端拉取标签到本地。
     *
     * 同样用覆盖全部标签的 refspec 批量拉。
     * 不用 fetch 的 setTagOpt(TagOpt.FETCH_TAGS)：那个会把标签一并拉下来，
     * 但 pull/fetch 顺手拉标签会让用户困惑"我没点拉标签怎么多了标签"，
     * 这里保持"只有点了才拉"的显式语义。
     */
    fun fetchTags(
        repo: GitRepo,
        remote: String = "origin",
        token: String? = null,
        onProgress: Progress? = null,
    ): OpResult {
        val url = repo.remotes().firstOrNull { it.name == remote }?.url
            ?: return OpResult.Failed("没有配置远程仓库「$remote」，请先绑定")

        val before = repo.tags().map { it.name }.toSet()
        return try {
            repo.rawGit().fetch()
                .setRemote(remote)
                .setRefSpecs(RefSpec("refs/tags/*:refs/tags/*"))
                .setTimeout(TIMEOUT_SECONDS)
                .apply { credentialsFor(url, token)?.let { setCredentialsProvider(it) } }
                .apply { onProgress?.let { setProgressMonitor(PmAdapter(it)) } }
                .call()

            val after = repo.tags().map { it.name }.toSet()
            val added = after - before
            OpResult.Done(
                if (added.isEmpty()) "没有新标签"
                else "已拉取 ${added.size} 个标签：${added.sorted().joinToString("、")}"
            )
        } catch (e: TransportException) {
            OpResult.Failed(translateTransportError(e))
        } catch (e: GitAPIException) {
            OpResult.Failed("拉取标签失败：${e.message}")
        } catch (e: IOException) {
            OpResult.Failed("读写失败：${e.message}")
        }
    }
}
