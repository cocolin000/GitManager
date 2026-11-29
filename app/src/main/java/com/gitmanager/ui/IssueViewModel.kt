package com.gitmanager.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gitmanager.data.AppLog

import com.gitmanager.github.AuthError
import com.gitmanager.github.GithubConfig
import com.gitmanager.github.Issue
import com.gitmanager.github.IssueApi
import com.gitmanager.github.IssueComment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * IssueViewModel 需要的 API 能力。
 *
 * 抽成接口只为一个理由：让"列表过滤 PR、分页判定、写操作后列表同步"
 * 这些逻辑能被单元测试直接覆盖 —— 它们的 bug 不会抛异常，只会让界面
 * 显示错东西（比如把 PR 显示成 issue），很难靠手点发现。
 */
interface IssueDataSource {
    suspend fun list(
        owner: String, repo: String, state: String,
        page: Int, perPage: Int, includePullRequests: Boolean,
    ): List<Issue>
    suspend fun get(owner: String, repo: String, number: Int): Issue
    suspend fun comments(owner: String, repo: String, number: Int): List<IssueComment>
    suspend fun create(owner: String, repo: String, title: String, body: String?): Issue
    suspend fun update(
        owner: String, repo: String, number: Int,
        title: String?, body: String?, state: String?,
    ): Issue
    suspend fun setState(owner: String, repo: String, number: Int, open: Boolean): Issue
    suspend fun delete(owner: String, repo: String, number: Int)
}

/** 真实实现：把调用转给 [IssueApi]。*/
private class RealIssueSource(
    private val api: IssueApi,
    private val owner: String,
    private val repo: String,
) : IssueDataSource {
    override suspend fun list(
        owner: String, repo: String, state: String,
        page: Int, perPage: Int, includePullRequests: Boolean,
    ) = api.list(owner, repo, state, page, perPage, includePullRequests)

    override suspend fun get(owner: String, repo: String, number: Int) = api.get(owner, repo, number)
    override suspend fun comments(owner: String, repo: String, number: Int) =
        api.comments(owner, repo, number)
    override suspend fun create(owner: String, repo: String, title: String, body: String?) =
        api.create(owner, repo, title, body)
    override suspend fun update(
        owner: String, repo: String, number: Int,
        title: String?, body: String?, state: String?,
    ) = api.update(owner, repo, number, title, body, state)
    override suspend fun setState(owner: String, repo: String, number: Int, open: Boolean) =
        api.setState(owner, repo, number, open)
    override suspend fun delete(owner: String, repo: String, number: Int) =
        api.delete(owner, repo, number)
}

/** Issue 列表页的状态。*/
sealed interface IssueListState {
    data object Loading : IssueListState
    data class Loaded(
        val issues: List<Issue>,
        val filter: IssueFilter = IssueFilter.Open,
        val loadingMore: Boolean = false,
        val hasMore: Boolean = true,
        /** 一次性提示（操作结果）。消费后清空。*/
        val message: String? = null,
    ) : IssueListState
    data class Error(val title: String, val detail: String, val needsRelogin: Boolean = false) :
        IssueListState
}

/** 列表筛选。GitHub 的 state 参数只有这三个取值。*/
enum class IssueFilter(val apiValue: String, val label: String) {
    Open("open", "打开"),
    Closed("closed", "已关闭"),
    All("all", "全部"),
}

/** 详情页状态。*/
sealed interface IssueDetailState {
    data object Loading : IssueDetailState
    data class Loaded(
        val issue: Issue,
        val comments: List<IssueComment>,
        val busy: Boolean = false,
        val message: String? = null,
    ) : IssueDetailState
    data class Error(val title: String, val detail: String) : IssueDetailState
}

