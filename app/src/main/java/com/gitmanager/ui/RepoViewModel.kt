package com.gitmanager.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gitmanager.data.AppLog
import com.gitmanager.data.TokenStore
import com.gitmanager.github.AuthError
import com.gitmanager.github.CreateRepoRequest
import com.gitmanager.github.GitignoreTemplate
import com.gitmanager.github.LicenseTemplate
import com.gitmanager.github.GithubApiClient
import com.gitmanager.github.GithubConfig
import com.gitmanager.github.Repo
import com.gitmanager.github.RepoDetailApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface RepoListState {
    data object Loading : RepoListState
    data class Loaded(
        val repos: List<Repo>,
        val page: Int,
        val hasMore: Boolean,
        val loadingMore: Boolean = false,
    ) : RepoListState

    data class Empty(val reason: String) : RepoListState

    data class Error(
        val message: String,
        val hint: String?,
        val needsRelogin: Boolean = false,
    ) : RepoListState
}

/**
 * 创建仓库向导。
 *
 * 分两步是照搬网页版的交互（常规 → 配置）：
 * 第一步只填名字和描述，第二步才决定可见性和附加文件。
 * 这样第一次用的人不会被一堆开关吓到，也不会在名字还没想好时
 * 就去纠结许可证选哪个。
 */
sealed interface CreateRepoState {
    /** 向导关闭 */
    data object Idle : CreateRepoState

    /** 第 1 步：常规（名称/描述） */
    data class Basics(
        val name: String = "",
        val description: String = "",
        val error: String? = null,
    ) : CreateRepoState

    /** 第 2 步：配置（可见性/初始化/许可） */
    data class Config(
        val basics: Basics,
        val private: Boolean = false,
        val addReadme: Boolean = false,
        val gitignore: GitignoreTemplate = GitignoreTemplate.None,
        val license: LicenseTemplate? = null,
        val error: String? = null,
    ) : CreateRepoState

    /** 提交中 */
    data class Creating(val config: Config) : CreateRepoState

    /** 创建成功 */
    data class Done(val repo: Repo) : CreateRepoState

    /** 创建失败（保留向导内容，让用户改完能再试） */
    data class Failed(val config: Config, val message: String, val needsRelogin: Boolean = false) :
        CreateRepoState
}

