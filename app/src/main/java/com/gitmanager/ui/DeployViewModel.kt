package com.gitmanager.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gitmanager.data.AppLog
import com.gitmanager.data.TokenStore
import com.gitmanager.github.AuthError
import com.gitmanager.github.GithubConfig
import com.gitmanager.github.PagesApi
import com.gitmanager.github.PagesSite
import com.gitmanager.github.Repo
import com.gitmanager.github.RepoDetailApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 选定的发布目录里到底有什么。
 *
 * # 为什么必须先查这个
 *
 * Pages 配好了但目录里没有 index.html，站点会**发布成功但打开是 404**。
 * 对用户来说这就是"部署没成功"，而他看不到任何错误 —— 最挫败的结果。
 *
 * 所以启用前先看一眼目录，把结论体现在界面上：
 * 「已检测到 index.html」→ 放心点；
 * 「目录不存在」→ 先提交文件；
 * 「有 README 但没有 index.html」→ 首页会是 README 渲染出来的样子。
 */
sealed interface DirCheck {
    /** 还没查（刚进页面）*/
    data object Unknown : DirCheck

    data object Loading : DirCheck

    /** 目录不存在。选 /docs 但仓库里没有 docs 目录时就是这种。*/
    data object Missing : DirCheck

    /** 目录存在，但没有 index.html。*/
    data class NoIndex(
        val hasReadme: Boolean,
        val entryCount: Int,
    ) : DirCheck

    /** 有 index.html，可以发布。*/
    data class Ready(val hasJekyllConfig: Boolean) : DirCheck

    /** 检查本身失败（网络等）——不等于目录有问题，不拦用户。*/
    data class Failed(val message: String) : DirCheck

    companion object {
        /**
         * 从目录里的文件名判断能不能发布。
         *
         * 抽成纯函数是为了能测：这段的结论直接决定用户会不会拿到一个
         * 404 站点，而它在界面上只表现为一行小字 —— 写错了没人发现。
         *
         * @param names 目录下的文件名（**不是**完整路径）
         */
        fun judge(names: List<String>): DirCheck {
            val hasIndex = names.any { it.equals("index.html", ignoreCase = true) }
            val hasReadme = names.any { it.lowercase().startsWith("readme") }
            val hasJekyll = names.any { it == "_config.yml" || it == "_config.yaml" }
            return if (hasIndex) {
                Ready(hasJekyllConfig = hasJekyll)
            } else {
                NoIndex(hasReadme = hasReadme, entryCount = names.size)
            }
        }
    }
}

data class DeployUi(
    /** 首次加载中（查站点 + 分支 + 目录）*/
    val loading: Boolean = true,
    val loadError: String? = null,
    /** null = 还没有 Pages 站点（GET 返回 404）*/
    val site: PagesSite? = null,
    val branches: List<String> = emptyList(),
    /** 当前选中的分支 */
    val branch: String = "",
    /** 当前选中的发布目录：只会是 "/" 或 "/docs" */
    val path: String = PagesApi.DEFAULT_PATH,
    val dirCheck: DirCheck = DirCheck.Unknown,
    /** 写操作进行中（启用/更新/停用）*/
    val busy: Boolean = false,
    /** 写操作失败的原因 */
    val error: String? = null,
    /** 写操作成功的提示 */
    val notice: String? = null,
) {
    val deployed: Boolean get() = site != null
}

/**
 * 已部署站点的线上配置回填到选择器。
 *
 * 单独抽出来是因为这段有个**极易写错的诱惑**：写成
 * `cur.branch.ifBlank { site.source.branch }` 看起来天经地义，
 * 但 cur.branch 的初始值就是仓库默认分支，永远非空 —— ifBlank 永不成立，
 * 线上配置永远回填不上。用户看到的是"默认值"，与真实配置对不上，
 * 会以为自己配错了或者配置被改了。
 *
 * 抽成纯函数才能测住这个分支。
 *
 * @param firstLoad 首次拿到站点（之前没有 site）
 */