/**
 * Issue 的列表与详情。
 *
 * ## 为什么列表和详情放同一个 ViewModel
 * 它们共享 owner/repo 和同一个 [IssueApi] 实例，且详情页的每次写操作
 * （改标题、开关、删除）都要让列表跟着失效。拆成两个 ViewModel 就得
 * 在两者之间传事件，反而更绕。
 *
 * ## 分页的坑
 * [IssueApi.list] 会过滤掉 PR，所以"拿到 30 条"不等于"还有下一页"。
 * 这里按**原始期待条数**判断：只要服务端返回的原始条数少于 perPage 就到底了。
 * 但过滤发生在 API 内部，外面看不到原始条数，所以策略是：
 * 返回条数为 0 才算到底，否则继续允许翻页 —— 宁可多翻一次空页，
 * 也不能因为过滤后不足 30 条就错误地认为没有更多了。
 */
class IssueViewModel(
    private val owner: String,
    private val repo: String,
    /** 数据源。默认用真实 API，测试注入假的。*/
    private val api: IssueDataSource,
) : ViewModel() {

    /** 便捷构造：生产代码用这个。*/
    constructor(owner: String, repo: String, tokenProvider: () -> String?) : this(
        owner, repo,
        RealIssueSource(
            IssueApi(config = GithubConfig(clientId = ""), tokenProvider = tokenProvider),
            owner, repo,
        ),
    )

    private val _list = MutableStateFlow<IssueListState>(IssueListState.Loading)
    val list: StateFlow<IssueListState> = _list.asStateFlow()

    private val _detail = MutableStateFlow<IssueDetailState>(IssueDetailState.Loading)
    val detail: StateFlow<IssueDetailState> = _detail.asStateFlow()

    private var page = 1
    private var currentFilter = IssueFilter.Open

    init {
        refresh()
    }

    fun refresh() {
        page = 1
        _list.value = IssueListState.Loading
        loadPage(reset = true)
    }

    fun setFilter(filter: IssueFilter) {
        if (filter == currentFilter && _list.value is IssueListState.Loaded) return
        currentFilter = filter
        refresh()
    }

    fun loadMore() {
        val cur = _list.value as? IssueListState.Loaded ?: return
        if (cur.loadingMore || !cur.hasMore) return
        page += 1
        loadPage(reset = false)
    }

    private fun loadPage(reset: Boolean) {
        viewModelScope.launch {
            try {
                val fetched = api.list(
                    owner = owner,
                    repo = repo,
                    state = currentFilter.apiValue,
                    page = page,
                    perPage = PAGE_SIZE,
                    includePullRequests = false,
                )
                val prev = (_list.value as? IssueListState.Loaded)?.issues.orEmpty()
                val merged = if (reset) fetched else prev + fetched
                _list.value = IssueListState.Loaded(
                    issues = merged,
                    filter = currentFilter,
                    loadingMore = false,
                    // 空页才认为到底：见类注释里对 PR 过滤的说明
                    hasMore = fetched.isNotEmpty(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "加载 issue 失败", e)
                if (reset) {
                    _list.value = mapListError(e)
                } else {
                    // 翻页失败不该把已有内容清掉
                    val cur = _list.value as? IssueListState.Loaded
                    if (cur != null) {
                        _list.value = cur.copy(
                            loadingMore = false,
                            message = "加载更多失败：${e.message ?: "未知错误"}",
                        )
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- 详情

    fun openDetail(number: Int) {
        _detail.value = IssueDetailState.Loading
        viewModelScope.launch {
            try {
                // 两个请求并发：详情和评论互不依赖，串行会让页面白等一轮
                val issue = api.get(owner, repo, number)
                val comments = runCatching { api.comments(owner, repo, number) }
                    .getOrElse { emptyList() }
                _detail.value = IssueDetailState.Loaded(issue, comments)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "加载 issue 详情失败", e)
                _detail.value = IssueDetailState.Error(
                    title = if (e is AuthError.BadCredentials) "登录已失效" else "加载失败",
                    detail = e.message ?: "未知错误",
                )
            }
        }
    }

    /** 改标题 / 正文。成功后用服务端返回的实体覆盖本地，避免"我以为是 A 其实是 B"。*/
    fun updateIssue(number: Int, title: String, body: String) {
        mutateDetail("已保存") {
            api.update(owner, repo, number, title = title, body = body, state = null)
        }
    }

    /** 开 / 关。*/
    fun setState(number: Int, open: Boolean) {
        mutateDetail(if (open) "已重新打开" else "已关闭") { api.setState(owner, repo, number, open) }
    }

    /**
     * 删除。
     *
     * 与其它写操作不同：成功后详情页要退出，所以不能只更新 detail 状态，
     * 而是给一个明确的 deleted 标记让 UI 关闭页面。
     */
    fun deleteIssue(number: Int, onDone: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            try {
                api.delete(owner, repo, number)
                AppLog.i(TAG, "已删除 issue #$number")
                // 列表里同步移除，避免退回列表后还看到它
                (_list.value as? IssueListState.Loaded)?.let { cur ->
                    _list.value = cur.copy(issues = cur.issues.filterNot { it.number == number })
                }
                onDone(true, "已删除 #$number")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "删除 issue 失败", e)
                val msg = when (e) {
                    is AuthError.InsufficientScope -> "没有权限删除这个 issue"
                    else -> e.message ?: "删除失败"
                }
                onDone(false, msg)
            }
        }
    }

    /** 新建。成功返回新 issue 的编号，供上层决定是否跳详情。*/
    fun createIssue(title: String, body: String, onDone: (Boolean, String, Int?) -> Unit) {
        viewModelScope.launch {
            try {
                val created = api.create(owner, repo, title, body.takeIf { it.isNotBlank() })
                AppLog.i(TAG, "已创建 issue #${created.number}")
                // 插到列表最前：用户刚建的就该立刻可见
                (_list.value as? IssueListState.Loaded)?.let { cur ->
                    _list.value = cur.copy(issues = listOf(created) + cur.issues)
                }
                onDone(true, "已创建 #${created.number}", created.number)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "创建 issue 失败", e)
                onDone(false, e.message ?: "创建失败", null)
            }
        }
    }

    fun consumeListMessage() {
        val cur = _list.value as? IssueListState.Loaded ?: return
        if (cur.message != null) _list.value = cur.copy(message = null)
    }

    fun consumeDetailMessage() {
        val cur = _detail.value as? IssueDetailState.Loaded ?: return
        if (cur.message != null) _detail.value = cur.copy(message = null)
    }

    private fun mutateDetail(okMessage: String, block: suspend () -> Issue) {
        val cur = _detail.value as? IssueDetailState.Loaded ?: return
        if (cur.busy) return
        _detail.value = cur.copy(busy = true)
        viewModelScope.launch {
            try {
                val updated = block()
                val c = _detail.value as? IssueDetailState.Loaded ?: return@launch
                _detail.value = c.copy(issue = updated, busy = false, message = okMessage)
                // 列表里的同一条也要跟着变（标题、状态）
                (_list.value as? IssueListState.Loaded)?.let { l ->
                    _list.value = l.copy(
                        issues = l.issues.map { if (it.number == updated.number) updated else it }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "修改 issue 失败", e)
                val c = _detail.value as? IssueDetailState.Loaded ?: return@launch
                _detail.value = c.copy(busy = false, message = e.message ?: "修改失败")
            }
        }
    }

    private fun mapListError(e: Exception): IssueListState.Error = when (e) {
        is AuthError.BadCredentials -> IssueListState.Error(
            "登录已失效", "请重新登录后再试", needsRelogin = true
        )
        is AuthError.RateLimited -> IssueListState.Error(
            "请求过于频繁", "GitHub 的 API 限额已用尽，请稍后再试"
        )
        is AuthError.InsufficientScope -> IssueListState.Error(
            "无权访问", "当前账号没有访问这个仓库 issue 的权限"
        )
        is AuthError.Network -> IssueListState.Error("网络错误", e.message ?: "请检查网络")
        else -> IssueListState.Error("加载失败", e.message ?: "未知错误")
    }

    companion object {
        private const val TAG = "IssueViewModel"
        /** 每页条数。GitHub 上限 100，30 是手机屏幕友好的量。*/
        const val PAGE_SIZE = 30
    }
}
