package com.gitmanager.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gitmanager.data.AppLog
import com.gitmanager.data.TokenStore
import com.gitmanager.github.AuthError
import com.gitmanager.github.Branch
import com.gitmanager.github.Commit
import com.gitmanager.github.GithubConfig
import com.gitmanager.github.Repo
import com.gitmanager.github.CommitDetailResponse
import com.gitmanager.github.Release
import com.gitmanager.github.RepoContent
import com.gitmanager.github.RepoDetailApi
import com.gitmanager.github.SourceArchive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 详情页三个分区各自可独立失败，不能因为 README 挂了就整页空白。*/
sealed interface SectionState<out T> {
    data object Loading : SectionState<Nothing>
    data class Ready<T>(val value: T) : SectionState<T>
    data class Failed(val message: String) : SectionState<Nothing>
}

/**
 * 页面层级。
 *
 * 用手写 enum 而不是 Navigation-Compose：导航深度只有 3 层，
 * 引入导航库会多一层需要验证的抽象（与 LoggedInApp 的取舍一致）。
 * 每个层级各自持有返回逻辑，返回键语义清晰。
 */
enum class DetailPage {
    /** 仓库首页（议题/发行版/代码/提交 入口列表）*/
    Home,

    /** 发行版列表：最新版 + 全部发行版 */
    Releases,

    /** 单个发行版详情 */
    ReleaseDetail,

    /** 代码：文件浏览 */
    Code,

    /** 提交列表 */
    Commits,
}

/**
 * 删除发行版的提交状态。
 *
 * 和「加载列表」的 SectionState 分开：删除是一次性写操作，
 * 需要表达「进行中 / 失败原因 / 已完成」，成功后要触发导航。
 */
data class DeleteReleaseState(
    val running: Boolean = false,
    /** 失败原因；null 表示没失败 */
    val error: String? = null,
    /** 已成功删除的 release id；null 表示还没删成 */
    val deletedId: Long? = null,
)

data class RepoDetailUi(
    val readme: SectionState<String?> = SectionState.Loading,
    val branches: SectionState<List<Branch>> = SectionState.Loading,
    val commits: SectionState<List<Commit>> = SectionState.Loading,
    val releases: SectionState<List<Release>?> = SectionState.Loading,
    val selectedBranch: String? = null,
    /** 当前查看改动的提交 sha； 表示没打开 */
    val openedSha: String? = null,
    val commitDetail: SectionState<CommitDetailResponse>? = null,

    // ---- 导航 ----
    val page: DetailPage = DetailPage.Home,

    // ---- 发行版详情 ----
    /** 正在查看的 release id； 表示没打开详情 */
    val openedReleaseId: Long? = null,

    // ---- 代码浏览 ----
    /** 当前目录路径，"" 表示根目录 */
    val codePath: String = "",
    val codeEntries: SectionState<List<RepoContent>> = SectionState.Loading,
    /** 已展开的文件内容； 表示只看目录 */
    val openedFile: SectionState<RepoContent>? = null,

    // ---- 删除发行版 ----
    /** 删除中的状态；null 表示没在删除 */
    val deletingRelease: DeleteReleaseState? = null,
) {
    /** 最新发行版：GitHub 的 /releases 已按发布时间倒序，第一个就是最新。*/
    val latestRelease: Release?
        get() = (releases as? SectionState.Ready)?.value?.firstOrNull()

    /** 全部发行版（去掉草稿）。*/
    val allReleases: List<Release>
        get() = (releases as? SectionState.Ready)?.value
            ?.filter { !it.draft }
            .orEmpty()

    fun releaseById(id: Long): Release? = allReleases.firstOrNull { it.id == id }
}

/**
 * README 内相对路径的基准地址。
 *
 * GitHub 的 raw 域名能把仓库内任意文件当静态资源取，
 * 所以把 README 里 ./images/a.png 解析到
 * https://raw.githubusercontent.com/{owner}/{repo}/{branch}/images/a.png
 *
 * 用 raw 而不是 github.com/blob：blob 返回的是 HTML 页面，
 * 图片组件拿到的是网页不是图片，必然加载失败。
 */
fun Repo.readmeBaseUrl(branch: String?): String {
    val ref = branch ?: defaultBranch
    return "https://raw.githubusercontent.com/$fullName/$ref/"
}

/** 源码包链接：指向当前选中分支（没选则默认分支）。*/
fun RepoDetailUi.sourceArchives(fullName: String): List<SourceArchive> {
    val ref = selectedBranch ?: "main"
    return SourceArchive.forRepo(fullName, "refs/heads/$ref")
}