internal fun backfillSource(
    currentBranch: String,
    currentPath: String,
    repoDefaultBranch: String,
    remoteBranch: String?,
    remotePath: String?,
    firstLoad: Boolean,
): Pair<String, String> {
    val rb = remoteBranch?.takeIf { it.isNotBlank() }
    val rp = remotePath?.takeIf { it.isNotBlank() }
    val branch = if (rb != null && (firstLoad || currentBranch == repoDefaultBranch)) rb
    else currentBranch
    val path = if (rp != null && (firstLoad || currentPath == PagesApi.DEFAULT_PATH)) rp
    else currentPath
    return branch to path
}

/**
 * 「部署页面」的状态机。
 *
 * 只做 Pages 配置，**不做文件上传**：Pages API 没有上传端点，它的作用是
 * 指定「用哪个分支的哪个目录当站点源」，文件必须已经在仓库里。
 * 所以整个流程是「用户先提交文件 → 回来选分支/目录 → 启用」。
 */
class DeployViewModel(
    private val tokenStore: TokenStore,
    private val repo: Repo,
) : ViewModel() {

    private companion object {
        const val TAG = "Deploy"
    }

    private val _ui = MutableStateFlow(
        // 分支默认取仓库的默认分支：绝大多数人就是把文件提交到它
        DeployUi(branch = repo.defaultBranch, path = PagesApi.DEFAULT_PATH)
    )
    val ui: StateFlow<DeployUi> = _ui.asStateFlow()

    private val pagesApi = PagesApi(
        config = GithubConfig(clientId = ""),
        tokenProvider = { tokenStore.token() },
    )

    private val detailApi = RepoDetailApi(
        config = GithubConfig(clientId = ""),
        tokenProvider = { tokenStore.token() },
    )

    private val owner: String
        get() = repo.owner?.login ?: repo.fullName.substringBefore('/')

    init {
        reload()
    }

    /** 重新读站点状态、分支列表，并复查目录。*/
    fun reload() {
        _ui.update { it.copy(loading = true, loadError = null, error = null) }
        viewModelScope.launch {
            try {
                // 三个请求并发：串行要等三轮，弱网下慢得明显
                val site = pagesApi.get(owner, repo.name)
                val branches = runCatching {
                    detailApi.branches(owner, repo.name, perPage = 100).map { it.name }
                }.getOrDefault(emptyList())

                _ui.update { cur ->
                    // 站点已有发布源时**以它为准**回填选择器。
                    //
                    // 不能写成 `cur.branch.ifBlank { site.source.branch }`：
                    // cur.branch 的初始值就是 repo.defaultBranch，永远非空，
                    // 于是 ifBlank 永不成立 —— 已部署站点的实际配置
                    // 永远不会回填，用户看到的默认值和线上对不上，
                    // 会以为自己配错了或配置被改了。
                    //
                    // 但也不能无条件覆盖：用户已经手动选过分支后又点刷新，
                    // 不该把他的选择冲掉。用首次加载（site 从无到有）区分。
                    val (branch, path) = backfillSource(
                        currentBranch = cur.branch,
                        currentPath = cur.path,
                        repoDefaultBranch = repo.defaultBranch,
                        remoteBranch = site?.source?.branch,
                        remotePath = site?.source?.path,
                        firstLoad = !cur.deployed,
                    )
                    cur.copy(
                        loading = false,
                        site = site,
                        branches = branches,
                        branch = branch,
                        path = path,
                    )
                }
                AppLog.i(TAG, "站点状态：${if (site == null) "未启用" else site.statusText}")
                recheckDir()
            } catch (e: Exception) {
                _ui.update {
                    it.copy(loading = false, loadError = message(e))
                }
                AppLog.w(TAG, "加载 Pages 状态失败", e)
            }
        }
    }

    fun selectBranch(branch: String) {
        _ui.update { it.copy(branch = branch, error = null, notice = null) }
        recheckDir()
    }

    fun selectPath(path: String) {
        _ui.update { it.copy(path = path, error = null, notice = null) }
        recheckDir()
    }

    /** 查选定目录里有什么（有没有 index.html）。*/
    private fun recheckDir() {
        val cur = _ui.value
        val branch = cur.branch
        val path = cur.path
        if (branch.isBlank()) return

        _ui.update { it.copy(dirCheck = DirCheck.Loading) }
        viewModelScope.launch {
            val result = try {
                checkDir(branch, path)
            } catch (e: Exception) {
                DirCheck.Failed(message(e))
            }
            // 期间用户可能又切了分支，只接受与当前选择一致的结果
            _ui.update { latest ->
                if (latest.branch != branch || latest.path != path) latest
                else latest.copy(dirCheck = result)
            }
        }
    }

    private suspend fun checkDir(branch: String, path: String): DirCheck {
        // 根目录的 path 参数要传空串：传 "/" 会被拼成 contents// 而 404
        val dir = if (path == "/" || path.isBlank()) "" else path.trimStart('/')
        val entries = detailApi.contentList(owner, repo.name, dir, branch)
            ?: return DirCheck.Missing

        return DirCheck.judge(entries.map { it.name })
    }

    /** 启用 Pages（此前没有站点）。*/
    fun enable() {
        if (_ui.value.busy) return
        val cur = _ui.value
        _ui.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                val site = pagesApi.enable(owner, repo.name, cur.branch, cur.path)
                AppLog.i(TAG, "已启用 Pages：${site.htmlUrl ?: site.url}")
                _ui.update {
                    it.copy(busy = false, site = site, notice = "已启用，构建通常需要 1–2 分钟")
                }
            } catch (e: Exception) {
                _ui.update { it.copy(busy = false, error = message(e)) }
                AppLog.w(TAG, "启用 Pages 失败", e)
            }
        }
    }

    /** 更新已启用站点的发布源。*/
    fun updateSource() {
        if (_ui.value.busy) return
        val cur = _ui.value
        _ui.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                pagesApi.update(owner, repo.name, cur.branch, cur.path)
                // 改完要重新读一次：PUT 只返回 204，拿不到新配置
                val site = pagesApi.get(owner, repo.name)
                AppLog.i(TAG, "已更新发布源：${cur.branch} ${cur.path}")
                _ui.update {
                    it.copy(busy = false, site = site, notice = "已更新，将重新构建站点")
                }
            } catch (e: Exception) {
                _ui.update { it.copy(busy = false, error = message(e)) }
                AppLog.w(TAG, "更新发布源失败", e)
            }
        }
    }

    /** 停用 Pages。站点会立刻不可访问，所以 UI 侧要二次确认后才调。*/
    fun disable() {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                pagesApi.disable(owner, repo.name)
                AppLog.i(TAG, "已停用 Pages")
                _ui.update {
                    it.copy(busy = false, site = null, notice = "已停用 Pages")
                }
            } catch (e: Exception) {
                _ui.update { it.copy(busy = false, error = message(e)) }
                AppLog.w(TAG, "停用 Pages 失败", e)
            }
        }
    }

    fun clearNotice() = _ui.update { it.copy(notice = null, error = null) }

    /**
     * 错误文案。
     *
     * ⚠️ `InsufficientScope` 直接用 `e.message`：PagesApi 在那里放了
     * 具体原因（"免费账号的私有仓库无法使用 GitHub Pages…"）。
     * 若统一换成"权限不足"，用户就不知道该怎么办了。
     */
    private fun message(e: Throwable): String = when (e) {
        is AuthError.BadCredentials -> "登录已失效，请重新登录"
        is AuthError.RateLimited -> "API 限额已用尽，请稍后再试"
        is AuthError.Network -> "网络不可用：${e.message}"
        is AuthError.InsufficientScope -> e.message ?: "权限不足"
        else -> e.message ?: "操作失败"
    }
}
