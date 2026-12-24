package com.gitmanager.git

import org.eclipse.jgit.api.ListBranchCommand
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.ResetCommand
import org.eclipse.jgit.api.Status
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.revwalk.RevTag
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.filter.PathFilter
import org.eclipse.jgit.util.io.DisabledOutputStream
import java.io.File
import java.io.IOException

/**
 * 一个本地仓库的封装。
 *
 * 设计要点：
 * 1. **线程不安全**：JGit 的 Repository/Git 对象不保证线程安全，
 *    所有调用必须串行（由 ViewModel 在单线程 dispatcher 上调用，见 LocalRepoViewModel）。
 * 2. **必须 close**：持有文件句柄与锁文件（index.lock）。泄漏会导致
 *    "index.lock exists" 的鬼故事，所以提供 [use] 语义。
 * 3. **本地操作优先**：clone/fetch/pull/push 放在 [GitRemote] 里，
 *    这里只提供它们需要的少量内部访问（见 [rawGit] / [setUpstream]）。
 *    保持这个边界是为了让 GitRepo 始终能在无网络环境下被完整测试。
 */
class GitRepo private constructor(
    private val git: Git,
    val workTree: File,
) : AutoCloseable {

    private val repo: Repository get() = git.repository

    companion object {
        /**
         * 应用内禁止删除的保护分支。
         *
         * 不做成可配置：删除 main 是典型的灾难性误操作，
         * 真需要删的场景（重建仓库）用命令行更合适。
         */
        val PROTECTED_BRANCHES = setOf("main", "master")

        /**
         * 许可证文件名查找顺序，与 GitHub 的识别顺序基本一致。
         * 大写在前：社区惯例是 LICENSE，小写 license 只是少数。
         */
        private val LICENSE_CANDIDATES = listOf(
            "LICENSE",
            "LICENSE.md",
            "LICENSE.txt",
            "COPYING",
            "COPYING.md",
            "COPYING.txt",
            "license",
        )

        /**
         * 多步操作开始前记录 HEAD 的自定义引用。
         *
         * 为什么不用 ORIG_HEAD：JGit 的 merge 只有在**成功**时才写 ORIG_HEAD，
         * 冲突时压根不写，导致"合并冲突 → 想中止"这条最需要它的路径拿不到回退点。
         */
        private const val PRE_OP_HEAD = "refs/gitmanager/pre-op-head"

        /**
         * 上次版本切换用的模式，用于让"撤销切换"按原来的方式还原。
         *
         * 存成 .git 下的普通文件而不是 ref：JGit 的 RefUpdate 只认对象 id，
         * 塞不下额外信息；而这个值又必须跨进程存活（应用可能被杀掉）。
         */
        private const val RESET_MODE_FILE = "gitmanager-last-reset-mode"


        /** 变基"继续"时最多推进多少步，纯防御性上限 */
        private const val MAX_REBASE_STEPS = 200

        /** 工作区 diff 的默认输出上限（字符数）。*/
        const val DEFAULT_WORKING_DIFF_LIMIT = 40_000

        /** 仓库根目录的标志：有 .git 就算 */
        fun isRepo(dir: File): Boolean =
            File(dir, Constants.DOT_GIT).isDirectory

        /**
         * 打开一个已有仓库，或创建一个新仓库。
         *
         * @param initIfNeeded 目录里没有 .git 时，是否执行 init
         */
        fun openOrInit(dir: File, initIfNeeded: Boolean = false): GitRepo {
            require(dir.isDirectory) { "不是一个目录：${dir.absolutePath}" }
            val dotGit = File(dir, Constants.DOT_GIT)
            val g: Git = if (dotGit.isDirectory) {
                Git.open(dir)
            } else {
                if (!initIfNeeded) throw IOException("目录里没有 .git：${dir.absolutePath}")
                Git.init().setDirectory(dir).call()
            }
            return GitRepo(g, dir).also { it.applyStorageSafeConfig() }
        }

        /**
         * 校验一个 .git 目录是否健康。
         *
         * 依据需求文档的三条边界规则，但**结论与文档不同**：
         * objects 为空不代表损坏 —— 刚 init 完必然是空的，这是合法新仓库。
         * 真正能判定损坏的是 HEAD / config 缺失。
         */
        fun inspect(dir: File): OpenResult {
            if (!dir.isDirectory) return OpenResult.NotARepo
            val dotGit = File(dir, Constants.DOT_GIT)
            if (!dotGit.isDirectory) return OpenResult.NotARepo

            val missing = buildList {
                if (!File(dotGit, "HEAD").isFile) add("HEAD")
                if (!File(dotGit, "config").isFile) add("config")
                // refs 在不同版本里可能是文件也可能是目录，只要有其一即可
                if (!File(dotGit, "refs").exists() && !File(dotGit, "packed-refs").isFile) {
                    add("refs")
                }
            }
            if (missing.isNotEmpty()) return OpenResult.Corrupt(missing)

            return try {
                openOrInit(dir).use { OpenResult.Ok(it.status()) }
            } catch (e: Exception) {
                OpenResult.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /**
     * 写入对 Android 外部存储友好的配置。
     *
     * `core.fileMode=false` 是必须的（已实测）：
     * 手机外部存储是 FUSE，不保留 POSIX 权限位。JGit 在 /sdcard 上
     * `File.setExecutable()` 直接返回 false，index 里记的是 644。
     * 这时如果仓库里有可执行文件（gradlew、.sh 脚本），
     * git 会认为 755→644 是"内容改动"，于是这些文件**永久显示为已修改**，
     * 用户怎么提交都消不掉。关掉 fileMode 比较则完全消除该问题（实测冲突数 1→0）。
     *
     * `core.autocrlf=false`：手机上的换行符不该被自动改写，
     * 否则跨平台仓库会出现"没动过的文件也显示已修改"。
     *
     * 这两个只在仓库配置里缺省时写入，不覆盖用户已有设置。
     */
    private fun applyStorageSafeConfig() {
        val cfg = repo.config
        // 注意：这里**不能**用「键不存在才写」的策略。
        // 实测 `git init` 默认就会写入 filemode = true，所以"不存在"永远不成立，
        // 直接跳过写入 —— 而 true 恰恰是 Android 外部存储上错的那个值。
        //
        // 所以只要值不是期望值就纠正。用户若真有需求（如 termux 里 rootfs 支持
        // 权限位），也可以在 App 外手动改回，下次打开时本函数不会覆盖正确值。
        if (cfg.getBoolean("core", null, "fileMode", false) != false) {
            cfg.setBoolean("core", null, "fileMode", false)
        }
        // autocrlf 在手机上不该自动改写换行符，否则跨平台仓库会出假 modified
        if (cfg.getString("core", null, "autocrlf") != "false") {
            cfg.setString("core", null, "autocrlf", "false")
        }
        // 只有内容真的变了才写盘，避免每次打开都 touch 配置文件
        (cfg as? org.eclipse.jgit.storage.file.FileBasedConfig)?.let { fcfg ->
            if (fcfg.isOutdated) fcfg.save()
        }
    }

    // ---------------------------------------------------------------- status

    /** 读取完整工作区状态 */
    fun status(): RepoStatus {
        val head = repo.resolve(Constants.HEAD)?.name
        val st: Status = git.status().call()

        // JGit 的 Status 集合语义（已实测，不要凭直觉猜）：
        //   added       索引新增（工作区存在）
        //   changed     索引已修改
        //   removed     **已暂存的删除**（工作区文件已不存在，索引里删了）
        //   missing     **未暂存的删除**（工作区没了，但索引里还在）
        //   modified    未暂存的修改
        //   untracked   未跟踪
        //   conflicting 冲突
        //
        // 最常见的错误是把 removed 当成"重命名"或忽略它 —— 那样用户
        // add 了删除之后界面上什么都没有，也提交不了。
        val files = mutableListOf<FileStatus>()

        // 冲突优先：用户必须先处理它
        st.conflicting.forEach {
            files += FileStatus(it, FileState.Conflicting, staged = false, hasUnstaged = true)
        }
        st.added.forEach { files += FileStatus(it, FileState.Added, staged = true) }
        st.changed.forEach {
            files += FileStatus(it, FileState.Modified, staged = true, hasUnstaged = it in st.modified)
        }
        st.removed.forEach { files += FileStatus(it, FileState.Deleted, staged = true) }
        st.modified.filter { it !in st.changed }.forEach {
            files += FileStatus(it, FileState.Modified, staged = false, hasUnstaged = true)
        }
        st.missing.forEach { files += FileStatus(it, FileState.Deleted, staged = false, hasUnstaged = true) }
        st.untracked.forEach { files += FileStatus(it, FileState.Untracked, staged = false) }

        // 同一路径可能同时出现在"已暂存"和"未暂存"两个集合里
        // （暂存后又改了）。合并成一条，staged 取并集、hasUnstaged 取并集，
        // 避免同一文件在列表里出现两次让用户困惑。
        val merged = files
            .groupBy { it.path }
            .map { (path, group) ->
                if (group.size == 1) group[0]
                else FileStatus(
                    path = path,
                    state = group.firstOrNull { it.state == FileState.Conflicting }?.state
                        ?: group[0].state,
                    staged = group.any { it.staged },
                    hasUnstaged = group.any { it.hasUnstaged },
                )
            }
            .sortedWith(compareBy({ it.state != FileState.Conflicting }, { it.path }))

        return RepoStatus(
            path = workTree.absolutePath,
            head = head,
            branch = currentBranch(),
            empty = head == null,
            files = merged,
        )
    }

    /** 当前分支名；游离 HEAD 返回 null（detached） */
    fun currentBranch(): String? = try {
        repo.branch
    } catch (e: IOException) {
        null
    }

    // ----------------------------------------------------------- stage / commit

    /**
     * 暂存指定路径。
     *
     * 特殊处理**已删除**的文件：`git.add()` 对工作区已不存在的文件
     * 只会报 "No such file"，必须用 `rm().setCached(true)` 把删除记进索引。
     * 这是新手最容易漏、且报错信息完全看不出原因的一步。
     */
    fun stage(paths: List<String>) {
        if (paths.isEmpty()) return
        val deleted = mutableListOf<String>()
        paths.forEach { p ->
            val f = File(workTree, p)
            if (!f.exists()) deleted += p else git.add().addFilepattern(p).call()
        }
        if (deleted.isNotEmpty()) {
            git.rm().setCached(true).apply { deleted.forEach { addFilepattern(it) } }.call()
        }
    }

    /** 暂存全部改动（含删除） */
    fun stageAll() {
        val st = status()
        val existing = st.files.filter { it.state != FileState.Deleted }.map { it.path }
        val deleted = st.files.filter { it.state == FileState.Deleted }.map { it.path }
        if (existing.isNotEmpty()) {
            git.add().addFilepattern(".").call()
        }
        if (deleted.isNotEmpty()) {
            git.rm().setCached(true).apply { deleted.forEach { addFilepattern(it) } }.call()
        }
    }

    /**
     * 取消暂存。
     *
     * 新仓库（没有任何提交）不能 `reset`（没有 HEAD 可 reset 到），
     * 必须用 `rm --cached` —— 否则会抛 "Ref HEAD cannot be resolved"。
     */
    fun unstage(paths: List<String>) {
        if (paths.isEmpty()) return
        if (repo.resolve(Constants.HEAD) == null) {
            // 5.13 的 RmCommand 只有单路径 API，不支持数组
            val rm = git.rm().setCached(true)
            paths.forEach { rm.addFilepattern(it) }
            rm.call()
        } else {
            paths.forEach {
                git.reset().addPath(it).call()
            }
        }
    }

    /**
     * 提交暂存区。
     *
     * @param name/email 提交身份。仓库没配 user.name/email 时，
     *   JGit 会抛 "Please tell me who you are"，所以显式传入。
     * @return 新提交的 sha
     */
    fun commit(message: String, name: String, email: String): String {
        require(message.isNotBlank()) { "提交信息不能为空" }
        val ident = PersonIdent(name, email)
        val cmd = git.commit()
            .setMessage(message)
            .setAuthor(ident)
            .setCommitter(ident)
        // 全新仓库允许空提交也没意义，直接交给 JGit 报错更有信息量
        val result = cmd.call()
        return result.id.name
    }

    // ------------------------------------------------------------------- log

    /**
     * 分页读取提交历史。
     *
     * 为什么要分页：手机上动辄上万 commit，一次性 RevWalk 全量解析
     * 会吃掉几十 MB 堆内存并卡住主线程（需求文档也提到这点）。
     *
     * @param skip 跳过多少条（已加载的条数）
     * @param limit 本次取多少条
     */
    fun log(skip: Int = 0, limit: Int = 30, rev: String? = null): List<CommitSummary> {
        val head = repo.resolve(rev ?: Constants.HEAD) ?: return emptyList()
        RevWalk(repo).use { walk ->
            walk.markStart(walk.parseCommit(head))
            val out = ArrayList<CommitSummary>(limit)
            var index = 0
            for (c in walk) {
                if (index >= skip + limit) break
                if (index >= skip) {
                    val ident = c.authorIdent
                    out += CommitSummary(
                        sha = c.name,
                        shortSha = c.name.take(7),
                        message = c.fullMessage.orEmpty(),
                        authorName = ident.name ?: "",
                        authorEmail = ident.emailAddress ?: "",
                        timeMillis = ident.`when`?.time ?: 0L,
                    )
                }
                index++
            }
            return out
        }
    }

    /** 某个提交改动了哪些文件 + 每个文件增删行数 */
    fun commitDetail(sha: String): CommitDetail? {
        val objId = repo.resolve(sha) ?: return null
        return RevWalk(repo).use { walk ->
            // parseCommit 只解析提交头，**不解析 tree**（commit.tree 为 null）。
            // 直接用会 NPE 在 CanonicalTreeParser.reset 里。必须显式 parseTree。
            val commit = walk.parseCommit(objId)
            walk.parseHeaders(commit)
            val commitTree = walk.parseTree(commit.tree)

            val summary = CommitSummary(
                sha = commit.name,
                shortSha = commit.name.take(7),
                message = commit.fullMessage.orEmpty(),
                authorName = commit.authorIdent.name ?: "",
                authorEmail = commit.authorIdent.emailAddress.orEmpty(),
                timeMillis = commit.authorIdent.`when`?.time ?: 0L,
            )
            val parent = commit.parents.firstOrNull()
            val parentTree = parent?.let { walk.parseHeaders(it); walk.parseTree(it.tree) }

            // 首个提交没有父：oldTree 用空 parser，等价于与空树比较
            val oldParser = CanonicalTreeParser().apply {
                if (parentTree != null) {
                    repo.newObjectReader().use { reset(it, parentTree) }
                }
            }
            val newParser = CanonicalTreeParser().apply {
                repo.newObjectReader().use { reset(it, commitTree) }
            }

            val formatter = DiffFormatter(DisabledOutputStream.INSTANCE).apply {
                setRepository(repo)
                isDetectRenames = true
            }
            val files = formatter.use { df ->
                df.scan(oldParser, newParser).map { entry ->
                    val (add, del, binary) = df.countLines(entry)
                    FileDiffStat(
                        // DELETE 时 newPath 是 /dev/null，要回退到 oldPath
                        path = if (entry.newPath != DiffEntry.DEV_NULL) entry.newPath
                        else entry.oldPath,
                        changeType = entry.changeType.toChangeType(),
                        additions = add,
                        deletions = del,
                        binary = binary,
                    )
                }
            }
            CommitDetail(summary, files)
        }
    }

    /**
     * 数一个 DiffEntry 的增删行数。
     *
     * 实现说明（踩过的坑）：
     * - **不能用 `computeDiff(oldPath, newPath)`**：那个重载是按工作区路径
     *   解析的，对历史提交完全无效（文件可能早被改名/删除）。
     * - 正确姿势是 `toFileHeader(entry)` 拿到差异块，再用 `toEditList()` 取编辑区间。
     * - 二进制文件没有行概念。用 `getPatchType()` 判，比 catch 异常可靠
     *   （5.13 的 computeDiff 对二进制返回空列表而不抛异常，会静默变成 0 行）。
     */
    private fun DiffFormatter.countLines(entry: DiffEntry): Triple<Int, Int, Boolean> {
        return try {
            val header = toFileHeader(entry)
            if (header.patchType != org.eclipse.jgit.patch.FileHeader.PatchType.UNIFIED) {
                // BINARY / GIT_BINARY：不是文本，没有行数
                return Triple(0, 0, true)
            }
            var add = 0
            var del = 0
            for (e in header.toEditList()) {
                add += e.lengthB
                del += e.lengthA
            }
            Triple(add, del, false)
        } catch (e: Exception) {
            Triple(0, 0, false)
        }
    }

    private fun DiffEntry.ChangeType.toChangeType(): ChangeType = when (this) {
        DiffEntry.ChangeType.ADD -> ChangeType.Added
        DiffEntry.ChangeType.MODIFY -> ChangeType.Modified
        DiffEntry.ChangeType.DELETE -> ChangeType.Deleted
        DiffEntry.ChangeType.RENAME -> ChangeType.Renamed
        DiffEntry.ChangeType.COPY -> ChangeType.Copied
    }

    /**
     * 工作区里**尚未提交**的改动（unified diff 文本，包含已暂存与未暂存）。
     *
     * 口径是「工作区 vs HEAD」：已暂存的新增、已改未暂存、已删除都能看到。
     * **未跟踪的新文件不在里面** —— 要看 [status] 的 `state=Untracked`。
     *
     * 为什么不带未跟踪文件：把工作区所有文件按"新增"展开，
     * 一个没配好 .gitignore 的仓库（build/、node_modules/）会瞬间
     * 输出几十万行，把调用方的上下文直接撑爆。
     *
     * 实现说明（踩过的坑）：
     * - 不能用 `git.diff()`（JGit 的 DiffCommand）。它默认比的是
     *   **index ↔ 工作区**（等价 `git diff`），看不到已暂存的新增文件；
     *   要 `setCached(true)` 才是 HEAD ↔ index，看不到未暂存改动。
     *   要的是两者合起来的"vs HEAD"，只能自己用 DiffFormatter 比。
     * - 扫完再按 status 里**已跟踪**的路径过滤，顺手把忽略/未跟踪的排掉。
     *
     * @param path 只看某个文件（相对仓库根）， = 全部
     * @param maxChars 输出上限；超了就截断并在 [WorkingDiff.truncated] 标出
     */
    fun workingDiff(path: String? = null, maxChars: Int = DEFAULT_WORKING_DIFF_LIMIT): WorkingDiff {
        val st = status()
        // 空仓库（还不够一次提交）：没有 HEAD 可比
        if (st.head == null) return WorkingDiff("", truncated = false)

        // 只保留已跟踪且有改动的路径 —— 未跟踪的留给 status
        val tracked = st.files.filter { it.state != FileState.Untracked }.map { it.path }.toSet()
        if (tracked.isEmpty()) return WorkingDiff("", truncated = false)

        val headTree = repo.resolve("HEAD^{tree}") ?: return WorkingDiff("", truncated = false)
        val oldParser = CanonicalTreeParser().apply {
            repo.newObjectReader().use { reset(it, headTree) }
        }

        val out = BoundedOutputStream(maxChars)
        DiffFormatter(out).apply {
            setRepository(repo)
            isDetectRenames = true
        }.use { df ->
            df.scan(oldParser, FileTreeIterator(repo))
                .filter { e -> e.newPath in tracked || e.oldPath in tracked }
                .filter { e -> path == null || e.newPath == path || e.oldPath == path }
                .forEach { df.format(it) }
        }
        return WorkingDiff(out.text(), out.truncated)
    }

    /**
     * 有上限的输出流。
     *
     * 先用 ByteArrayOutputStream 收齐再截断是不行的：超大的 diff
     * 在"收齐"那一步就已经把内存吃掉了几百 MB。这里到上限就丢弃后续字节。
     */
    private class BoundedOutputStream(private val limit: Int) : java.io.OutputStream() {
        private val buf = java.io.ByteArrayOutputStream()
        var truncated: Boolean = false
            private set

        override fun write(b: Int) {
            if (buf.size() >= limit) { truncated = true; return }
            buf.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            val room = limit - buf.size()
            if (room <= 0) { truncated = true; return }
            if (len > room) {
                buf.write(b, off, room)
                truncated = true
            } else {
                buf.write(b, off, len)
            }
        }

        /**
         * 截断点可能正好切在一个 UTF-8 多字节字符中间，
         * 直接 decode 会在末尾留一个替换符（U+FFFD）—— 不影响阅读。
         */
        fun text(): String = buf.toString("UTF-8")
    }

    /** 读某个文件在某个提交里的内容（用于 diff 查看） */
    fun fileAtCommit(sha: String, path: String): String? {
        val objId = repo.resolve(sha) ?: return null
        // 用 use 的返回值而不是在 lambda 里 return ——
        // 非局部 return 会让编译器判定后续语句不可达（且很难看出真实意图）
        return RevWalk(repo).use { walk ->
            val commit = walk.parseCommit(objId)
            val treeWalk = org.eclipse.jgit.treewalk.TreeWalk.forPath(repo, path, commit.tree)
            if (treeWalk == null) {
                null
            } else {
                treeWalk.use { tw ->
                    val loader = repo.open(tw.getObjectId(0))
                    String(loader.bytes, Charsets.UTF_8)
                }
            }
        }
    }


    // ============================================================== 二期：分支

    /**
     * 列出所有分支（本地 + 远程）。
     *
     * "当前分支"的判断不能只比分支名字符串：游离 HEAD 时 `repo.branch`
     * 返回的是 commit sha，与任何分支名都不相等，正好可以判为"无当前分支"。
     * 这里改成比对 refs/heads/X 的完整引用，语义更明确。
     */
    fun branches(): List<BranchInfo> {
        val headTarget = runCatching { repo.exactRef(Constants.HEAD)?.target?.name }.getOrNull()
        val refs = git.branchList().setListMode(ListBranchCommand.ListMode.ALL).call()

        return refs.mapNotNull { ref ->
            val full = ref.name
            val isRemote = full.startsWith(Constants.R_REMOTES)
            val short = when {
                full.startsWith(Constants.R_HEADS) -> full.removePrefix(Constants.R_HEADS)
                full.startsWith(Constants.R_REMOTES) -> full.removePrefix(Constants.R_REMOTES)
                else -> full
            }
            val sha = ref.objectId?.name ?: return@mapNotNull null

            // 远程分支不参与 ahead/behind 计算（它没有"上游"概念）
            val upstream = if (isRemote) null else trackingBranchOf(short)
            val (ahead, behind) = if (upstream != null) countAheadBehind(short, upstream) else 0 to 0

            BranchInfo(
                name = short,
                isRemote = isRemote,
                isCurrent = !isRemote && full == headTarget,
                sha = sha,
                upstream = upstream,
                ahead = ahead,
                behind = behind,
            )
        }.sortedWith(compareBy({ it.isRemote }, { it.name }))
    }

    /**
     * 读取本地分支的上游分支全名。
     *
     * JGit 没有直接给"上游分支"的便捷方法，要读 branch.<name>.remote/merge。
     * 注意 BranchConfig 的构造签名是 (Config, String)，不是 (Repository)。
     */
    private fun trackingBranchOf(branch: String): String? = runCatching {
        val cfg = org.eclipse.jgit.lib.BranchConfig(repo.config, branch)
        // 返回形如 refs/remotes/origin/main，转成 origin/main 便于展示
        cfg.trackingBranch?.removePrefix(Constants.R_REMOTES)
    }.getOrNull()

    /** 领先/落后提交数。用 RevWalkUtils.count，5.13 没有 RevWalk.counting */
    private fun countAheadBehind(local: String, upstream: String): Pair<Int, Int> = runCatching {
        val localId = repo.resolve(local) ?: return 0 to 0
        val upId = repo.resolve(upstream) ?: return 0 to 0
        RevWalk(repo).use { walk ->
            val localCommit = walk.parseCommit(localId)
            val upCommit = walk.parseCommit(upId)
            val ahead = org.eclipse.jgit.revwalk.RevWalkUtils.count(walk, localCommit, upCommit)
            val behind = org.eclipse.jgit.revwalk.RevWalkUtils.count(walk, upCommit, localCommit)
            ahead to behind
        }
    }.getOrDefault(0 to 0)

    /**
     * 新建分支。
     *
     * @param checkout 创建后是否立即切换过去
     * @param startPoint 起点（分支名或 sha）； 表示从当前 HEAD 拉出
     */
    fun createBranch(name: String, startPoint: String? = null, checkout: Boolean = true): BranchInfo {
        val clean = validateBranchName(name)
        if (checkout) {
            val cmd = git.checkout().setName(clean).setCreateBranch(true)
            if (startPoint != null) cmd.setStartPoint(startPoint)
            cmd.call()
        } else {
            val cmd = git.branchCreate().setName(clean)
            if (startPoint != null) cmd.setStartPoint(startPoint)
            cmd.call()
        }
        return branches().first { it.name == clean }
    }

    /**
     * 切换分支。
     *
     * 故意不提供默认 force：工作区有改动时 JGit 会抛 CheckoutConflictException，
     * 这是正确的防护 —— 应该让用户选择先储藏还是丢弃，而不是我们替他丢。
     */
    fun checkout(name: String) {
        require(name.isNotBlank()) { "分支名不能为空" }
        git.checkout().setName(name).call()
    }

    /**
     * 删除本地分支。
     *
     * 三重保护：
     *  1. main/master 一律拒绝 —— 不可逆操作，误删代价极高
     *  2. 不能删当前分支（JGit 也有这个检查，提前拦能给出更清楚的中文提示）
     *  3. 未合并的分支默认拒绝（JGit 抛 NotMergedException），force 才强删
     */
    fun deleteBranch(name: String, force: Boolean = false) {
        require(name.isNotBlank()) { "分支名不能为空" }
        require(name !in PROTECTED_BRANCHES) { "$name 是主分支，应用内不允许删除" }
        require(currentBranch() != name) { "不能删除当前所在的分支" }
        git.branchDelete().setBranchNames(name).setForce(force).call()
    }

    /** 重命名分支。oldName 传 null 表示重命名当前分支 */
    fun renameBranch(newName: String, oldName: String? = null) {
        val clean = validateBranchName(newName)
        val cmd = git.branchRename().setNewName(clean)
        if (oldName != null) cmd.setOldName(oldName)
        cmd.call()
    }

    /** 分支名的基础校验。更细的规则（如不能以 - 开头）交给 JGit 抛异常 */
    private fun validateBranchName(name: String): String {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "分支名不能为空" }
        require(!clean.contains(' ')) { "分支名不能包含空格" }
        require(!clean.contains("..")) { "分支名不能包含 .." }
        require(!clean.endsWith(".lock")) { "分支名不能以 .lock 结尾" }
        return clean
    }

    // ============================================================== 二期：标签

    /**
     * 列出所有标签。
     *
     * 区分轻量标签与附注标签：附注标签 peel 后 peeledObjectId 非空。
     * 界面上要标出来，因为推送时附注标签带说明、轻量标签只是指针。
     */
    fun tags(): List<TagInfo> {
        val refs = git.tagList().call()
        return refs.mapNotNull { ref ->
            val name = ref.name.removePrefix(Constants.R_TAGS)
            // 判断附注标签：看 ref 直接指向的对象类型是不是 tag(4)。
            // 不能用 "peel 后有没有 peeledObjectId" —— 轻量标签 peel 也会给出 commit。
            val annotated = runCatching {
                repo.open(ref.objectId).type == Constants.OBJ_TAG
            }.getOrDefault(false)
            // 关键：tagList() 返回的 Ref 里 peeledObjectId 恒为 null（未实际 peel），
            // 所以附注标签的 objectId 是 tag 对象本身，不是它指向的 commit。
            // 必须自己 peel 一次，否则展示的 sha 是错的、拿它当 target 也会失败。
            val targetId = if (annotated) {
                runCatching { repo.peel(ref).peeledObjectId }.getOrNull()
            } else {
                ref.objectId
            } ?: return@mapNotNull null
            val message = if (annotated) {
                runCatching {
                    RevWalk(repo).use { w -> w.parseTag(ref.objectId)?.fullMessage?.trim() }
                }.getOrNull()
            } else null
            TagInfo(name = name, sha = targetId.name, annotated = annotated, message = message)
        }.sortedByDescending { it.name }
    }

    /**
     * 新建标签。
     *
     * 默认建附注标签：发版本（v1.0.0）需要记录打标签人和时间，
     * 轻量标签只是个指针，出了事无法追溯是谁打的。
     */
    fun createTag(
        name: String,
        message: String? = null,
        target: String? = null,
        annotated: Boolean = true,
        authorName: String? = null,
        authorEmail: String? = null,
    ) {
        require(name.isNotBlank()) { "标签名不能为空" }
        val cmd = git.tag().setName(name.trim())
        if (!target.isNullOrBlank()) {
            val oid = repo.resolve(target) ?: throw IllegalStateException("找不到提交 $target")
            // TagCommand.setObjectId 要 RevObject，不能直接传 ObjectId
            cmd.setObjectId(RevWalk(repo).use { it.parseAny(oid) })
        }
        // 必须显式声明两种模式：不调 setAnnotated(false) 时，
        // 若仓库配置了 tag.gpgSign 或 JGit 走了附注分支，轻量标签会变成 tag 对象
        cmd.setAnnotated(annotated)
        if (annotated) {
            cmd.setMessage(message?.ifBlank { name } ?: name)
            if (!authorName.isNullOrBlank() && !authorEmail.isNullOrBlank()) {
                cmd.setTagger(PersonIdent(authorName, authorEmail))
            }
        }
        cmd.call()
    }

    /** 删除标签。不可逆，界面需二次确认 */
    fun deleteTag(name: String) {
        require(name.isNotBlank()) { "标签名不能为空" }
        git.tagDelete().setTags(name).call()
    }

    // ============================================================== 二期：储藏

    /** 列出储藏。stash@{0} 是最新一条 */
    fun stashList(): List<StashEntry> = runCatching {
        git.stashList().call().mapIndexed { i, commit ->
            StashEntry(index = i, message = commit.fullMessage.orEmpty().trim(), sha = commit.name)
        }
    }.getOrDefault(emptyList())

    /**
     * 储藏当前改动，工作区恢复干净。
     *
     * @param includeUntracked 连未跟踪文件一起储藏。默认 true：
     *   用户说"先存一下"通常包含刚写的新文件；漏掉它们会导致
     *   "储藏了但切分支仍然被拦"。
     * @return 没有可储藏内容（或空仓库无 HEAD）时返回 false
     */
    fun stash(message: String? = null, includeUntracked: Boolean = true): Boolean {
        val cmd = git.stashCreate().setIncludeUntracked(includeUntracked)
        if (!message.isNullOrBlank()) cmd.setWorkingDirectoryMessage(message)
        return runCatching { cmd.call() }.getOrNull() != null
    }

    /**
     * 应用储藏（保留记录）。
     *
     * `setRestoreUntracked` 在 5.13 返回 void，不能链式调用 ——
     * 写成 `git.stashApply().setStashRef(x).setRestoreUntracked(true)` 编译不过。
     */
    fun stashApply(index: Int = 0) {
        val cmd = git.stashApply().setStashRef("stash@{$index}")
        runCatching { cmd.setRestoreUntracked(true) }
        cmd.call()
    }

    /** 应用并从列表移除 */
    fun stashPop(index: Int = 0) {
        stashApply(index)
        git.stashDrop().setStashRef(index).call()
    }

    /** 丢弃一条储藏（不可恢复） */
    fun stashDrop(index: Int = 0) {
        git.stashDrop().setStashRef(index).call()
    }

    // ============================================================== 二期：远程

    /** 列出已配置的远程地址 */
    fun remotes(): List<RemoteInfo> =
        repo.config.getSubsections("remote").map { name ->
            RemoteInfo(name = name, url = repo.config.getString("remote", name, "url").orEmpty())
        }.sortedBy { it.name }

    /** 添加或修改远程地址 */
    fun setRemote(name: String, url: String) {
        require(name.isNotBlank()) { "远程名不能为空" }
        require(url.isNotBlank()) { "地址不能为空" }
        val cfg = repo.config
        cfg.setString("remote", name, "url", url.trim())
        // 没有 fetch 配置的话 JGit 无法识别远程分支，补一个标准的
        if (cfg.getString("remote", name, "fetch") == null) {
            cfg.setString("remote", name, "fetch",
                "+refs/heads/*:refs/remotes/$name/*")
        }
        cfg.save()
    }

    /** 删除远程配置（不动本地分支，也不联网） */
    fun removeRemote(name: String) {
        require(name.isNotBlank()) { "远程名不能为空" }
        val cfg = repo.config
        cfg.unsetSection("remote", name)
        // 顺手清掉该远程的追踪分支配置，否则 branch list 会留下悬空引用
        cfg.getSubsections("branch").forEach { b ->
            if (cfg.getString("branch", b, "remote") == name) {
                cfg.unset("branch", b, "remote")
                cfg.unset("branch", b, "merge")
            }
        }
        cfg.save()
    }


    // ============================================================== 二期：.gitignore

    /**
     * 写入一份按项目类型定制的 .gitignore。
     *
     * 为什么必须有这个：手机仓库最常见的用法是"导入一个 Android 工程"，
     * 没有 .gitignore 时 build/、.gradle/、.idea/ 会全部变成未跟踪文件，
     * 改动列表直接上千条，功能等于废掉。
     *
     * @param append 已有 .gitignore 时是追加还是覆盖。默认追加，
     *   覆盖会抹掉用户自己写的规则。
     * @return 实际写入的规则条数
     */
    fun writeGitignore(profile: IgnoreProfile, append: Boolean = true): Int {
        val file = File(workTree, ".gitignore")
        val rules = ignoreRulesFor(profile)
        val header = "# 由 GitManager 生成的 ${profile.label} 忽略规则\n"

        val existing = if (file.exists()) file.readText() else ""
        val toAdd = rules.filter { rule ->
            // 逐行判断，避免重复追加同一条规则
            existing.lineSequence().none { it.trim() == rule }
        }
        if (toAdd.isEmpty()) return 0

        val body = buildString {
            if (existing.isNotBlank()) {
                append(existing.trimEnd())
                append("\n\n")
            } else {
                append(header)
            }
            toAdd.forEach { append(it); append("\n") }
        }
        val content = if (append || existing.isBlank()) body else header + rules.joinToString("\n", postfix = "\n")
        file.writeText(content)
        return toAdd.size
    }

    /** 是否已经存在 .gitignore */
    fun hasGitignore(): Boolean = File(workTree, ".gitignore").exists()

    /**
     * 写入 / 覆盖 LICENSE 文件，返回实际写入的文件名。
     *
     * 现有 LICENSE 一律覆盖：许可证不是"追加"关系，一个仓库同时挂着
     * MIT 和 GPL 两份全文，法律上是自相矛盾的。要换许可证就是替换。
     *
     * 文件名保留仓库里已有的那个（LICENSE / LICENSE.md / LICENSE.txt / COPYING），
     * 不要贸然新建一个 LICENSE 然后留下旧的 —— 那样会真的出现两份。
     */
    fun writeLicense(content: String): String {
        require(content.isNotBlank()) { "许可证内容为空" }

        val existing = LICENSE_CANDIDATES.firstOrNull { File(workTree, it).exists() }
        val fileName = existing ?: "LICENSE"
        val file = File(workTree, fileName)

        // 统一 LF：CRLF 在 git diff 里会把整份文件标成改动
        file.writeText(content.replace("\r\n", "\n").let {
            if (it.endsWith("\n")) it else it + "\n"
        })
        return fileName
    }

    /** 当前仓库里的许可证文件名，没有则 null。*/
    fun licenseFileName(): String? =
        LICENSE_CANDIDATES.firstOrNull { File(workTree, it).exists() }

    private fun ignoreRulesFor(profile: IgnoreProfile): List<String> = when (profile) {
        IgnoreProfile.Android -> listOf(
            "*.iml", ".gradle/", "local.properties", ".idea/", ".DS_Store",
            "build/", "captures/", ".externalNativeBuild/", ".cxx/",
            "*.apk", "*.aab", "*.ap_", "*.dex", "output.json",
        )
        IgnoreProfile.Node -> listOf(
            "node_modules/", "dist/", "build/", ".env", ".env.local",
            "npm-debug.log*", "yarn-error.log*", ".DS_Store", "*.log",
        )
        IgnoreProfile.Python -> listOf(
            "__pycache__/", "*.py[cod]", ".venv/", "venv/", "*.egg-info/",
            ".pytest_cache/", ".mypy_cache/", ".DS_Store",
        )
        IgnoreProfile.Minimal -> listOf(
            ".DS_Store", "Thumbs.db", "*.log", "*.tmp", "*.swp",
        )
    }

    // ============================================================== 二期：重建

    /**
     * 重建仓库：删掉损坏的 .git 后重新 init。
     *
     * 这是**破坏性**操作，调用方必须二次确认。
     * 只删 .git 目录，工作区文件一个不动 —— 用户最怕的是"修仓库把代码搞没了"。
     *
     * @return 重建后的新实例
     */
    fun reinit(): GitRepo {
        val gitDir = File(workTree, Constants.DOT_GIT)
        if (gitDir.exists()) {
            // 先关掉自己持有的句柄，否则 Windows/部分文件系统上删不掉
            runCatching { close() }
            if (!gitDir.deleteRecursively()) {
                throw IllegalStateException("无法删除 .git 目录，可能有文件被占用")
            }
        }
        return openOrInit(workTree, initIfNeeded = true)
    }


    // ========================================================== 三期：仓库状态

    /**
     * 当前仓库处在什么操作状态。
     *
     * 判断顺序有讲究：先看 git 自己的 rebase 目录/状态，
     * 再看索引里有没有未合并路径。顺序反了会把"变基中且有冲突"
     * 误报成普通冲突，导致界面上缺少"继续/中止变基"的入口。
     */
    fun operation(): RepoOperation {
        val state = runCatching { repo.repositoryState }.getOrNull()
        return when (state) {
            org.eclipse.jgit.lib.RepositoryState.MERGING,
            org.eclipse.jgit.lib.RepositoryState.MERGING_RESOLVED -> RepoOperation.Merging
            org.eclipse.jgit.lib.RepositoryState.REBASING,
            org.eclipse.jgit.lib.RepositoryState.REBASING_INTERACTIVE,
            org.eclipse.jgit.lib.RepositoryState.REBASING_MERGE,
            org.eclipse.jgit.lib.RepositoryState.REBASING_REBASING -> RepoOperation.Rebasing
            org.eclipse.jgit.lib.RepositoryState.CHERRY_PICKING,
            org.eclipse.jgit.lib.RepositoryState.CHERRY_PICKING_RESOLVED -> RepoOperation.CherryPicking
            else -> if (conflicts().isNotEmpty()) RepoOperation.ConflictsPending else RepoOperation.None
        }
    }

    /**
     * 列出所有未合并（冲突）的路径。
     *
     * 用 DirCache 直接看 stage 1/2/3，而不是解析 status ——
     * status 只告诉"这个文件冲突"，但解决冲突时需要知道哪几侧存在。
     */
    fun conflicts(): List<ConflictFile> {
        val dc = runCatching { repo.readDirCache() }.getOrNull() ?: return emptyList()
        val map = LinkedHashMap<String, MutableSet<Int>>()
        for (i in 0 until dc.entryCount) {
            val e = dc.getEntry(i)
            if (e.stage != 0) {
                map.getOrPut(e.pathString) { mutableSetOf() }.add(e.stage)
            }
        }
        return map.map { (path, stages) ->
            ConflictFile(
                path = path,
                hasOurs = stages.contains(2),
                hasTheirs = stages.contains(3),
            )
        }.sortedBy { it.path }
    }

    // ============================================================== 三期：合并

    /**
     * 把 [branch] 合并进当前分支。
     *
     * @param noFastForward 强制生成合并提交（团队仓库常用，保留分支痕迹）
     * @param squash 只把改动放进工作区，不产生合并提交
     */
    fun merge(branch: String, noFastForward: Boolean = false, squash: Boolean = false): OpResult {
        require(branch.isNotBlank()) { "分支名不能为空" }
        // 合并冲突时 JGit 不写 ORIG_HEAD（只有成功才写），
        // 所以自己记一份"合并前的 HEAD"，中止时才有地方可回。
        recordPreOperationHead()
        val cmd = git.merge().include(repo.resolve(branch))
        cmd.setFastForward(
            if (noFastForward) org.eclipse.jgit.api.MergeCommand.FastForwardMode.NO_FF
            else org.eclipse.jgit.api.MergeCommand.FastForwardMode.FF
        )
        if (squash) cmd.setSquash(true)

        val result = cmd.call()
        return when (result.mergeStatus) {
            org.eclipse.jgit.api.MergeResult.MergeStatus.ALREADY_UP_TO_DATE ->
                OpResult.Done("已经是最新的，无需合并")

            org.eclipse.jgit.api.MergeResult.MergeStatus.FAST_FORWARD ->
                OpResult.Done("已快进合并到 ${result.newHead?.name?.take(7) ?: branch}")

            org.eclipse.jgit.api.MergeResult.MergeStatus.MERGED,
            org.eclipse.jgit.api.MergeResult.MergeStatus.MERGED_NOT_COMMITTED ->
                OpResult.Done("合并完成")

            org.eclipse.jgit.api.MergeResult.MergeStatus.MERGED_SQUASHED,
            org.eclipse.jgit.api.MergeResult.MergeStatus.MERGED_SQUASHED_NOT_COMMITTED,
            org.eclipse.jgit.api.MergeResult.MergeStatus.FAST_FORWARD_SQUASHED ->
                OpResult.Done("已合并改动到工作区（未提交），请检查后提交")

            org.eclipse.jgit.api.MergeResult.MergeStatus.CONFLICTING -> {
                val list = conflicts()
                OpResult.Conflicts("合并有 ${list.size} 个文件冲突", list)
            }

            org.eclipse.jgit.api.MergeResult.MergeStatus.CHECKOUT_CONFLICT ->
                OpResult.Failed("工作区有改动会被覆盖，请先储藏或提交")

            org.eclipse.jgit.api.MergeResult.MergeStatus.FAILED ->
                OpResult.Failed("合并失败：${result.toString().take(200)}")

            org.eclipse.jgit.api.MergeResult.MergeStatus.ABORTED -> OpResult.Failed("合并被中止")

            org.eclipse.jgit.api.MergeResult.MergeStatus.NOT_SUPPORTED ->
                OpResult.Failed("当前仓库状态不支持合并")
        }
    }

    /**
     * 中止合并，回到合并前。
     *
     * 用 ORIG_HEAD 硬回退 —— 这是 git merge --abort 的等价做法。
     * 注意它会丢弃解决冲突过程中做的修改，所以界面必须二次确认。
     */
    fun mergeAbort() {
        // 优先用自己记录的合并前 HEAD；退化到 ORIG_HEAD 兼容成功合并的场景
        val target = repo.resolve(PRE_OP_HEAD)
            ?: repo.resolve("ORIG_HEAD")
            ?: throw IllegalStateException("找不到合并前的记录，无法中止")
        git.reset().setMode(ResetCommand.ResetType.HARD).setRef(target.name).call()
        clearPreOperationHead()
    }

    /** 记录多步操作开始前的 HEAD，用于中止时回退 */
    private fun recordPreOperationHead() {
        val head = repo.exactRef(Constants.HEAD)?.objectId ?: return
        val refUpdate = repo.updateRef(PRE_OP_HEAD)
        refUpdate.setNewObjectId(head)
        refUpdate.setForceUpdate(true)
        refUpdate.update()
    }

    /** 操作前记录的 HEAD sha；没有记录时返回 null */
    private fun preOperationHeadSha(): String? =
        runCatching { repo.resolve(PRE_OP_HEAD)?.name }.getOrNull()

    /**
     * 清掉操作前 HEAD 的记录。
     *
     * 必须给 RefUpdate 指定 expectedOldObjectId：只调 delete() 而不告诉它
     * "该 ref 现在是什么"，JGit 在部分情况下会跳过实际删除，
     * 表现为撤销过一次之后 canUndoReset() 仍然为 true。
     */
    private fun clearPreOperationHead() {
        clearResetMode()
        runCatching {
            val current = repo.exactRef(PRE_OP_HEAD) ?: return
            val update = repo.updateRef(PRE_OP_HEAD)
            update.setExpectedOldObjectId(current.objectId)
            update.isForceUpdate = true
            update.delete()
        }
    }

    /** 记下本次 reset 的模式，供 undoReset 按同样方式还原 */
    private fun writeResetMode(mode: ResetMode) {
        runCatching { File(repo.directory, RESET_MODE_FILE).writeText(mode.name) }
    }

    /**
     * 读取上次 reset 的模式。
     *
     * 读不到（老版本写的记录、文件被删、内容损坏）时退化到 HARD：
     * 那是改动前的旧行为，"撤销一次 HARD 切换"用 HARD 才能把文件也拉回来。
     */
    private fun readResetMode(): ResetMode {
        val raw = runCatching { File(repo.directory, RESET_MODE_FILE).readText().trim() }
            .getOrNull()
        return ResetMode.entries.firstOrNull { it.name == raw } ?: ResetMode.HARD
    }

    private fun clearResetMode() {
        runCatching { File(repo.directory, RESET_MODE_FILE).delete() }
    }

    // ========================================================== 三期：冲突解决

    /**
     * 冲突时采用某一侧的整个文件。
     *
     * @param side 用 ours（当前分支的版本）或 theirs（被合入分支的版本）
     *
     * 实现上不用自己拼内容：git checkout --ours/--theirs 走的是
     * git 自己的 stage 索引，语义最准确。取完立刻 add 标记为已解决。
     */
    fun resolveConflict(path: String, side: ConflictSide) {
        val stageNum = if (side == ConflictSide.Ours) 2 else 3
        val stage = if (side == ConflictSide.Ours)
            org.eclipse.jgit.api.CheckoutCommand.Stage.OURS
        else
            org.eclipse.jgit.api.CheckoutCommand.Stage.THEIRS

        // 先查索引该 stage 是否存在。若不存在说明"这一侧没有这个文件"，
        // 正确语义是接受删除，而不是 checkout（checkout 会直接抛异常）。
        val present = conflictStageExists(path, stageNum)
        val file = File(workTree, path)

        if (present) {
            git.checkout().setStage(stage).addPath(path).call()
            git.add().addFilepattern(path).call()
        } else {
            // 该侧没有文件 → 采用"删除"作为解决方案
            if (file.exists() && !file.delete()) {
                throw IOException("无法删除文件 $path")
            }
            git.rm().addFilepattern(path).call()
        }
    }

    /** 该路径在索引里是否存在指定 stage（1=base 2=ours 3=theirs） */
    private fun conflictStageExists(path: String, stage: Int): Boolean {
        val dc = repo.readDirCache()
        for (i in 0 until dc.entryCount) {
            val e = dc.getEntry(i)
            if (e.pathString == path && e.stage == stage) return true
        }
        return false
    }

    /** 手动改完文件后，把该文件标记为已解决（等价 git add） */
    fun markResolved(path: String) {
        val file = File(workTree, path)
        if (file.exists()) {
            git.add().addFilepattern(path).call()
        } else {
            // 文件被删掉也是一种解决方案
            git.rm().addFilepattern(path).call()
        }
    }

    /** 读冲突文件在工作区里的原始内容（带 <<<<<<< 标记，供手动编辑） */
    fun readConflictContent(path: String): String? = runCatching {
        val f = File(workTree, path)
        if (f.exists()) f.readText() else null
    }.getOrNull()

    /** 覆盖写入冲突文件内容（手动编辑保存） */
    fun writeConflictContent(path: String, content: String) {
        val f = File(workTree, path)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    /**
     * 所有冲突都解决后完成合并提交。
     *
     * 只在"合并中且无剩余冲突"时可用；否则提示还剩几个文件。
     */
    fun commitMerge(
        message: String? = null,
        name: String? = null,
        email: String? = null,
    ): OpResult {
        val remaining = conflicts()
        if (remaining.isNotEmpty()) {
            return OpResult.Conflicts(
                "还有 ${remaining.size} 个文件未解决", remaining)
        }
        // 身份优先级：调用方显式传入 > 仓库配置 > 报错
        val ident = if (!name.isNullOrBlank() && !email.isNullOrBlank()) {
            name to email
        } else {
            configuredIdentity()
        } ?: return OpResult.Failed("请先配置提交者姓名和邮箱")
        val msg = message?.ifBlank { null } ?: "合并提交"
        val rev = git.commit()
            .setMessage(msg)
            .setAuthor(ident.first, ident.second)
            .setCommitter(ident.first, ident.second)
            .call()
        return OpResult.Done("合并已提交 ${rev.name.take(7)}")
    }

    // ============================================================== 三期：变基

    /**
     * 把当前分支变基到 [upstream] 上。
     *
     * 变基会重写历史，所以界面上要明确警告：
     * 已经推送过的分支不要变基。
     */
    fun rebase(upstream: String): OpResult {
        require(upstream.isNotBlank()) { "目标分支不能为空" }
        val result = git.rebase().setUpstream(upstream).call()
        return when (result.status) {
            org.eclipse.jgit.api.RebaseResult.Status.OK,
            org.eclipse.jgit.api.RebaseResult.Status.FAST_FORWARD ->
                OpResult.Done("变基完成")

            org.eclipse.jgit.api.RebaseResult.Status.UP_TO_DATE ->
                OpResult.Done("已经是最新的，无需变基")

            org.eclipse.jgit.api.RebaseResult.Status.CONFLICTS -> {
                val list = conflicts()
                OpResult.Conflicts("变基有 ${list.size} 个文件冲突", list)
            }

            org.eclipse.jgit.api.RebaseResult.Status.UNCOMMITTED_CHANGES ->
                OpResult.Failed("工作区有未提交改动，请先储藏或提交")

            org.eclipse.jgit.api.RebaseResult.Status.STOPPED ->
                OpResult.Conflicts("变基在某个提交处暂停", conflicts())

            org.eclipse.jgit.api.RebaseResult.Status.NOTHING_TO_COMMIT ->
                OpResult.Failed("没有需要变基的提交")

            org.eclipse.jgit.api.RebaseResult.Status.FAILED ->
                OpResult.Failed("变基失败：${result.toString().take(200)}")

            else -> OpResult.Done("变基结束：${result.status}")
        }
    }

    /**
     * 解决冲突后继续变基。
     *
     * 这里必须循环推进：解决冲突后该提交可能变成**空提交**
     * （比如采用了与目标分支相同的版本），此时 JGit 返回
     * NOTHING_TO_COMMIT 但**不会自动前进**，状态仍停在 REBASING_MERGE。
     * 只调一次 CONTINUE 会让界面看起来"点了没反应"。
     */
    fun rebaseContinue(): OpResult {
        val remaining = conflicts()
        if (remaining.isNotEmpty()) {
            return OpResult.Conflicts("还有 ${remaining.size} 个冲突未解决", remaining)
        }

        var last: org.eclipse.jgit.api.RebaseResult? = null
        // 上限只是防御：正常一次变基的提交数远小于这个值
        repeat(MAX_REBASE_STEPS) {
            val r = git.rebase().setOperation(
                org.eclipse.jgit.api.RebaseCommand.Operation.CONTINUE).call()
            last = r
            when (r.status) {
                org.eclipse.jgit.api.RebaseResult.Status.OK,
                org.eclipse.jgit.api.RebaseResult.Status.FAST_FORWARD ->
                    return OpResult.Done("变基完成")
                org.eclipse.jgit.api.RebaseResult.Status.NOTHING_TO_COMMIT -> {
                    // 空提交：JGit 需要显式 SKIP 才能继续
                    val skipped = git.rebase().setOperation(
                        org.eclipse.jgit.api.RebaseCommand.Operation.SKIP).call()
                    last = skipped
                    when (skipped.status) {
                        org.eclipse.jgit.api.RebaseResult.Status.OK,
                        org.eclipse.jgit.api.RebaseResult.Status.FAST_FORWARD ->
                            return OpResult.Done("变基完成")
                        org.eclipse.jgit.api.RebaseResult.Status.CONFLICTS -> {
                            val list = conflicts()
                            return OpResult.Conflicts("还有 ${list.size} 个文件冲突", list)
                        }
                        else -> { /* 继续循环 */ }
                    }
                }
                org.eclipse.jgit.api.RebaseResult.Status.CONFLICTS -> {
                    val list = conflicts()
                    return OpResult.Conflicts("还有 ${list.size} 个文件冲突", list)
                }
                else -> { /* 继续循环 */ }
            }
        }
        val st = last?.status?.name ?: "未知"
        return if (operation() == RepoOperation.Rebasing) {
            OpResult.Failed("变基未能推进（状态：$st），请尝试跳过或中止")
        } else {
            OpResult.Done("变基完成")
        }
    }

    /**
     * 跳过当前这个导致冲突的提交。
     *
     * 语义上等于丢弃这个提交的改动 —— 界面上要说清楚，
     * 否则用户以为"跳过"只是跳过冲突提示。
     */
    fun rebaseSkip(): OpResult {
        val result = git.rebase().setOperation(
            org.eclipse.jgit.api.RebaseCommand.Operation.SKIP).call()
        return when (result.status) {
            org.eclipse.jgit.api.RebaseResult.Status.OK,
            org.eclipse.jgit.api.RebaseResult.Status.FAST_FORWARD ->
                OpResult.Done("已跳过并完成变基")
            org.eclipse.jgit.api.RebaseResult.Status.CONFLICTS -> {
                val list = conflicts()
                OpResult.Conflicts("跳过该提交后仍有 ${list.size} 个冲突", list)
            }
            else -> OpResult.Done("变基进行中：${result.status}")
        }
    }

    /** 中止变基，回到变基前的状态 */
    fun rebaseAbort() {
        git.rebase().setOperation(
            org.eclipse.jgit.api.RebaseCommand.Operation.ABORT).call()
    }

    // ==================================================== 三期：切换版本（reset）

    /**
     * 把当前分支重置到某个提交（版本回退 / 前进）。
     *
     * ## 为什么回退也要记下操作前的 HEAD
     * 回退之后，被丢掉的那些提交就不在 `log` 里了 —— 用户想"我刚才退多了，
     * 再前进回去"时没有任何入口。所以在重置前记录 HEAD，
     * 配合 [undoReset] 提供一步撤销，前进才有路可走。
     *
     * ## 模式由调用方决定，默认 MIXED
     * 以前固定 HARD：用户回退到旧版本后，工作区里未提交的改动被静默丢弃。
     * 这个功能叫"切换版本"，意图是让分支指针回到某个提交，
     * **并不必然包含"扔掉我手上的活"**。所以默认改成 MIXED（文件都留着），
     * HARD 作为显式选项，并且 UI 必须先确认。
     */
    fun resetTo(sha: String, mode: ResetMode = ResetMode.MIXED): OpResult {
        require(sha.isNotBlank()) { "提交不能为空" }
        val target = runCatching { repo.resolve(sha) }.getOrNull()
            ?: return OpResult.Failed("找不到提交 ${sha.take(7)}")
        if (target == ObjectId.zeroId()) return OpResult.Failed("找不到提交 ${sha.take(7)}")
        val commit = runCatching {
            RevWalk(repo).use { w -> w.parseCommit(target) }
        }.getOrNull() ?: return OpResult.Failed("找不到提交 ${sha.take(7)}")

        val headBefore = repo.resolve(Constants.HEAD)
        if (headBefore?.name == commit.name) {
            return OpResult.Failed("当前已经在这个版本上了")
        }

        // 记下操作前的 HEAD 和本次模式，供 undoReset 用
        recordPreOperationHead()
        writeResetMode(mode)
        return try {
            git.reset()
                .setMode(
                    when (mode) {
                        ResetMode.SOFT -> ResetCommand.ResetType.SOFT
                        ResetMode.MIXED -> ResetCommand.ResetType.MIXED
                        ResetMode.HARD -> ResetCommand.ResetType.HARD
                    }
                )
                .setRef(commit.name)
                .call()
            OpResult.Done(resetDoneMessage(commit.name.take(7), mode))
        } catch (e: Exception) {
            clearPreOperationHead()
            OpResult.Failed("切换版本失败：${e.message}")
        }
    }

    /** 不同模式下"改动去了哪儿"不一样，结果文案必须说清楚，否则用户会以为改动丢了 */
    private fun resetDoneMessage(shortSha: String, mode: ResetMode): String = when (mode) {
        ResetMode.SOFT -> "已切换到 $shortSha，改动仍在暂存区"
        ResetMode.MIXED -> "已切换到 $shortSha，改动已退回未暂存"
        ResetMode.HARD -> "已切换到 $shortSha，工作区已回到该版本"
    }

    /**
     * 上一次重置是否还能撤销（即有没有记录）。
     *
     * 用 exactRef 而不是 resolve：resolve 会走 packed-refs 和缓存的
     * RefDatabase，ref 刚被删除时仍可能返回旧对象，导致"撤销过了
     * 却还说能撤销"。exactRef 只查这一个 ref 是否存在。
     */
    fun canUndoReset(): Boolean = runCatching { repo.exactRef(PRE_OP_HEAD) != null }
        .getOrDefault(false)

    /**
     * 撤销上一次版本切换（前进回去）。
     *
     * 用硬回退而不是 merge/revert：这是一个"我点错了"的撤销，
     * 语义就是回到操作前的那个状态，不该产生额外的合并提交。
     */
    fun undoReset(): OpResult {
        val target = repo.resolve(PRE_OP_HEAD)
            ?: return OpResult.Failed("没有可撤销的版本切换")
        // 按当初的模式回去：SOFT 撤 SOFT 不会碰工作区，
        // 一律用 HARD 会把用户在回退后新写的改动一起冲掉。
        val mode = readResetMode()
        return try {
            git.reset()
                .setMode(
                    when (mode) {
                        ResetMode.SOFT -> ResetCommand.ResetType.SOFT
                        ResetMode.MIXED -> ResetCommand.ResetType.MIXED
                        ResetMode.HARD -> ResetCommand.ResetType.HARD
                    }
                )
                .setRef(target.name)
                .call()
            clearPreOperationHead()
            OpResult.Done("已回到 ${target.name.take(7)}")
        } catch (e: Exception) {
            OpResult.Failed("撤销失败：${e.message}")
        }
    }


    /**
     * 中止拣选。
     *
     * 注意：不能只靠 ORIG_HEAD —— 拣选**冲突**时 JGit 不写它，
     * 之前的实现拿不到回退点就静默 return，仓库会永远卡在
     * CherryPicking 状态出不来。这里回退到操作前记录的 HEAD。
     */
    fun cherryPickAbort() {
        val target = repo.resolve(PRE_OP_HEAD) ?: repo.resolve("ORIG_HEAD")
        if (target != null) {
            git.reset().setMode(ResetCommand.ResetType.HARD).setRef(target.name).call()
        } else {
            // 没有回退点（比如拣选是别的客户端/命令行留下的），
            // 目标就退化成"把这个状态清掉，让用户能继续干活"。
            // 直接抛异常会让界面卡在拣选状态出不来，比不完美回退更糟。
            //
            // 清掉 CHERRY_PICK_HEAD 是 JGit 判定"拣选中"的唯一依据；
            // 工作区保持原样，不擅自动用户的文件。
            runCatching { File(repo.directory, "CHERRY_PICK_HEAD").delete() }
        }
        clearPreOperationHead()
    }

    // ============================================================== 三期：blame

    /**
     * 逐行追踪某个文件的归属。
     *
     * followFileRenames(true) 让文件改名后历史还能接上 ——
     * 手机上查看的往往是改过名的文件，不开这个会失去大部分历史。
     */
    fun blame(path: String): List<BlameLine> {
        val result = git.blame()
            .setFilePath(path)
            .setFollowFileRenames(true)
            .call()

        // 注意 API 语义：getSourceLine(i) 返回的是"该行在源提交里的行号(int)"，
        // 不是行文本。行文本要用 getResultContents() 整体取出来再按行切。
        val lines = result.resultContents
        val count = lines?.size() ?: 0
        val out = ArrayList<BlameLine>(count)
        for (i in 0 until count) {
            val commit = result.getSourceCommit(i)
            val author = result.getSourceAuthor(i)
            out.add(
                BlameLine(
                    lineNo = i + 1,
                    content = lines?.getString(i) ?: "",
                    sha = commit?.name.orEmpty(),
                    shortSha = commit?.name?.take(7).orEmpty(),
                    author = author?.name.orEmpty(),
                    time = author?.`when`?.time?.let { t -> t / 1000L } ?: 0L,
                )
            )
        }
        return out
    }


    // ============================================================ 三期：子模块

    /**
     * 列出子模块。
     *
     * 只读操作：读取 .gitmodules 配置 + 索引里记录的提交，
     * 并检查子模块目录是否真的初始化过（有无 .git）。
     *
     * **本版本不支持添加/更新子模块**：那需要 clone 远程仓库（网络操作），
     * 而三期范围明确不含网络功能。列表足够让用户知道"这个仓库用了子模块、
     * 当前是未初始化状态"，这本身就能解释为什么某些目录是空的。
     */
    fun submodules(): List<SubmoduleInfo> {
        val list = mutableListOf<SubmoduleInfo>()

        org.eclipse.jgit.submodule.SubmoduleWalk.forIndex(repo).use { walk ->
            while (walk.next()) {
                val path = walk.path ?: continue
                val recordedSha = walk.objectId?.name.orEmpty()
                // url 从 .gitmodules 读（SubmoduleWalk 只给路径和提交）
                val url = submoduleUrl(path).orEmpty()

                // 是否已初始化：子模块目录下有没有 .git（文件或目录）
                val subDir = File(workTree, path)
                val gitMarker = File(subDir, Constants.DOT_GIT)
                val initialized = gitMarker.exists()

                // 工作区里的子模块 HEAD 与父仓库记录的不一致 → 算已修改
                val modified = initialized && runCatching {
                    val subRepo = org.eclipse.jgit.submodule.SubmoduleWalk
                        .getSubmoduleRepository(repo, path)
                    val head = subRepo?.exactRef(Constants.HEAD)?.objectId?.name
                    subRepo?.close()
                    head != null && head != recordedSha
                }.getOrDefault(false)

                list.add(
                    SubmoduleInfo(
                        path = path,
                        url = url,
                        sha = recordedSha,
                        initialized = initialized,
                        modified = modified,
                    )
                )
            }
        }
        return list.sortedBy { it.path }
    }

    /**
     * 从 .gitmodules 取子模块 url。
     *
     * 注意要用 .gitmodules 文件的内容，不是 repo.config ——
     * repo.config 读的是 .git/config，子模块 url 在这里可能是空的
     * （只有 init 之后才会复制过去）。
     */
    private fun submoduleUrl(path: String): String? = runCatching {
        val modulesFile = File(workTree, Constants.DOT_GIT_MODULES)
        if (!modulesFile.exists()) return null
        val cfg = org.eclipse.jgit.lib.Config()
        cfg.fromText(modulesFile.readText())
        cfg.getString("submodule", path, "url")
    }.getOrNull()

    // ----------------------------------------------------------------- other

    /** 当前仓库是否配置了提交身份 */
    fun configuredIdentity(): Pair<String, String>? {
        val cfg = repo.config
        val name = cfg.getString("user", null, "name")
        val email = cfg.getString("user", null, "email")
        return if (!name.isNullOrBlank() && !email.isNullOrBlank()) name to email else null
    }

    /** 写入提交身份到仓库配置 */
    fun setIdentity(name: String, email: String) {
        val cfg = repo.config
        cfg.setString("user", null, "name", name)
        cfg.setString("user", null, "email", email)
        cfg.save()
    }

    /**
     * 暴露底层 [Git] 给 [GitRemote] 用。
     *
     * 为什么不是 public API：直接拿到底层对象意味着调用方可以绕过
     * 这个类所有的封装（线程约束、异常翻译）。只给同包的 GitRemote 用，
     * 用 internal 把口子收到模块内。
     */
    internal fun rawGit(): Git = git

    /**
     * 把本地分支的 upstream 指向远端分支。
     *
     * 第一次 push 后设置它，后续的 pull/fetch 才知道该跟谁比 ——
     * 否则 GitRepo 已有的 ahead/behind 计算拿不到 upstream，
     * 界面上永远显示不了"领先 2 个提交"。
     */
    internal fun setUpstream(remote: String, branch: String) {
        val cfg = repo.config
        cfg.setString("branch", branch, "remote", remote)
        cfg.setString("branch", branch, "merge", "refs/heads/$branch")
        cfg.save()
    }

    override fun close() {
        git.close()
    }

}
