package com.gitmanager.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gitmanager.data.AppLog
import com.gitmanager.data.LocalRepoStore
import com.gitmanager.git.CommitDetail
import com.gitmanager.git.ConflictFile
import com.gitmanager.git.ConflictSide
import com.gitmanager.git.CommitSummary
import com.gitmanager.git.GitRemote
import com.gitmanager.git.GitRepo
import com.gitmanager.git.BranchInfo
import com.gitmanager.git.IgnoreProfile
import com.gitmanager.github.LicenseTemplate
import com.gitmanager.github.LicenseText
import com.gitmanager.git.OpenResult
import com.gitmanager.git.RepoLocks
import com.gitmanager.git.OpResult
import com.gitmanager.git.ResetMode
import com.gitmanager.git.RemoteInfo
import com.gitmanager.git.RepoOperation
import com.gitmanager.git.SubmoduleInfo
import com.gitmanager.git.StashEntry
import com.gitmanager.git.TagInfo
import com.gitmanager.git.RepoStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * 「单线程串行 + 每个任务外面套 [RepoLocks]」的执行器。
 *
 * 单线程是为了 JGit 不并发；套锁是因为 MCP 服务是从 HTTP 线程池调进来的，
 * 那是**另一条**入口，和这个单线程之间没有任何同步 ——
 * 两个线程同时写 index 就是 "index.lock exists"。
 * 锁套在 Executor 的每个任务上而不是逐个 withContext 改，是为了不漏。
 *
 * # 千万别把锁套在 ThreadFactory 的 Runnable 上
 *
 * 那个 Runnable 不是任务，是线程池的 **Worker**：它的 run() 里面是
 * 「取任务 → 执行」的无限循环，线程活着就不会返回。套上去等于这个线程
 * 从创建起就一直持锁 —— MCP 那边每次调 git 工具都会等满
 * `LOCK_TIMEOUT_MS` 然后报「仓库正被占用」，一起都是这个原因。
 * 单独提成函数就是为了能用单测把这个坑钉住（见 GitDispatcherLockTest）。
 */
internal fun lockingSingleThreadDispatcher(name: String): CoroutineDispatcher {
    val pool = Executors.newSingleThreadExecutor { r -> Thread(r, name) }
    return Executor { task ->
        pool.execute { RepoLocks.withLock { task.run() } }
    }.asCoroutineDispatcher()
}

/** 本地仓库页的顶层界面状态 */
sealed interface LocalUiState {
    /** 还没选仓库：显示最近列表 + 打开/初始化入口 */
    data class Picker(
        val recent: List<RecentRepo>,
    ) : LocalUiState

    data class Ready(
        val status: RepoStatus,
        val log: List<CommitSummary>,
        val loadingMore: Boolean = false,
        val hasMore: Boolean = true,
        val busy: Boolean = false,       // 正在执行 stage/commit 等写操作
        val message: String? = null,     // 一次性提示（成功/失败）
        // ---------------------------------------------------------- 二期
        val branches: List<BranchInfo> = emptyList(),
        val tags: List<TagInfo> = emptyList(),
        val stashes: List<StashEntry> = emptyList(),
        val remotes: List<RemoteInfo> = emptyList(),
        val currentBranch: String? = null,
        // ---------------------------------------------------------- 三期
        /** 当前仓库处于什么多步操作（合并中/变基中…） */
        val operation: RepoOperation = RepoOperation.None,
        /** 未解决的冲突文件 */
        val conflicts: List<ConflictFile> = emptyList(),
        /** 子模块（只读展示） */
        val submodules: List<SubmoduleInfo> = emptyList(),
    ) : LocalUiState {
        /** 是否正处在多步操作中途：此状态下禁止切分支等操作 */
        val inProgress: Boolean get() = operation != RepoOperation.None
    }

    /**
     * 空仓库：已 init 但没有任何提交。
     *
     * 也要有 busy / message：暂存和首次提交就发生在这个状态下，
     * 没有这两个字段的话，操作失败时用户看不到任何反馈 ——
     * 表现就是"点了提交没反应"。
     */
    data class EmptyRepo(
        val status: RepoStatus,
        val identity: Pair<String, String>?,
        val hasGitignore: Boolean = false,
        val busy: Boolean = false,
        val message: String? = null,
    ) : LocalUiState


    data class Error(val message: String) : LocalUiState

    /** 没有存储权限 */
    data object NeedPermission : LocalUiState
}

/** 最近仓库列表项 */
data class RecentRepo(
    val path: String,
    val name: String,
    /** 路径是否还存在（被删/被移动则置 false，显示为不可用） */
    val exists: Boolean,
)

/**
 * 切走底部 tab 时，能不能把这个已打开的仓库关掉、回到「最近仓库」列表。
 *
 * 抽成纯函数是为了能测：判断错了的表现是"用户只是切了个 tab，
 * 正在跑的操作就被打断了"，这种失败在界面上一闪而过，只看日志也未必看得出来。
 *
 * 不能复位的情况：
 *  - 已经在 Picker：没什么可关的
 *  - busy（提交/推送/暂存等写操作进行中）：关掉句柄会让后续步骤全部失败
 *  - inProgress（合并/变基做到一半、有冲突待解决）：回来会落到一个
 *    "冲突还在、刚才解得一半的编辑没了"的页面
 *  - clone 进行中：进度条那边还在跑，关掉仓库句柄等于把它的目标目录收走
 * 其余状态（Error / NeedPermission 之类）没有句柄要关，但界面同样
 * 该回到可以重新选仓库的首页，所以算可复位。
 */
internal fun canResetToPicker(state: LocalUiState, cloning: Boolean): Boolean {
    if (cloning) return false
    return when (state) {
        is LocalUiState.Picker -> false
        is LocalUiState.Ready -> !state.busy && !state.inProgress
        is LocalUiState.EmptyRepo -> !state.busy
        else -> true
    }
}

/**
 * clone 的进行状态。
 *
 * running=false 时表示"结束了"，用 success 区分结果，
 * 这样一个状态就能同时驱动"进度条"和"结果提示"，
 * 不用再拆成两个互斥的 UI 状态。
 */
data class CloneState(
    val running: Boolean,
    /** 运行中是进度文案，结束后是结果文案 */
    val message: String,
    /** 仅 running=false 时有意义； 表示"还没有结果" */
    val success: Boolean? = null,
)

/**
 * 推导 clone 的本地目录名。
 *
 * 单独抽出来是为了能测：这里出错的表现是"克隆到了奇怪名字的目录"
 * 或者覆盖别人的目录，用户很难自己排查。
 *
 * 优先用用户给的 [preferred]；否则从地址末段推导，
 * 去掉 `.git` 后缀。地址本身不合法时兜底用 "repo"。
 */
fun resolveCloneName(url: String, preferred: String? = null): String {
    preferred?.takeIf { it.isNotBlank() }?.let { return it.trim() }
    val fromUrl = GitRemote.normalizeUrl(url)
        ?.substringAfterLast('/')
        ?.removeSuffix(".git")
        ?.takeIf { it.isNotBlank() && it != "." && it != ".." }
    return fromUrl ?: "repo"
}