class RepoDetailViewModel(
    private val tokenStore: TokenStore,
    private val repo: Repo,
) : ViewModel() {

    private companion object {
        const val TAG = "RepoDetail"
    }

    private val _ui = MutableStateFlow(RepoDetailUi(selectedBranch = repo.defaultBranch))
    val ui: StateFlow<RepoDetailUi> = _ui.asStateFlow()

    private val api = RepoDetailApi(
        config = GithubConfig(clientId = ""),
        tokenProvider = { tokenStore.token() },
    )

    private val owner: String
        get() = repo.owner?.login ?: repo.fullName.substringBefore('/')

    init {
        loadAll()
    }

    fun loadAll() {
        loadReadme()
        loadBranches()
        loadCommits(repo.defaultBranch)
        loadReleases()
    }

    /**
     * 重新拉取发行版列表。
     *
     * 详情页的 ViewModel 挂在 Activity 上、按仓库 id 缓存，退出再进来拿到的是
     * 同一个实例 —— 而 loadReleases 只在 init 里跑过一次。结果就是：
     * 在别处（比如本地仓库的「发布」页签）发过 Release 之后回到这里，
     * 列表还是旧的，非得杀掉 App 才会重新加载。
     *
     * 所以进入发行版页时要主动刷一次。已经是 Loading 状态说明有请求在飞，
     * 不用再发一个重复的。
     */
    fun refreshReleases() {
        if (_ui.value.releases is SectionState.Loading) return
        loadReleases()
    }

    private fun loadReleases() {
        viewModelScope.launch {
            _ui.update { it.copy(releases = SectionState.Loading) }
            _ui.value = try {
                val list = api.releases(owner, repo.name)
                AppLog.i(TAG, "发行版加载成功 ${repo.fullName}：${list?.size ?: 0} 个")
                _ui.value.copy(releases = SectionState.Ready(list))
            } catch (e: AuthError) {
                AppLog.w(TAG, "发行版加载失败 ${repo.fullName}", e)
                _ui.value.copy(releases = SectionState.Failed(friendly(e)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.value.copy(
                    releases = SectionState.Failed(e.message ?: "资源包加载失败")
                )
            }
        }
    }

    private fun loadReadme() {
        viewModelScope.launch {
            _ui.update { it.copy(readme = SectionState.Loading) }
            _ui.value = try {
                val text = api.readme(owner, repo.name)
                AppLog.i(TAG, "README 加载成功 ${repo.fullName}：${text?.length ?: 0} 字符")
                _ui.value.copy(readme = SectionState.Ready(text))
            } catch (e: AuthError) {
                AppLog.w(TAG, "README 加载失败 ${repo.fullName}", e)
                _ui.value.copy(readme = SectionState.Failed(friendly(e)))
            } catch (e: CancellationException) {
                // 取消不是错误：分支切换时旧请求会被取消，不能当成失败展示
                throw e
            } catch (e: Exception) {
                // viewModelScope 里未捕获的异常会直接崩溃进程。
                // README 是首屏并发请求之一，这里漏一个 catch 就是"进详情页闪退"。
                _ui.value.copy(
                    readme = SectionState.Failed(e.message ?: "README 加载失败")
                )
            }
        }
    }

    /**
     * 静默刷新分支列表。
     *
     * 为什么需要它：分支可能在别处被改动（典型场景是在本地仓库里
     * 删掉了远端分支），而本页的 branches 只在打开仓库时加载过一次，
     * 于是「切换频道」里还残留着已经删掉的分支，点了必然失败。
     *
     * 与 loadBranches 的区别：不把状态打回 Loading。
     * 这是后台补一次数据，用户正看着列表，闪成加载中反而更差。
     */
    fun refreshBranches() {
        viewModelScope.launch {
            try {
                val list = api.branches(owner, repo.name, perPage = 100)
                _ui.value = _ui.value.copy(branches = SectionState.Ready(list))
                // 当前选中的分支如果已经不存在了，退回默认分支，
                // 否则后续 loadCommits 会一直 404
                val cur = _ui.value.selectedBranch
                if (cur != null && list.none { it.name == cur } &&
                    list.any { it.name == repo.defaultBranch }
                ) {
                    selectBranch(repo.defaultBranch)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 静默刷新失败不该打断用户正在做的事，保留旧列表
                AppLog.w(TAG, "刷新分支失败 ${repo.fullName}：${e.message}")
            }
        }
    }

    private fun loadBranches() {
        viewModelScope.launch {
            _ui.value = try {
                val list = api.branches(owner, repo.name, perPage = 100)
                _ui.value.copy(branches = SectionState.Ready(list))
            } catch (e: AuthError) {
                _ui.value.copy(branches = SectionState.Failed(friendly(e)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.value.copy(branches = SectionState.Failed(e.message ?: "加载失败"))
            }
        }
    }

    /**
     * 当前生效的提交请求序号。
     *
     * 切换分支时用户可能连续点几下，或进来的同时 init 的 loadAll 还在跑。
     * 这些请求并发返回，若不做保护，**先发出但后返回**的那个会覆盖掉
     * 最新结果 —— 表现成"分支条选中 B，列表显示的是 A 的提交"，
     * 也就是用户看到的"提交记录顺序不对"。
     */
    private var commitRequestSeq = 0

    fun loadCommits(branch: String?) {
        val seq = ++commitRequestSeq
        viewModelScope.launch {
            _ui.update { it.copy(
                selectedBranch = branch ?: repo.defaultBranch,
                commits = SectionState.Loading,
            ) }
            try {
                val list = api.commits(owner, repo.name, branch = branch)
                // 只有最新一次请求才有资格写回结果
                if (seq != commitRequestSeq) return@launch
                AppLog.i(TAG, "提交加载成功 ${repo.fullName}@${branch ?: "default"}：${list.size} 条")
                _ui.update { it.copy(commits = SectionState.Ready(list)) }
            } catch (e: AuthError) {
                if (seq != commitRequestSeq) return@launch
                AppLog.w(TAG, "提交加载失败 ${repo.fullName}", e)
                _ui.update { it.copy(commits = SectionState.Failed(friendly(e))) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (seq != commitRequestSeq) return@launch
                _ui.update { it.copy(
                    commits = SectionState.Failed(e.message ?: "加载失败")
                ) }
            }
        }
    }

    fun selectBranch(branch: String) = loadCommits(branch)

    /**
     * 删除一个发行版。
     *
     * 成功后刷新列表并标记 deletedId，由页面负责退回列表 ——
     * ViewModel 不碰导航。
     *
     * 注意只删 release 本身，tag 和提交都保留；界面必须提示这一点，
     * 否则用户会以为"删了发行版就把那个版本从历史里抹掉了"。
     */
    fun deleteRelease(releaseId: Long) {
        if (_ui.value.deletingRelease?.running == true) return
        _ui.update { it.copy(deletingRelease = DeleteReleaseState(running = true)) }
        viewModelScope.launch {
            try {
                api.deleteRelease(owner, repo.name, releaseId)
                AppLog.i(TAG, "发行版已删除：$releaseId")
                // 先刷新再标记完成：否则退回列表还看得到刚删掉的那条
                loadReleases()
                _ui.update { it.copy(deletingRelease = DeleteReleaseState(deletedId = releaseId)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "删除发行版失败：${e.message}")
                _ui.update {
                    it.copy(
                        deletingRelease = DeleteReleaseState(
                            error = if (e is AuthError) friendly(e) else (e.message ?: "删除失败")
                        )
                    )
                }
            }
        }
    }

    /** 关闭删除结果提示（用户已读完）。*/
    fun clearDeletingRelease() {
        _ui.update { it.copy(deletingRelease = null) }
    }

    /** 打开某条提交的改动详情。重复点同一条不重复请求。*/
    fun openCommit(sha: String) {
        if (_ui.value.openedSha == sha && _ui.value.commitDetail is SectionState.Ready) return
        _ui.update { it.copy(openedSha = sha, commitDetail = SectionState.Loading) }
        viewModelScope.launch {
            try {
                val detail = api.commitDetail(owner, repo.name, sha)
                AppLog.i(TAG, "提交详情加载成功 ${sha.take(7)}：${detail.files.size} 个文件")
                // 用户可能已经关掉或切到别的提交，回填前核对一下
                if (_ui.value.openedSha == sha) {
                    _ui.update { it.copy(commitDetail = SectionState.Ready(detail)) }
                }
            } catch (e: AuthError) {
                AppLog.w(TAG, "提交详情加载失败 ${sha.take(7)}", e)
                if (_ui.value.openedSha == sha) {
                    _ui.update { it.copy(commitDetail = SectionState.Failed(friendly(e))) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_ui.value.openedSha == sha) {
                    _ui.update { it.copy(
                        commitDetail = SectionState.Failed(e.message ?: "改动加载失败")
                    ) }
                }
            }
        }
    }

    fun closeCommit() {
        _ui.update { it.copy(openedSha = null, commitDetail = null) }
    }

    // ================= 导航 =================

    /**
     * 进入某个页面。
     *
     * 进「代码」时自动拉根目录：用户点了就是想知道有什么文件，
     * 让他再点一次「加载」是多余的一步。
     */
    fun navigateTo(page: DetailPage) {
        _ui.update { it.copy(page = page) }
        // 进页面时若数据还没就绪就补一次加载。
        // 不能只依赖 init 里的 loadAll()：那次请求可能失败或超时（弱网很常见），
        // 用户点进来会一直停在 Failed/Loading，必须手动重试才看得到 ——
        // 表现为「切走再切回来数据才出现」。
        when (page) {
            DetailPage.Code ->
                if (_ui.value.codeEntries !is SectionState.Ready) loadCode("")

            DetailPage.Commits ->
                if (_ui.value.commits !is SectionState.Ready) {
                    loadCommits(_ui.value.selectedBranch)
                }

            else -> Unit
        }
    }

    /**
     * 返回上一级。
     *
     * 规则见 [backState]，这里只负责写回状态。
     */
    fun navigateBack(): Boolean {
        val (next, handled) = backState(_ui.value)
        if (handled) _ui.value = next
        return handled
    }

    // ================= 发行版 =================

    fun openRelease(id: Long) {
        _ui.update { it.copy(page = DetailPage.ReleaseDetail, openedReleaseId = id) }
    }

    // ================= 代码浏览 =================

    /** 加载目录。path 为空表示根目录。*/
    fun loadCode(path: String) {
        val ref = _ui.value.selectedBranch ?: repo.defaultBranch
        viewModelScope.launch {
            _ui.update { it.copy(
                codePath = path,
                codeEntries = SectionState.Loading,
                openedFile = null,
            ) }
            try {
                val list = api.contentList(owner, repo.name, path, ref)
                AppLog.i(TAG, "目录加载成功 ${repo.fullName}:${path.ifBlank { "/" }}：${list?.size ?: 0} 项")
                _ui.update { it.copy(
                    codeEntries = when {
                        list == null -> SectionState.Failed("这个目录不存在或无权访问")
                        // 目录优先 + 名字字母序。Pair 不是 Comparable，
                    // sortedBy 要单个 key，这里用 sortedWith 比较器
                    else -> SectionState.Ready(
                        list.sortedWith(
                            compareBy({ if (it.isDir) 0 else 1 }, { it.name.lowercase() })
                        )
                    )
                    },
                ) }
            } catch (e: AuthError) {
                AppLog.w(TAG, "目录加载失败 ${repo.fullName}:${path.ifBlank { "/" }}", e)
                _ui.update { it.copy(codeEntries = SectionState.Failed(friendly(e))) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(
                    codeEntries = SectionState.Failed(e.message ?: "目录加载失败")
                ) }
            }
        }
    }

    /** 点条目：目录就进去，文件就打开预览。*/
    fun openCodeEntry(entry: RepoContent) {
        if (entry.isDir) {
            loadCode(entry.path)
        } else {
            openFile(entry.path)
        }
    }

    fun openFile(path: String) {
        val ref = _ui.value.selectedBranch ?: repo.defaultBranch
        _ui.update { it.copy(openedFile = SectionState.Loading) }
        viewModelScope.launch {
            try {
                val file = api.contentFile(owner, repo.name, path, ref)
                AppLog.i(TAG, "文件加载成功 $path：${file?.size ?: 0} 字节")
                _ui.update { it.copy(
                    openedFile = if (file == null) {
                        SectionState.Failed("文件不存在或无权访问")
                    } else {
                        SectionState.Ready(file)
                    },
                ) }
            } catch (e: AuthError) {
                AppLog.w(TAG, "文件加载失败 $path", e)
                _ui.update { it.copy(openedFile = SectionState.Failed(friendly(e))) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(
                    openedFile = SectionState.Failed(e.message ?: "文件加载失败")
                ) }
            }
        }
    }

    fun closeFile() {
        _ui.update { it.copy(openedFile = null) }
    }

    private fun friendly(e: AuthError): String = when (e) {
        is AuthError.BadCredentials -> "登录已失效，请重新登录"
        is AuthError.RateLimited -> "API 限额已用尽，请稍后再试"
        is AuthError.InsufficientScope -> "当前授权缺少访问该仓库的权限"
        is AuthError.Network -> "网络不可用：${e.message}"
        else -> e.message ?: "加载失败"
    }
}

/**
 * 返回键的下一状态（纯函数）。
 *
 * 抽成纯函数的原因：返回规则是最容易写错、又最不容易被发现的逻辑
 * （错了的表现是"按返回退得太多/太少"）。放在 ViewModel 里就只能
 * 靠 Android 环境测，而它本质是纯数据变换。
 *
 * 规则：
 *   文件预览 → 关闭预览，留在代码页（用户还要看同目录别的文件）
 *   发行版详情 → 回到发行版列表
 *   其他子页 → 回仓库首页
 *   首页 → 不处理，交给上层退出仓库
 *
 * @return (下一状态, 是否消费了返回事件)
 */
fun backState(ui: RepoDetailUi): Pair<RepoDetailUi, Boolean> = when {
    ui.page == DetailPage.Home -> ui to false
    ui.page == DetailPage.Code && ui.openedFile != null -> ui.copy(openedFile = null) to true
    ui.page == DetailPage.ReleaseDetail ->
        ui.copy(page = DetailPage.Releases, openedReleaseId = null) to true
    else -> ui.copy(page = DetailPage.Home, openedReleaseId = null) to true
}