class RepoViewModel(
    private val tokenStore: TokenStore,
    /** 操作成功后是否自动重新拉取列表。由设置页的开关控制。*/
    private val autoRefresh: () -> Boolean = { true },
) : ViewModel() {

    private val _state = MutableStateFlow<RepoListState>(RepoListState.Loading)
    val state: StateFlow<RepoListState> = _state.asStateFlow()

    private val _account = MutableStateFlow<String?>(tokenStore.userName())
    val account: StateFlow<String?> = _account.asStateFlow()

    private val _accountAvatar = MutableStateFlow<String?>(tokenStore.userAvatar())
    val accountAvatar: StateFlow<String?> = _accountAvatar.asStateFlow()

    private val _create = MutableStateFlow<CreateRepoState>(CreateRepoState.Idle)
    val create: StateFlow<CreateRepoState> = _create.asStateFlow()

    private val api: GithubApiClient = GithubApiClient(
        config = GithubConfig(clientId = ""),
        tokenProvider = { tokenStore.token() },
    )

    init {
        load()
        refreshAccount()
    }

    /** 拿一次当前账号名用于顶部展示。失败不影响主流程。*/
    private fun refreshAccount() {
        viewModelScope.launch {
            runCatching {
                val u = api.getCurrentUser()
                _account.value = u.login
                _accountAvatar.value = u.avatarUrl
                tokenStore.saveUser(u.login, u.avatarUrl)
                // 顺带修正历史遗留：若之前存的账号名和当前 token 对不上，
                // 说明数据串了，清掉重载，避免展示别人的仓库。
                val stored = tokenStore.userName()
                if (stored != null && stored != u.login) load()
            }.onFailure { e ->
                // 规范 §7.6：不许静默吞异常。
                // 账号名取不到不该中断主流程，但要留痕且清掉过期缓存，
                // 否则顶栏会一直显示上一个账号的名字。
                AppLog.w("RepoViewModel", "获取账号信息失败", e)
                _account.value = null

            }
        }
    }

    fun load() {
        viewModelScope.launch {
            _state.value = RepoListState.Loading
            try {
                val repos = api.listMyRepos(page = 1, perPage = PER_PAGE)
                AppLog.i(TAG, "仓库列表加载成功：${repos.size} 个")
                _state.value = if (repos.isEmpty()) {
                    RepoListState.Empty("这个账号下没有可访问的仓库")
                } else {
                    RepoListState.Loaded(repos, page = 1, hasMore = repos.size >= PER_PAGE)
                }
            } catch (e: AuthError) {
                AppLog.w(TAG, "仓库列表加载失败", e)
                _state.value = mapError(e)
            } catch (e: Exception) {
                AppLog.e(TAG, "仓库列表加载异常", e)
                _state.value = RepoListState.Error("加载失败：${e.message}", null)
            }
        }
    }

    fun loadMore() {
        val cur = _state.value
        if (cur !is RepoListState.Loaded || !cur.hasMore || cur.loadingMore) return

        viewModelScope.launch {
            _state.value = cur.copy(loadingMore = true)
            try {
                val next = api.listMyRepos(page = cur.page + 1, perPage = PER_PAGE)
                _state.value = cur.copy(
                    repos = cur.repos + next,
                    page = cur.page + 1,
                    hasMore = next.size >= PER_PAGE,
                    loadingMore = false,
                )
            } catch (e: AuthError) {
                // 分页失败不要清空已有列表
                _state.value = cur.copy(loadingMore = false)
            } catch (e: Exception) {
                _state.value = cur.copy(loadingMore = false)
            }
        }
    }

    // ============================================================ 创建仓库

    fun startCreate() {
        _create.value = CreateRepoState.Basics()
    }

    fun cancelCreate() {
        _create.value = CreateRepoState.Idle
    }

    fun updateBasics(name: String, description: String) {
        val cur = _create.value
        if (cur is CreateRepoState.Basics) {
            // 编辑时清掉上一次的报错，否则用户改对了还看到红字
            _create.value = cur.copy(name = name, description = description, error = null)
        }
    }

    /** 第 1 步 → 第 2 步。名称为空时留在原地提示。 */
    fun toConfig() {
        val cur = _create.value
        if (cur !is CreateRepoState.Basics) return

        val err = CreateRepoRequest(name = cur.name, description = cur.description).validate()
        if (err != null) {
            _create.value = cur.copy(error = err)
            return
        }
        _create.value = CreateRepoState.Config(basics = cur)
    }

    /** 第 2 步 → 第 1 步（回退保留已填内容） */
    fun backToBasics() {
        val cur = _create.value
        if (cur is CreateRepoState.Config) _create.value = cur.basics
    }

    fun updateConfig(
        private: Boolean? = null,
        addReadme: Boolean? = null,
        gitignore: GitignoreTemplate? = null,
        license: LicenseTemplate? = null,
        clearLicense: Boolean = false,
    ) {
        val cur = _create.value
        if (cur !is CreateRepoState.Config) return
        _create.value = cur.copy(
            private = private ?: cur.private,
            addReadme = addReadme ?: cur.addReadme,
            gitignore = gitignore ?: cur.gitignore,
            license = if (clearLicense) null else (license ?: cur.license),
            error = null,
        )
    }

    fun submitCreate() {
        val cur = _create.value
        val config = when (cur) {
            is CreateRepoState.Config -> cur
            is CreateRepoState.Failed -> cur.config
            else -> return
        }

        _create.value = CreateRepoState.Creating(config)
        viewModelScope.launch {
            try {
                val repo = api.createRepo(
                    CreateRepoRequest(
                        name = config.basics.name.trim(),
                        description = config.basics.description.trim().ifBlank { null },
                        private = config.private,
                        autoInit = config.addReadme,
                        gitignoreTemplate = config.gitignore.key.ifBlank { null },
                        licenseTemplate = config.license?.key,
                    )
                )
                AppLog.i(TAG, "创建仓库成功：${repo.fullName}")
                _create.value = CreateRepoState.Done(repo)
                // 列表里插到最前面，不用等下一次刷新 ——
                // 用户刚创建的仓库理应立刻可见
                (_state.value as? RepoListState.Loaded)?.let { loaded ->
                    _state.value = loaded.copy(repos = listOf(repo) + loaded.repos)
                }
            } catch (e: AuthError) {
                AppLog.w(TAG, "创建仓库失败", e)
                val needsRelogin = e is AuthError.BadCredentials || e is AuthError.InsufficientScope
                _create.value = CreateRepoState.Failed(
                    config = config,
                    message = e.message ?: "创建失败",
                    needsRelogin = needsRelogin,
                )
            } catch (e: Exception) {
                AppLog.e(TAG, "创建仓库异常", e)
                _create.value = CreateRepoState.Failed(config, "创建失败：${e.message}")
            }
        }
    }

    // ====================================================== 仓库操作（长按菜单）

    /**
     * 删除远端仓库。
     *
     * 成功后从列表里移除。失败不影响列表：仓库还在，只是没删掉。
     */
    fun deleteRepo(repo: Repo, onDone: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            try {
                api.deleteRepo(repo.fullName)
                AppLog.i(TAG, "已删除仓库 ${repo.fullName}")
                (_state.value as? RepoListState.Loaded)?.let { loaded ->
                    _state.value = loaded.copy(
                        repos = loaded.repos.filterNot { it.id == repo.id }
                    )
                }
                onDone(true, "已删除 ${repo.name}")
                // 本地先移除只是乐观更新：GitHub 那边的关联数据（fork 关系、
                // 转移记录）可能让列表整体顺序变化，重新拉一次才是真实状态
                refreshAfterMutation()
            } catch (e: AuthError) {
                AppLog.w(TAG, "删除仓库失败", e)
                onDone(false, e.message ?: "删除失败")
            } catch (e: Exception) {
                AppLog.e(TAG, "删除仓库异常", e)
                onDone(false, "删除失败：${e.message}")
            }
        }
    }

    /**
     * 重命名仓库 / 更改可见性。
     *
     * 用服务端返回的 Repo 覆盖列表里那一项 —— 改名后 fullName 变了，
     * 不能只改 name 字段，否则后续所有基于 fullName 的请求都会 404。
     */
    fun updateRepo(
        repo: Repo,
        newName: String? = null,
        private: Boolean? = null,
        defaultBranch: String? = null,
        onDone: (Boolean, String) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val updated = api.updateRepo(
                    repo.fullName,
                    newName = newName,
                    private = private,
                    defaultBranch = defaultBranch,
                )
                AppLog.i(TAG, "已更新仓库 ${repo.fullName} → ${updated.fullName}")
                (_state.value as? RepoListState.Loaded)?.let { loaded ->
                    _state.value = loaded.copy(
                        repos = loaded.repos.map {
                            // 用 id 匹配：改名后 name/fullName 都变了，
                            // 用它们做 key 会找不到自己
                            if (it.id == repo.id) updated else it
                        }
                    )
                }
                val what = when {
                    newName != null && private != null -> "已更新名称和可见性"
                    newName != null -> "已重命名为 $newName"
                    defaultBranch != null -> "默认分支已改为 $defaultBranch"
                    else -> if (private == true) "已设为私有" else "已设为公开"
                }
                onDone(true, what)
                refreshAfterMutation()
            } catch (e: AuthError) {
                AppLog.w(TAG, "更新仓库失败", e)
                onDone(false, e.message ?: "更新失败")
            } catch (e: Exception) {
                AppLog.e(TAG, "更新仓库异常", e)
                onDone(false, "更新失败：${e.message}")
            }
        }
    }

    /**
     * 拉某个远端仓库的分支名列表。
     *
     * 给「设为默认分支」用：默认分支必须从已存在的分支里选，
     * 手打会因为分支不存在被 GitHub 以 422 拒绝，而 422 的报错
     * （"Validation Failed"）对用户没有任何指向性。
     */
    suspend fun branchNames(repo: Repo): List<String> {
        val owner = repo.fullName.substringBefore('/')
        val name = repo.fullName.substringAfter('/', repo.name)
        // 一次取满 100 条：GitHub 分支接口上限就是 100/页，
        // 再多要翻页，而"选默认分支"这个场景几乎不会看第二页
        return RepoDetailApi(
            config = GithubConfig(clientId = ""),
            tokenProvider = { tokenStore.token() },
        ).branches(owner, name, perPage = 100).map { it.name }
    }

    /**
     * 变更类操作成功后的自动刷新。
     *
     * 本地列表在 deleteRepo / updateRepo 里已经做了乐观更新，
     * 但那只覆盖了"我们以为会变的部分"。真实列表还受 fork 数、
     * 更新时间排序、服务端其他状态影响，不重新拉一次，
     * 用户看到的就是一份"看起来对但其实是猜的"数据。
     *
     * 用 load() 而不是重新发一次分页请求：变更后页码很可能已经错位
     * （删掉一个仓库，第 2 页的数据就整体前移了）。
     */
    private fun refreshAfterMutation() {
        if (!autoRefresh()) {
            AppLog.i(TAG, "自动刷新已关闭，跳过变更后的列表刷新")
            return
        }
        load()
    }

    fun logout() {
        // 必须清干净：token、账号名、登录方式全清，
        // 否则下一个账号登录后会读到上一个账号的缓存身份。
        tokenStore.clear()
        _state.value = RepoListState.Loading
        _account.value = null
    }

    private fun mapError(e: AuthError): RepoListState.Error = when (e) {
        is AuthError.BadCredentials -> RepoListState.Error(
            "登录已失效", "Token 可能被撤销或过期，请重新登录。", needsRelogin = true
        )
        is AuthError.RateLimited -> RepoListState.Error(
            e.message, "请稍后再试，或检查 token 是否有更高限额。"
        )
        is AuthError.InsufficientScope -> RepoListState.Error(
            e.message, "授权缺少 repo 权限，请重新登录并授予。", needsRelogin = true
        )
        is AuthError.Network -> RepoListState.Error(
            e.message, "无法访问 api.github.com，请检查网络。"
        )
        else -> RepoListState.Error(e.message ?: "未知错误", null)
    }

    companion object {
        const val PER_PAGE = 30
        private const val TAG = "RepoList"
    }
}