/**
 * 本地仓库页的 ViewModel。
 *
 * **线程模型（关键）**：JGit 的 Repository / Git 对象都不保证线程安全，
 * 并发调用会出现 "index.lock exists"、读到半个 index 等诡异问题。
 * 所以这里用**单线程 dispatcher** 串行执行所有 git 操作，
 * 而不是 Dispatchers.IO（IO 是线程池，会并发）。
 */
class LocalRepoViewModel(
    private val store: LocalRepoStore,
    /**
     * 取当前账号的 GitHub token。
     *
     * 用函数而不是直接传 TokenStore：clone 私有仓库需要 token，
     * 但"当前 token 是谁"是随登录状态变化的，传值会在切换账号后拿到旧的。
     */
    private val tokenProvider: () -> String? = { null },
) : ViewModel() {

    // 单线程串行执行器：一个 App 进程内所有 JGit 调用都走它。
    // 每个**任务**外面套一层 RepoLocks —— 见 lockingSingleThreadDispatcher 的注释。
    private val gitThread: CoroutineDispatcher = lockingSingleThreadDispatcher("jgit-worker")

    private val _state = MutableStateFlow<LocalUiState>(
        LocalUiState.Picker(loadRecent())
    )
    val state: StateFlow<LocalUiState> = _state.asStateFlow()

    /** 当前打开的仓库； 表示没打开 */
    private var repo: GitRepo? = null
    private var currentPath: String? = null

    /** 分页游标 */
    private var logLoaded = 0
    private val pageSize = 30

    private fun loadRecent(): List<RecentRepo> = store.recent().map { p ->
        val f = File(p)
        RecentRepo(path = p, name = f.name, exists = GitRepo.isRepo(f))
    }

    // --------------------------------------------------------------- 打开仓库

    /**
     * 打开（或初始化）一个目录。
     *
     * @param initIfNeeded 目录里没有 .git 时是否创建新仓库
     */
    fun open(dir: File, initIfNeeded: Boolean = false) {
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching {
                    closeRepo()
                    val r = if (initIfNeeded) {
                        GitRepo.openOrInit(dir, initIfNeeded = true)
                    } else {
                        // 先校验，避免在损坏仓库上直接 open 抛出一堆底层异常
                        when (val inspect = GitRepo.inspect(dir)) {
                            is OpenResult.Ok -> GitRepo.openOrInit(dir)
                            is OpenResult.Corrupt ->
                                throw IllegalStateException("仓库损坏，缺少：${inspect.missing.joinToString()}")
                            is OpenResult.NotARepo ->
                                throw IllegalStateException("这个目录不是 git 仓库")
                            is OpenResult.NoPermission ->
                                throw SecurityException("没有存储权限")
                            is OpenResult.Failed ->
                                throw IllegalStateException(inspect.message)
                        }
                    }
                    val st = r.status()
                    // 必须同时取首页 log：只取 status 会让"提交历史"永远是空，
                    // 用户看到的就像一个只能用一次的壳子。
                    Triple(r, st, if (st.empty) emptyList() else r.log(0, pageSize))
                }
            }
            result.onSuccess { (opened, status, log) ->
                repo = opened
                currentPath = dir.absolutePath
                store.remember(dir.absolutePath)
                logLoaded = log.size
                AppLog.i(TAG, "打开仓库 ${dir.absolutePath}，文件数=${status.files.size}，提交数=${log.size}")
                publish(status, log)
            }.onFailure { e ->
                AppLog.e(TAG, "打开仓库失败: ${e.message}")
                _state.value = LocalUiState.Error(e.message ?: "打开失败")
            }
        }
    }

    /** 返回选择页 */
    // ==================================================== 远端操作（clone / 绑定）

    /**
     * 进度提示（clone 时显示"正在接收对象"）。
     *
     * 单独一个 StateFlow 而不是塞进 LocalUiState：
     * clone 发生在 Picker 阶段，此时界面还没有仓库，
     * 把它塞进 Ready 状态会需要为"正在克隆"再造一个 UI 状态分支。
     */
    /**
     * 上一次版本切换是否还能撤销。
     *
     * 单独用一个 Flow 而不是塞进 Ready：这个值在 publish() 重建状态时
     * 不该被覆盖，而且它只影响长按菜单里一项的可见性。
     */
    private val _canUndoReset = MutableStateFlow(false)
    val canUndoReset: StateFlow<Boolean> = _canUndoReset.asStateFlow()

    /** 发布（创建 release + 上传附件）是否进行中 */
    private val _releaseBusy = MutableStateFlow(false)
    val releaseBusy: StateFlow<Boolean> = _releaseBusy.asStateFlow()

    /** 发布进度文案；空闲时为 null */
    private val _releaseProgress = MutableStateFlow<String?>(null)
    val releaseProgress: StateFlow<String?> = _releaseProgress.asStateFlow()

    private val _cloneProgress = MutableStateFlow<CloneState?>(null)
    val cloneProgress: StateFlow<CloneState?> = _cloneProgress.asStateFlow()

    /**
     * 克隆远端仓库。
     *
     * 成功后直接打开它 —— 用户点克隆的目的就是"我要用这个仓库"，
     * 再让他去列表里点一次是多余的一步。
     */
    fun clone(
        url: String,
        parentDir: File,
        repoName: String? = null,
        branch: String? = null,
    ) {
        if (_cloneProgress.value?.running == true) {
            return // 防重复点击：两次 clone 到同一目录会互相踩
        }
        viewModelScope.launch {
            _cloneProgress.value = CloneState(running = true, message = "正在连接…")

            val name = resolveCloneName(url, repoName)
            val target = File(parentDir, name)

            // clone 不占 RepoLocks：目标是个全新目录，和当前打开的仓库
            // 没有共享状态（和 MCP 那边的 clone_repo 一样）。
            // 占着锁的话，一次大仓库 clone（几分钟）会把 MCP 的所有 git 调用
            // 全卡到超时 —— 而它们本来跟这次 clone 毫无关系。
            val result = withContext(Dispatchers.IO) {
                GitRemote.clone(
                    url = url,
                    targetDir = target,
                    token = tokenProvider(),
                    branch = branch,
                    onProgress = { msg ->
                        // 从 worker 线程更新 UI 状态：StateFlow 是线程安全的
                        _cloneProgress.value = CloneState(running = true, message = msg)
                    },
                )
            }

            when (result) {
                is OpResult.Done -> {
                    AppLog.i(TAG, "clone 成功：${target.path}")
                    store.remember(target.absolutePath)
                    _cloneProgress.value = CloneState(
                        running = false,
                        message = result.message,
                        success = true,
                    )
                    open(target)
                }
                is OpResult.Failed -> {
                    AppLog.w(TAG, "clone 失败：${result.message}")
                    _cloneProgress.value = CloneState(
                        running = false,
                        message = result.message,
                        success = false,
                    )
                }
                is OpResult.Conflicts -> {
                    // clone 不会产生冲突，这里只是把 sealed 分支补全
                    _cloneProgress.value = CloneState(
                        running = false, message = "意外的结果", success = false,
                    )
                }
            }
        }
    }

    /** 关闭 clone 结果提示 */
    fun dismissCloneState() {
        _cloneProgress.value = null
    }

    /**
     * 拉取远端更新（fetch，不改工作区）。
     *
     * 单独于 pull 存在：fetch 永远安全，用户可以先看看远端有什么，
     * 再决定要不要合进工作区。
     */
    fun fetch(remote: String = "origin") = runNetwork("获取") { r ->
        GitRemote.fetch(r, remote = remote, token = tokenProvider())
    }

    /** 拉取并合并到当前分支 */
    fun pull(remote: String = "origin") = runNetwork("拉取") { r ->
        GitRemote.pull(r, remote = remote, token = tokenProvider())
    }

    /**
     * 推送当前分支。
     *
     * @param force 强制推送。调用方必须先让用户明确确认 ——
     *   它会覆盖远端历史。
     */
    fun push(remote: String = "origin", force: Boolean = false) =
        runNetwork("推送") { r ->
            GitRemote.push(r, remote = remote, token = tokenProvider(), force = force)
        }

    // ---------------------------------------------------------------- 发布

    /**
     * 当前仓库对应的 GitHub owner/repo。
     *
     * 从 origin（或第一个）远端地址推断。不是 GitHub 地址时返回 null，
     * UI 据此提示"先绑定一个 GitHub 远端"，而不是让用户填一堆表单后失败。
     */
    fun githubSlug(): Pair<String, String>? {
        val r = repo ?: return null
        val remotes = r.remotes()
        val origin = remotes.firstOrNull { it.name == "origin" } ?: remotes.firstOrNull()
        return GitRemote.githubSlug(origin?.url)
    }

    /**
     * 创建 GitHub Release 并把附件传上去。
     *
     * ## 为什么先建 release 再传附件
     * 资产必须挂在一个已存在的 release 上（URL 里带 releaseId），
     * 没有"先传后建"的路径。
     *
     * ## 部分失败的处理
     * release 建成但附件传失败时，不删 release —— 用户可能想保留它，
     * 手动再补传。这里只把失败明细报出来，并明说 release 已经建好了，
     * 否则用户会以为整个发布失败、重复发一次。
     *
     * @param files 已复制到缓存目录的附件及其上传名
     *   （SAF 给的 Uri 不能直接用 OkHttp 流式读）
     */
    fun publishRelease(
        tagName: String,
        title: String?,
        body: String?,
        draft: Boolean,
        prerelease: Boolean,
        files: List<Pair<java.io.File, String>>,
    ) {
        val slug = githubSlug()
        if (slug == null) {
            publishMessage("这个仓库没有绑定 GitHub 远端，无法发布。请先在「远程」页绑定")
            return
        }
        if (_releaseBusy.value) return
        if (tagName.isBlank()) {
            publishMessage("标签名不能为空")
            return
        }
        // 已有同名标签时 GitHub 会直接 422（tag_name already exists）。
        // 更麻烦的是：用户的真实意图往往是"给已有标签补一个 release"，
        // 但这里走的是"新建 release 并让 GitHub 建标签"的路径，
        // 所以必须在本地就拦住，并说清楚该怎么做。
        val existing = runCatching { repo?.tags()?.any { it.name == tagName.trim() } ?: false }
            .getOrDefault(false)
        if (existing) {
            publishMessage(
                "标签「${tagName.trim()}」已经存在。请换一个版本号，" +
                    "或到「标签」页先把旧标签删掉"
            )
            return
        }
        val token = tokenProvider()
        if (token.isNullOrBlank()) {
            publishMessage("未登录 GitHub 账号，无法发布")
            return
        }

        val (owner, name) = slug
        _releaseBusy.value = true
        _releaseProgress.value = "创建 Release…"
        viewModelScope.launch {
            val api = com.gitmanager.github.RepoDetailApi(
                config = com.gitmanager.github.GithubConfig(clientId = ""),
                tokenProvider = { token },
            )
            val release = try {
                api.createRelease(
                    owner = owner,
                    repo = name,
                    tagName = tagName.trim(),
                    name = title?.takeIf { it.isNotBlank() },
                    body = body?.takeIf { it.isNotBlank() },
                    draft = draft,
                    prerelease = prerelease,
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "创建 release 失败", e)
                _releaseBusy.value = false
                _releaseProgress.value = null
                publishMessage("发布失败：${e.message ?: "未知错误"}")
                return@launch
            }

            // 附件逐个上传：并行上传容易把手机网络打满，也让进度文案失去意义
            val failed = mutableListOf<String>()
            files.forEachIndexed { i, entry ->
                val (file, assetName) = entry
                _releaseProgress.value = "上传附件 ${i + 1}/${files.size}：$assetName"
                try {
                    api.uploadAsset(owner, name, release.id, file, assetName = assetName)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.w(TAG, "上传附件失败 $assetName", e)
                    failed += "$assetName（${e.message ?: "未知错误"}）"
                }
            }

            _releaseBusy.value = false
            _releaseProgress.value = null
            publishMessage(
                if (failed.isEmpty()) {
                    "已发布 $tagName" + if (files.isEmpty()) "" else "，并上传 ${files.size} 个附件"
                } else {
                    "Release 已创建（$tagName），但 ${failed.size} 个附件上传失败：" +
                        failed.joinToString("；")
                }
            )
        }
    }

    /** 发布相关提示统一走 Snackbar（Ready 状态才有）*/
    private fun publishMessage(text: String) {
        val ready = _state.value as? LocalUiState.Ready ?: return
        _state.value = ready.copy(message = text)
    }

    /**
     * 把本地标签全部推到远端。
     *
     * 标签不会随普通 push 走，所以需要这个显式入口；
     * 成功后刷新标签列表（远端可能补齐了同名标签的引用）。
     */
    fun pushTags(remote: String = "origin") = runNetwork("推送标签") { r ->
        GitRemote.pushTags(r, remote = remote, token = tokenProvider())
    }

    /** 从远端拉取标签到本地 */
    fun fetchTags(remote: String = "origin") = runNetwork("拉取标签") { r ->
        GitRemote.fetchTags(r, remote = remote, token = tokenProvider())
    }

    /**
     * 删除远端分支。
     *
     * 成功后要刷新：删除远端分支会同时更新本地的
     * `refs/remotes/<remote>/<branch>`，不刷新的话列表里它还在。
     */
    fun deleteRemoteBranch(branch: String, remote: String = "origin") {
        val r = repo ?: return
        val ready = _state.value as? LocalUiState.Ready
        if (ready?.busy == true) return
        if (ready != null) _state.value = ready.copy(busy = true)

        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching { GitRemote.deleteRemoteBranch(r, branch, remote = remote, token = tokenProvider()) }
                    .getOrElse { com.gitmanager.git.OpResult.Failed(it.message ?: "删除失败") }
            }
            val text = when (result) {
                is com.gitmanager.git.OpResult.Done -> {
                    AppLog.i(TAG, "删除远端分支成功：${result.message}")
                    result.message
                }
                is com.gitmanager.git.OpResult.Failed -> {
                    AppLog.w(TAG, "删除远端分支失败：${result.message}")
                    result.message
                }
                is com.gitmanager.git.OpResult.Conflicts -> "意外的结果"
            }
            refresh(message = text)
        }
    }

    /**
     * 网络操作的公共外壳。
     *
     * 三件事每个操作都要做，抽出来避免漏：
     *  1. 把 busy 置位（并发点两次 push 会互相踩）
     *  2. 在 gitThread 上跑（JGit 线程约束）
     *  3. 把结果写回 message / 刷新状态
     */
    private fun runNetwork(
        label: String,
        block: (GitRepo) -> com.gitmanager.git.OpResult,
    ) {
        val r = repo ?: return
        val ready = _state.value as? LocalUiState.Ready
        if (ready?.busy == true) return
        if (ready != null) _state.value = ready.copy(busy = true, message = "$label 中…")

        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching { block(r) }.getOrElse {
                    com.gitmanager.git.OpResult.Failed(it.message ?: "$label 失败")
                }
            }
            val text = when (result) {
                is com.gitmanager.git.OpResult.Done -> {
                    AppLog.i(TAG, "$label 成功：${result.message}")
                    result.message
                }
                is com.gitmanager.git.OpResult.Failed -> {
                    AppLog.w(TAG, "$label 失败：${result.message}")
                    result.message
                }
                is com.gitmanager.git.OpResult.Conflicts -> {
                    AppLog.i(TAG, "$label 产生冲突：${result.message}")
                    result.message
                }
            }
            refresh(message = text)
        }
    }

    /**
     * 把本地仓库绑定到一个远端仓库。
     *
     * @param url 远端地址（HTTPS）
     * @param name 远程名，默认 origin
     */
    fun bindRemote(name: String = "origin", url: String, onDone: (Boolean, String) -> Unit) {
        val r = repo
        if (r == null) {
            onDone(false, "还没有打开仓库")
            return
        }
        viewModelScope.launch {
            val error = withContext(gitThread) {
                val normalized = GitRemote.normalizeUrl(url)
                if (normalized == null) {
                    "地址格式不正确"
                } else {
                    runCatching { r.setRemote(name, normalized) }
                        .exceptionOrNull()?.let { "绑定失败：${it.message}" }
                }
            }
            if (error == null) {
                AppLog.i(TAG, "已绑定远端 $name → $url")
                // 走 refresh(message) 而不是单独设 message：
                // 绑定后 remotes 列表变了，必须重新读一遍状态才会显示出来
                refresh(message = "已绑定远端 $name")
                onDone(true, "已绑定远端 $name")
            } else {
                AppLog.w(TAG, "绑定远端失败：$error")
                // 失败也要刷新，避免界面停在"绑定中"的错觉
                refresh(message = error)
                onDone(false, error)
            }
        }
    }

    /**
     * 从最近列表里移除一条记录。
     *
     * 语义是**移出列表，不动磁盘**。这一点必须在界面上讲清楚：
     * 用户看到"删除仓库"很容易以为会连文件一起删。
     * 想真正删掉仓库请用文件管理器 —— App 不提供删磁盘数据的能力，
     * 那是个不可撤销操作，误触代价太大。
     */
    fun forgetRecent(path: String) {
        store.forget(path)
        _state.value = LocalUiState.Picker(loadRecent())
    }

    fun close() {
        viewModelScope.launch {
            withContext(gitThread) { closeRepo() }
            _state.value = LocalUiState.Picker(loadRecent())
        }
    }

    /**
     * 回到「最近仓库」列表 —— 切走底部 tab 时调用。
     *
     * 为什么要单独一个方法而不是直接 [close]：**正在忙的时候不能打断**。
     * 提交/推送/合并这类操作跑到一半时把仓库句柄关掉，后面的步骤会全部失败，
     * 用户看到的是一次莫名其妙的报错 —— 而他只是切了个 tab。
     * clone 也一样（虽然 clone 的进度有单独的状态，跑着时 state 还停在 Picker）。
     *
     * 被跳过的情况：用户回来后仍停在那个仓库，等他下次再切走时（通常已经不忙了）
     * 自然就复位了 —— 这比打断重要操作划算。
     */
    fun resetToPickerIfIdle() {
        if (!canResetToPicker(_state.value, cloning = _cloneProgress.value?.running == true)) return
        close()
    }

    private fun closeRepo() {
        runCatching { repo?.close() }
        repo = null
        currentPath = null
    }

    /**
     * 刷新当前仓库状态 + 首屏 log。
     *
     * @param message 刷新后要显示的一次性提示。网络操作结束后要
     *   同时"刷新状态"和"告诉用户结果"，分成两次调用会让中间那一帧
     *   出现"busy 已经清了但消息还没来"的空窗。
     */
    fun refresh(message: String? = null) {
        val r = repo ?: return
        val wasReady = _state.value as? LocalUiState.Ready
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching { r.status() to r.log(0, pageSize) }
            }
            result.onSuccess { (status, log) ->
                logLoaded = log.size
                publish(status, log)
                // publish 会重建 Ready 状态，所以消息要在它之后写
                if (message != null) {
                    (_state.value as? LocalUiState.Ready)?.let {
                        _state.value = it.copy(message = message, busy = false)
                    }
                } else if (wasReady != null) {
                    // 只是普通刷新：把 busy 清掉，别让按钮永远转圈
                    (_state.value as? LocalUiState.Ready)?.let {
                        if (it.busy) _state.value = it.copy(busy = false)
                    }
                }
            }.onFailure { e ->
                // 刷新失败也要给出可读提示，而不是把整个页面
                // 打回 Error（用户只是点了个推送，不该丢掉整个界面）
                (_state.value as? LocalUiState.Ready)?.let {
                    _state.value = it.copy(
                        busy = false,
                        message = "操作已完成，但刷新状态失败：${e.message}",
                    )
                } ?: run {
                    _state.value = LocalUiState.Error(e.message ?: "刷新失败")
                }
            }
        }
    }

    /**
     * 把 status + log 组装成界面状态。
     *
     * 空仓库单独分一档：界面上要显示"全新仓库，暂无提交记录"的引导，
     * 而不是把空列表当成加载失败（需求文档特别强调不能标成损坏）。
     */
    /**
     * 把 status + log 组装成界面状态。
     *
     * [log] 由调用方显式给出，不再有"要不要复用旧值"的隐式分支 ——
     * 之前那个 emptyLog 开关漏传过 log，导致打开仓库后提交历史恒为空。
     * 分页游标 [logLoaded] 也在这里统一维护，避免两处各算一套。
     */
    /**
     * 当前状态里的 [RepoStatus]，与"能不能暂存/提交"无关。
     *
     * Ready 和 EmptyRepo 都有 status；后者同样需要暂存与首次提交 ——
     * 之前这些操作统一写 `as? Ready ?: return`，空仓库里点了没任何反应，
     * 排查起来毫无线索（连日志都不打）。这里统一取，别再各写一份。
     */
    private fun currentStatus(): RepoStatus? = when (val s = _state.value) {
        is LocalUiState.Ready -> s.status
        is LocalUiState.EmptyRepo -> s.status
        else -> null
    }

    /** 把处理中的标记写回当前状态，两种状态都支持 */
    private fun setBusy(busy: Boolean) {
        when (val s = _state.value) {
            is LocalUiState.Ready -> _state.value = s.copy(busy = busy, message = null)
            is LocalUiState.EmptyRepo -> _state.value = s.copy(busy = busy, message = null)
            else -> Unit
        }
    }

    /**
     * 操作结束后把新状态写回。
     *
     * 只更新 status，**不改变状态类型**：空仓库暂存之后依然没有提交，
     * 仍是 EmptyRepo。真正变成 Ready 的时机由 [publish] 决定。
     */
    private fun applyStatus(status: RepoStatus, message: String? = null) {
        when (val s = _state.value) {
            is LocalUiState.Ready ->
                _state.value = s.copy(status = status, busy = false, message = message)
            is LocalUiState.EmptyRepo ->
                _state.value = s.copy(status = status, busy = false, message = message)
            else -> Unit
        }
    }

    /** 一次性提示，空仓库也要能看到 */
    private fun setMessage(text: String) {
        when (val s = _state.value) {
            is LocalUiState.Ready -> _state.value = s.copy(message = text)
            is LocalUiState.EmptyRepo -> _state.value = s.copy(message = text)
            else -> Unit
        }
    }

    private fun publish(status: RepoStatus, log: List<CommitSummary>) {
        val r = repo ?: return
        // 打开仓库/刷新时把"能否撤销"同步一次：可能有上次会话留下的记录
        _canUndoReset.value = runCatching { r.canUndoReset() }.getOrDefault(false)
        if (status.empty) {
            _state.value = LocalUiState.EmptyRepo(
                status = status,
                identity = r.configuredIdentity(),
                hasGitignore = r.hasGitignore(),
            )
            return
        }
        _state.value = LocalUiState.Ready(
            status = status,
            log = log,
            hasMore = log.size >= pageSize,
            branches = safeList { r.branches() },
            tags = safeList { r.tags() },
            stashes = safeList { r.stashList() },
            remotes = safeList { r.remotes() },
            currentBranch = runCatching { r.currentBranch() }.getOrNull(),
            // 操作状态和冲突列表不做容错：它们决定能不能继续操作，
            // 读失败时宁可显示"空闲"也不该让用户误以为可以自由操作，
            // 所以异常时回落到 None/空表（与 safeList 语义一致）。
            operation = runCatching { r.operation() }.getOrDefault(RepoOperation.None),
            conflicts = safeList { r.conflicts() },
            submodules = safeList { r.submodules() },
        )
    }

    /**
     * 二期数据（分支/标签/储藏/远程）属于附加信息：
     * 某一项读失败只应该让那一栏空着，不该把整页变成 Error。
     */
    private inline fun <T> safeList(block: () -> List<T>): List<T> =
        runCatching { block() }.getOrDefault(emptyList())

    // ------------------------------------------------------------ stage 操作

    /**
     * 暂存文件的**单个**暂存/取消暂存动作。
     *
     * 拆成两个明确的方法而不是一个 toggle：界面上的按钮写的是"暂存"或
     * "取消暂存"，传进来的意图就是确定的。用 toggle 会让"用户点了取消，
     * 但因为状态并发变了反而又暂存一次"这类问题无从排查。
     */
    fun stageOne(file: com.gitmanager.git.FileStatus) {
        val r = repo ?: return
        if (currentStatus() == null) return
        setBusy(true)
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching { r.stage(listOf(file.path)); r.status() }
            }
            result.onSuccess { st -> applyStatus(st) }
                .onFailure { e ->
                    setBusy(false)
                    setMessage("暂存失败：${friendlyError(e)}")
                }
        }
    }

    fun unstageOne(file: com.gitmanager.git.FileStatus) {
        val r = repo ?: return
        if (currentStatus() == null) return
        setBusy(true)
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching { r.unstage(listOf(file.path)); r.status() }
            }
            result.onSuccess { st -> applyStatus(st) }
                .onFailure { e ->
                    setBusy(false)
                    setMessage("取消暂存失败：${friendlyError(e)}")
                }
        }
    }

    fun stageAll() {
        val r = repo ?: return
        if (currentStatus() == null) return
        setBusy(true)
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching { r.stageAll(); r.status() }
            }
            result.onSuccess { st -> applyStatus(st) }
                .onFailure { e ->
                    setBusy(false)
                    setMessage("暂存失败：${friendlyError(e)}")
                }
        }
    }

    fun unstageAll() {
        val r = repo ?: return
        val status = currentStatus() ?: return
        val staged = status.stagedFiles.map { it.path }
        if (staged.isEmpty()) return
        setBusy(true)
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching { r.unstage(staged); r.status() }
            }
            result.onSuccess { st -> applyStatus(st) }
                .onFailure { e ->
                    setBusy(false)
                    setMessage("取消暂存失败：${friendlyError(e)}")
                }
        }
    }

    // ------------------------------------------------------------------ commit

    /**
     * 提交暂存区。
     *
     * 身份优先级：仓库配置 > 上次输入 > 拒绝提交并提示。
     * 不静默编造一个 "user@localhost"，那会污染提交历史且难以追溯。
     */
    fun commit(message: String, name: String, email: String) {
        val r = repo ?: return
        // 必须是 currentStatus() 而不是 as? Ready：空仓库的**首次提交**
        // 正是从 EmptyRepo 出发的，以前这里直接 return，
        // 填完提交信息点提交毫无反应（连日志都没有）。
        if (currentStatus() == null) return
        if (message.isBlank()) {
            setMessage("请填写提交信息")
            return
        }
        if (name.isBlank() || email.isBlank()) {
            setMessage("请填写提交者姓名和邮箱")
            return
        }
        setBusy(true)
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching {
                    r.setIdentity(name, email)
                    val sha = r.commit(message.trim(), name.trim(), email.trim())
                    sha to (r.status() to r.log(0, pageSize))
                }
            }
            result.onSuccess { (sha, pair) ->
                store.lastName = name.trim()
                store.lastEmail = email.trim()
                logLoaded = pair.second.size
                AppLog.i(TAG, "提交成功 ${sha.take(7)}")
                // 走 publish 而不是手写 copy：首次提交之后仓库不再是空仓库，
                // 状态类型要从 EmptyRepo 切成 Ready（页签栏、历史才会出现）。
                // 以前这里直接 copy 旧的 ready，空仓库提交后状态不会切换。
                publish(pair.first, pair.second)
                setMessage("已提交 ${sha.take(7)}")
            }.onFailure { e ->
                AppLog.e(TAG, "提交失败: ${e.message}")
                setBusy(false)
                setMessage("提交失败：${friendlyError(e)}")
            }
        }
    }

    // --------------------------------------------------------------------- log

    /** 加载下一页历史 */
    fun loadMoreLog() {
        val r = repo ?: return
        val ready = _state.value as? LocalUiState.Ready ?: return
        if (ready.loadingMore || !ready.hasMore) return
        _state.value = ready.copy(loadingMore = true)
        viewModelScope.launch {
            val more = withContext(gitThread) {
                runCatching { r.log(logLoaded, pageSize) }.getOrDefault(emptyList())
            }
            val merged = ready.log + more
            logLoaded = merged.size
            _state.value = ready.copy(
                log = merged,
                loadingMore = false,
                hasMore = more.size >= pageSize,
            )
        }
    }

    /** 读取某次提交的改动详情；回调方式返回，调用方负责展示 */
    fun loadCommitDetail(sha: String, onResult: (CommitDetail?) -> Unit) {
        val r = repo ?: return
        viewModelScope.launch {
            val detail = withContext(gitThread) {
                runCatching { r.commitDetail(sha) }.getOrNull()
            }
            onResult(detail)
        }
    }

    /** 清掉一次性提示（空仓库也要能清，否则 Snackbar 显示后消息一直挂着） */
    fun consumeMessage() {
        when (val s = _state.value) {
            is LocalUiState.Ready -> if (s.message != null) _state.value = s.copy(message = null)
            is LocalUiState.EmptyRepo -> if (s.message != null) _state.value = s.copy(message = null)
            else -> Unit
        }
    }

    override fun onCleared() {
        super.onCleared()
        runCatching { repo?.close() }
        repo = null
        runCatching { (gitThread as? kotlinx.coroutines.ExecutorCoroutineDispatcher)?.close() }
    }

    private companion object {
        const val TAG = "LocalRepo"
    }

    // ================================================================ 二期操作

    /**
     * 二期的统一写操作模板。
     *
     * 共性：单线程执行 → 重新取 status + log + 二期数据 → 一次性发布。
     * 抽出来是为了让每个具体操作只写"做什么"，不重复样板。
     * [okMessage] 为空表示成功时不弹提示（比如切换分支后界面本身已足够明显）。
     */
    private fun mutate(
        okMessage: String? = null,
        errPrefix: String,
        block: (GitRepo) -> Unit,
    ) {
        val r = repo ?: return
        val ready = _state.value as? LocalUiState.Ready ?: return
        _state.value = ready.copy(busy = true, message = null)
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching {
                    block(r)
                    val st = r.status()
                    st to r.log(0, pageSize)
                }
            }
            result.onSuccess { (st, log) ->
                logLoaded = log.size
                // 先发布一次把 busy 清掉并刷新列表，再补消息
                publish(st, log)
                if (okMessage != null) {
                    (_state.value as? LocalUiState.Ready)?.let {
                        _state.value = it.copy(message = okMessage)
                    }
                }
            }.onFailure { e ->
                AppLog.e(TAG, "$errPrefix: ${e.message}")
                // 失败后重新读一次真实状态：操作可能已经改了仓库的一部分
                // （比如删除到一半失败），沿用旧 status 会显示过期信息
                val fresh = withContext(gitThread) {
                    runCatching { r.status() to r.log(0, pageSize) }.getOrNull()
                }
                if (fresh != null) {
                    _state.value = ready.copy(busy = false)
                    publish(fresh.first, fresh.second)
                } else {
                    _state.value = ready.copy(busy = false)
                }
                // publish 出来的新状态上补错误消息
                when (val cur = _state.value) {
                    is LocalUiState.Ready -> _state.value = cur.copy(
                        message = "$errPrefix：${friendlyError(e)}")
                    is LocalUiState.EmptyRepo -> Unit
                    else -> _state.value = ready.copy(
                        busy = false, message = "$errPrefix：${friendlyError(e)}")
                }
            }
        }
    }

    /**
     * JGit 抛出的异常大多是英文且带堆栈味道，转成用户能看懂的中文。
     * 认不出来就保留原文 —— 不要吞掉信息，用户反馈问题时需要它。
     */
    private fun friendlyError(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("CheckoutConflict", true) || msg.contains("would be overwritten", true) ->
                "有未提交的改动会被覆盖，请先储藏或提交"
            msg.contains("CannotDeleteCurrentBranch", true) -> "不能删除当前所在的分支"
            msg.contains("NotMerged", true) -> "该分支有未合并的提交，需要确认后才能强制删除"
            msg.contains("RefAlreadyExists", true) || msg.contains("already exists", true) ->
                "同名分支已存在"
            msg.contains("InvalidRefName", true) -> "分支名不合法"
            msg.contains("NoHead", true) -> "仓库还没有任何提交"
            msg.contains("index.lock", true) -> "仓库正被其它 git 进程占用，请稍后重试"
            else -> msg.ifBlank { e::class.simpleName ?: "未知错误" }
        }
    }

    // ---------------------------------------------------------------- 分支

    /**
     * 新建分支。
     *
     * [startPoint] 为 null 时从当前 HEAD 拉出；从远程分支检出时必须传入
     * 远程分支全名（如 origin/feature），否则会错误地从当前 HEAD 建分支。
     */
    fun createBranch(name: String, checkout: Boolean = true, startPoint: String? = null) {
        mutate(okMessage = if (checkout) "已创建并切换到 $name" else "已创建分支 $name",
            errPrefix = "创建分支失败") { r ->
            r.createBranch(name, startPoint = startPoint, checkout = checkout)
        }
    }

    fun checkoutBranch(name: String) {
        mutate(okMessage = "已切换到 $name", errPrefix = "切换分支失败") { r -> r.checkout(name) }
    }

    fun deleteBranch(name: String, force: Boolean) {
        mutate(okMessage = "已删除分支 $name", errPrefix = "删除分支失败") { r ->
            r.deleteBranch(name, force = force)
        }
    }

    fun renameBranch(oldName: String?, newName: String) {
        mutate(okMessage = "已重命名为 $newName", errPrefix = "重命名失败") { r ->
            r.renameBranch(newName, oldName)
        }
    }

    // ---------------------------------------------------------------- 标签

    fun createTag(
        name: String,
        message: String?,
        annotated: Boolean,
        authorName: String?,
        authorEmail: String?,
    ) {
        mutate(okMessage = "已创建标签 $name", errPrefix = "创建标签失败") { r ->
            r.createTag(name, message, annotated = annotated,
                authorName = authorName, authorEmail = authorEmail)
        }
    }

    /**
     * 删除标签。
     *
     * @param alsoRemote true = 先把远端 origin 上的同名标签删掉，成功了再删本地；
     *   false = 只删本地（原来的行为）。
     *
     * **顺序是硬要求：先远端、后本地。**
     * 反过来（先删本地）会卡在一个用户救不回来的状态：远端还留着、
     * 本地列表里却没有它了，界面上再也点不到这个标签，只能去命令行或网页删。
     * 现在这个顺序下，远端失败就一个本地都不动，可以直接重试；
     * 万一远端删成功、本地删除失败（极少），再点一次即可 ——
     * 那时远端返回的是 "本来就没有"，仍算成功，等于把状态修正过来。
     *
     * 远端删除走 [GitRemote.deleteRemoteTag]，不 force、不改写历史；
     * 远端本来就没有这个标签也算成功（见该函数的注释）。
     */
    fun deleteTag(name: String, alsoRemote: Boolean = true) {
        if (!alsoRemote) {
            mutate(okMessage = "已删除标签 $name", errPrefix = "删除标签失败") { r -> r.deleteTag(name) }
            return
        }
        runNetwork("删除标签") { r ->
            val remote = GitRemote.deleteRemoteTag(r, name, token = tokenProvider())
            if (remote is OpResult.Failed) {
                // 远端没删掉就到此为止：本地标签保持原样，用户可以直接重试
                remote
            } else {
                val remoteMsg = (remote as? OpResult.Done)?.message ?: "远端标签已删除"
                runCatching { r.deleteTag(name) }.fold(
                    onSuccess = { OpResult.Done("$remoteMsg，本地标签 $name 也已删除") },
                    onFailure = { e ->
                        AppLog.w(TAG, "远端标签已删除但本地删除失败 $name：${e.message}")
                        OpResult.Failed("$remoteMsg，但本地标签删除失败：${e.message}")
                    },
                )
            }
        }
    }

    // ---------------------------------------------------------------- 储藏

    fun stash(message: String?) {
        val r = repo ?: return
        val ready = _state.value as? LocalUiState.Ready ?: return
        _state.value = ready.copy(busy = true, message = null)
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching {
                    val created = r.stash(message)
                    Triple(created, r.status(), r.log(0, pageSize))
                }
            }
            result.onSuccess { (created, st, log) ->
                logLoaded = log.size
                publish(st, log)
                if (!created) {
                    (_state.value as? LocalUiState.Ready)?.let {
                        _state.value = it.copy(message = "没有可储藏的改动")
                    }
                }
            }.onFailure { e ->
                _state.value = ready.copy(busy = false, message = "储藏失败：${friendlyError(e)}")
            }
        }
    }

    fun stashApply(index: Int) {
        mutate(okMessage = "已应用储藏", errPrefix = "应用储藏失败") { r -> r.stashApply(index) }
    }

    fun stashPop(index: Int) {
        mutate(okMessage = "已恢复储藏", errPrefix = "恢复储藏失败") { r -> r.stashPop(index) }
    }

    fun stashDrop(index: Int) {
        mutate(okMessage = "已丢弃储藏", errPrefix = "丢弃储藏失败") { r -> r.stashDrop(index) }
    }

    // ---------------------------------------------------------------- 远程

    fun setRemote(name: String, url: String) {
        mutate(okMessage = "已保存远程 $name", errPrefix = "保存远程失败") { r ->
            r.setRemote(name, url)
        }
    }

    fun removeRemote(name: String) {
        mutate(okMessage = "已删除远程 $name", errPrefix = "删除远程失败") { r -> r.removeRemote(name) }
    }

    /**
     * 写入 / 替换 LICENSE 文件。
     *
     * 为什么不是"修改仓库的许可证设置"：GitHub 的 license 字段是从
     * 仓库里的 LICENSE 文件**推断**出来的只读属性，没有任何 API 能直接改它
     * （PATCH /repos 的参数表里没有 license / license_template）。
     * 所以想换许可证，唯一可行的路径就是改这个文件。
     *
     * 注意这不会自动提交：写文件只是产生一个工作区变更，
     * 用户需要在提交页自己确认后提交并推送，与 .gitignore 的处理一致。
     */
    /**
     * 当前仓库里的许可证文件名，没有则为 null。
     *
     * 直接读磁盘（readText 之类的都不涉及），所以同步返回即可，
     * 不必绕 gitThread —— 这只是一次 exists() 检查。
     */
    val licenseFileName: String?
        get() = repo?.licenseFileName()

    fun writeLicense(template: LicenseTemplate, year: String, holder: String) {
        val r = repo ?: return
        if (_state.value !is LocalUiState.Ready && _state.value !is LocalUiState.EmptyRepo) return

        val content = LicenseText.render(template, year, holder)
        if (content == null) {
            // 全文缺失是打包问题，不是用户操作问题，必须明确报出来，
            // 绝不能静默写一个空文件让用户以为自己加上了
            val cur = _state.value
            if (cur is LocalUiState.Ready) {
                _state.value = cur.copy(
                    busy = false,
                    message = "内置许可证全文缺失（${template.key}），无法写入",
                )
            }
            AppLog.e(TAG, "许可证全文缺失：${template.key}")
            return
        }

        viewModelScope.launch {
            // 与 writeGitignore 一样：结果通过返回值带出，不落共享字段
            val result = withContext(gitThread) {
                runCatching {
                    val name = r.writeLicense(content)
                    Triple(name, r.status(), r.log(0, pageSize))
                }
            }
            result.onSuccess { (name, st, log) ->
                logLoaded = log.size
                publish(st, log)
                val msg = "已写入 $name（${template.displayName}），记得提交"
                when (val cur = _state.value) {
                    is LocalUiState.Ready -> _state.value = cur.copy(message = msg)
                    is LocalUiState.EmptyRepo -> Unit
                    else -> Unit
                }
                AppLog.i(TAG, "已写入许可证 $name: ${template.key}")
            }.onFailure { e ->
                val cur = _state.value
                if (cur is LocalUiState.Ready) {
                    _state.value = cur.copy(
                        busy = false,
                        message = "写入 LICENSE 失败：${friendlyError(e)}",
                    )
                }
                AppLog.w(TAG, "写入 LICENSE 失败", e)
            }
        }
    }

    // ------------------------------------------------------- .gitignore / 重建

    fun writeGitignore(profile: IgnoreProfile) {
        val r = repo ?: return
        // 空仓库同样要支持：新仓库恰恰是最需要 .gitignore 的场景
        if (_state.value !is LocalUiState.Ready && _state.value !is LocalUiState.EmptyRepo) return
        viewModelScope.launch {
            val result = withContext(gitThread) {
                // 返回值直接带出来，不落共享字段 —— 避免多线程下的读写竞态
                runCatching {
                    val added = r.writeGitignore(profile)
                    Triple(added, r.status(), r.log(0, pageSize))
                }
            }
            result.onSuccess { (added, st, log) ->
                logLoaded = log.size
                publish(st, log)
                val msg = if (added > 0) "已写入 $added 条忽略规则"
                          else "规则已存在，无需重复写入"
                // publish 之后状态类型可能变了（空仓库仍是 EmptyRepo），
                // 所以提示要先取当前状态再套用，不能复用旧的 ready
                when (val cur = _state.value) {
                    is LocalUiState.Ready -> _state.value = cur.copy(message = msg)
                    is LocalUiState.EmptyRepo -> _state.value = cur.copy(
                        hasGitignore = true,
                        // EmptyRepo 没有 message 字段，忽略规则写入后靠列表刷新体现
                    )
                    else -> Unit
                }
            }.onFailure { e ->
                val cur = _state.value
                if (cur is LocalUiState.Ready) {
                    _state.value = cur.copy(busy = false, message = "生成 .gitignore 失败：${friendlyError(e)}")
                }
            }
        }
    }

    /**
     * 重建损坏的仓库：删除 .git 后重新 init。
     *
     * 破坏性操作 —— 界面必须二次确认后才调到这里。
     * 只删 .git，工作区文件不动。
     */
    fun reinit() {
        val dir = currentPath?.let(::File) ?: return
        // 不要把界面切到 Error 来表示"进行中" —— 那会让用户以为已经失败了。
        // 保留原状态，仅置 busy；重建成功后再整体刷新。
        (_state.value as? LocalUiState.Ready)?.let {
            _state.value = it.copy(busy = true, message = null)
        }
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching {
                    repo?.let { runCatching { it.close() } }
                    repo = null
                    val gitDir = File(dir, ".git")
                    if (gitDir.exists() && !gitDir.deleteRecursively()) {
                        error("无法删除 .git 目录，可能有文件被占用")
                    }
                    GitRepo.openOrInit(dir, initIfNeeded = true)
                }
            }
            result.onSuccess { r ->
                repo = r
                AppLog.i(TAG, "重建仓库 ${dir.absolutePath}")
                val st = withContext(gitThread) { runCatching { r.status() }.getOrNull() }
                if (st != null) {
                    publish(st, emptyList())
                } else {
                    _state.value = LocalUiState.Error("重建后读取失败")
                }
            }.onFailure { e ->
                AppLog.e(TAG, "重建失败: ${e.message}")
                // 重建失败时 .git 可能已被删，原状态已失效，只能显示错误页
                _state.value = LocalUiState.Error("重建失败：${friendlyError(e)}\n\n仓库目录：${dir.absolutePath}")
            }
        }
    }


    /** 当前仓库路径（未打开时为 null）。界面上判断要不要给「重建」入口用 */
    fun currentRepoPath(): String? = currentPath


    // ================================================================ 三期操作

    /**
     * 三期的操作模板：执行一个返回 [OpResult] 的操作，然后刷新状态。
     *
     * 与二期 [mutate] 的区别：这类操作**可能停在中途**（有冲突），
     * 所以不能简单地把结果当成功/失败，要把 OpResult 的三种形态
     * 分别映射成界面提示，并保证冲突列表立刻刷新出来。
     */
    private fun opAction(
        errPrefix: String,
        block: (GitRepo) -> OpResult,
    ) {
        val r = repo ?: return
        val ready = _state.value as? LocalUiState.Ready ?: return
        _state.value = ready.copy(busy = true, message = null)
        viewModelScope.launch {
            val result = withContext(gitThread) {
                runCatching {
                    val op = block(r)
                    Triple(op, r.status(), r.log(0, pageSize))
                }
            }
            result.onSuccess { (op, st, log) ->
                logLoaded = log.size
                publish(st, log)
                val msg = when (op) {
                    is OpResult.Done -> op.message
                    is OpResult.Conflicts -> op.message
                    is OpResult.Failed -> "$errPrefix：${op.message}"
                }
                (_state.value as? LocalUiState.Ready)?.let { _state.value = it.copy(message = msg) }
            }.onFailure { e ->
                AppLog.e(TAG, "$errPrefix: ${e.message}")
                val fresh = withContext(gitThread) {
                    runCatching { r.status() to r.log(0, pageSize) }.getOrNull()
                }
                if (fresh != null) publish(fresh.first, fresh.second)
                (_state.value as? LocalUiState.Ready)?.let {
                    _state.value = it.copy(busy = false, message = "$errPrefix：${friendlyError(e)}")
                }
            }
        }
    }

    // ---------------------------------------------------------------- 合并

    /** 把 [branch] 合并进当前分支 */
    fun merge(branch: String, noFastForward: Boolean = false) {
        opAction("合并失败") { r -> r.merge(branch, noFastForward = noFastForward) }
    }

    fun mergeAbort() {
        opAction("中止合并失败") { r ->
            r.mergeAbort()
            OpResult.Done("已中止合并")
        }
    }

    /**
     * 完成合并提交。
     *
     * 身份取上次输入记住的值 —— 合并提交需要身份，但用户此时
     * 正在冲突页里，再弹一个"填身份"对话框体验很差。
     */
    fun commitMerge(message: String?) {
        opAction("提交合并失败") { r ->
            r.commitMerge(
                message = message,
                name = store.lastName?.takeIf { it.isNotBlank() },
                email = store.lastEmail?.takeIf { it.isNotBlank() },
            )
        }
    }

    // ------------------------------------------------------------ 冲突解决

    fun resolveConflict(path: String, side: ConflictSide) {
        opAction("解决冲突失败") { r ->
            r.resolveConflict(path, side)
            val left = r.conflicts()
            if (left.isEmpty()) OpResult.Done("已解决 $path")
            else OpResult.Done("已解决 $path，还剩 ${left.size} 个")
        }
    }

    /** 手动编辑冲突文件内容后保存并标记为已解决 */
    fun saveResolvedContent(path: String, content: String) {
        opAction("保存失败") { r ->
            r.writeConflictContent(path, content)
            r.markResolved(path)
            val left = r.conflicts()
            if (left.isEmpty()) OpResult.Done("已解决 $path")
            else OpResult.Done("已解决 $path，还剩 ${left.size} 个")
        }
    }

    /** 读冲突文件当前内容（含冲突标记），供编辑器初次加载 */
    fun loadConflictContent(path: String, cb: (String?) -> Unit) {
        val r = repo ?: return run { cb(null) }
        viewModelScope.launch {
            val text = withContext(gitThread) { r.readConflictContent(path) }
            cb(text)
        }
    }

    // ---------------------------------------------------------------- 变基

    fun rebase(upstream: String) {
        opAction("变基失败") { r -> r.rebase(upstream) }
    }

    fun rebaseContinue() {
        opAction("继续变基失败") { r -> r.rebaseContinue() }
    }

    fun rebaseSkip() {
        opAction("跳过失败") { r -> r.rebaseSkip() }
    }

    fun rebaseAbort() {
        opAction("中止变基失败") { r ->
            r.rebaseAbort()
            OpResult.Done("已中止变基")
        }
    }

    // ------------------------------------------------------- 切换版本（reset）

    /**
     * 切换到某个历史版本（版本回退 / 前进）。
     *
     * 在提交历史长按触发；[mode] 由确认弹窗里用户选的那一项决定，
     * 只有 HARD 会丢弃未提交的改动。
     */
    fun switchToVersion(sha: String, mode: ResetMode = ResetMode.MIXED) {
        opAction("切换版本失败") { r ->
            val res = r.resetTo(sha, mode)
            _canUndoReset.value = r.canUndoReset()
            res
        }
    }

    /** 撤销上一次版本切换（前进回去）*/
    fun undoVersionSwitch() {
        opAction("撤销失败") { r ->
            val res = r.undoReset()
            _canUndoReset.value = r.canUndoReset()
            res
        }
    }

    fun cherryPickAbort() {
        opAction("中止拣选失败") { r ->
            r.cherryPickAbort()
            OpResult.Done("已中止拣选")
        }
    }

    // ---------------------------------------------------------------- blame

    /**
     * 加载某个文件的逐行归属。
     *
     * 回调形式与 loadCommitDetail 保持一致，避免为一次性的
     * 查看操作往主状态里塞大对象（blame 可能上千行）。
     */
    fun loadBlame(path: String, cb: (List<com.gitmanager.git.BlameLine>) -> Unit) {
        val r = repo ?: return run { cb(emptyList()) }
        viewModelScope.launch {
            val lines = withContext(gitThread) {
                runCatching { r.blame(path) }.getOrElse { e ->
                    AppLog.e(TAG, "blame 失败: ${e.message}")
                    emptyList()
                }
            }
            cb(lines)
        }
    }

    /**
     * 按当前所处操作状态，中止对应的那个。
     *
     * 界面上只给一个"中止"按钮 —— 用户不关心底层是 merge --abort
     * 还是 rebase --abort，他只知道自己点了"开始"的那个操作要取消。
     */
    fun abortOperation() {
        opAction("中止失败") { r ->
            when (r.operation()) {
                RepoOperation.Merging -> {
                    r.mergeAbort()
                    OpResult.Done("已中止合并")
                }
                RepoOperation.Rebasing -> {
                    r.rebaseAbort()
                    OpResult.Done("已中止变基")
                }
                RepoOperation.CherryPicking -> {
                    r.cherryPickAbort()
                    OpResult.Done("已中止拣选")
                }
                else -> OpResult.Failed("当前没有可以中止的操作")
            }
        }
    }

}
