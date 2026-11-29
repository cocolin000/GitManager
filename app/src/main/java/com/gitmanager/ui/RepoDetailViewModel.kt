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

/**
 * 编辑发行版的状态。
 *
 * `saving` 和 `error` 分开：保存失败时表单要保留用户输入，
 * 不能因为一次失败就把他写的说明清掉。
 */
data class EditReleaseState(
    /** 本地草稿。所有编辑都先落在这里，点保存才提交。*/
    val draft: ReleaseEditDraft,
    val saving: Boolean = false,
    val error: String? = null,
    /** 已成功保存后的实体； 表示还没保存过 */
    val saved: Release? = null,
    /** 正在改名的附件 id（纯 UI 状态）； 表示没在改名 */
    val renamingAssetId: Long? = null,
    /** 保存进度文案，比如"删除附件 1/2"*/
    val progress: String? = null,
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
    /** 编辑发行版的中途状态； 表示没有在编辑 */
    val editingRelease: EditReleaseState? = null,
) {
    /** 最新发行版：GitHub 的 /releases 已按发布时间倒序，第一个就是最新。*/
    val latestRelease: Release?
        get() = (releases as? SectionState.Ready)?.value?.firstOrNull()

    /** 全部发行版（去掉草稿）。*/
    val allReleases: List<Release>
        get() = (releases as? SectionState.Ready)?.value
            ?.filter { !it.draft }
            .orEmpty()

    /**
     * 按 id 找发行版。**不过滤草稿**。
     *
     * 这里不能用 [allReleases]：那个列表为了列表页展示把草稿滤掉了，
     * 而详情页完全可以打开一个草稿（作者自己要编辑它）。用过滤后的列表
     * 查找会让草稿版详情页一进去就被判定成"不存在"并弹回列表。
     */
    fun releaseById(id: Long): Release? =
        (releases as? SectionState.Ready)?.value?.firstOrNull { it.id == id }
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

    /**
     * 拉取发行版列表。
     *
     * @param keepExisting 为 true 时**不清空**已有列表（不置 Loading）。
     *   这个参数不是优化，是正确性要求：详情页要靠 `releaseById` 找到当前
     *   release，一旦列表变 Loading，`releaseById` 就返回 null，
     *   上层会判定"这个 release 没了"并强制退回列表页 ——
     *   表现为"改个附件名就莫名跳回列表"。
     */
    private fun loadReleases(keepExisting: Boolean = false) {
        viewModelScope.launch {
            if (!keepExisting) {
                _ui.update { it.copy(releases = SectionState.Loading) }
            }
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

    // ==================== 编辑发行版（草稿 → 保存） ====================

    /**
     * 开始编辑：建一份草稿。
     *
     * 从这里到 [saveReleaseEdit] 之前，**所有改动都只存在于内存**，
     * 服务端一点没动。这样用户中途放弃就等于什么都没发生。
     */
    fun beginEditRelease(release: Release) {
        // 按 id 取列表里的最新版本，而不是直接信任传入的对象。
        // 传入的 release 是界面上一帧的快照：保存后刚刷新过列表，
        // 界面还没来得及重组时点"编辑"，拿到的就是旧数据
        // （表现为"刚改完标题，再打开编辑又是旧标题"）。
        val fresh = _ui.value.releaseById(release.id) ?: release
        _ui.update {
            it.copy(editingRelease = EditReleaseState(draft = ReleaseEditDraft(fresh)))
        }
    }

    /** 放弃编辑。不提交任何改动。*/
    fun cancelEditRelease() {
        _ui.update { it.copy(editingRelease = null) }
    }

    /** 改标题（本地）。*/
    fun editTitle(v: String) = updateDraft { it.withTitle(v) }

    /** 改说明（本地）。*/
    fun editBody(v: String) = updateDraft { it.withBody(v) }

    /** 改草稿开关（本地）。*/
    fun editDraftFlag(v: Boolean) = updateDraft { it.withDraft(v) }

    /** 改预发布开关（本地）。*/
    fun editPrerelease(v: Boolean) = updateDraft { it.withPrerelease(v) }

    /** 标记删除附件（本地）。点保存才真删。*/
    fun markAssetDeleted(assetId: Long) = updateDraft { it.markDeleted(assetId) }

    /** 撤销删除标记（本地）。*/
    fun undoAssetDeleted(assetId: Long) = updateDraft { it.undoDelete(assetId) }

    /** 改附件名（本地）。点保存才真改。*/
    fun editAssetName(assetId: Long, newName: String) = updateDraft {
        it.rename(assetId, newName)
    }

    /** 添加待上传文件（本地）。点保存才真传。*/
    fun addAssetFile(file: java.io.File, name: String) = updateDraft { it.addFile(file, name) }

    /** 移除还没上传的待传项（本地）。*/
    fun removePendingAsset(index: Int) = updateDraft { it.removePending(index) }

    /** 打开 / 关闭改名输入框。*/
    fun startRenameAsset(assetId: Long) {
        val cur = _ui.value.editingRelease ?: return
        _ui.update { it.copy(editingRelease = cur.copy(renamingAssetId = assetId)) }
    }

    fun cancelRenameAsset() {
        val cur = _ui.value.editingRelease ?: return
        _ui.update { it.copy(editingRelease = cur.copy(renamingAssetId = null)) }
    }

    private fun updateDraft(f: (ReleaseEditDraft) -> ReleaseEditDraft) {
        val cur = _ui.value.editingRelease ?: return
        if (cur.saving) return
        _ui.update { it.copy(editingRelease = cur.copy(draft = f(cur.draft), error = null)) }
    }

    /**
     * 保存：把草稿里的所有改动一次性提交。
     *
     * 顺序是**先删、再改名、再上传、最后改属性**，理由：
     *  - 先删能给改名和上传腾出名字，避免"删掉旧的同名附件再传新的"这种
     *    常见操作因为重名而 422
     *  - 属性修改放最后：它是唯一"花了钱看不到效果"的一步（不产生新内容），
     *    放最后能让前面的进度提示更有意义
     *
     * 单步失败**不中断**后续步骤，最后一起汇报失败项 —— 否则用户删了 3 个
     * 附件、第 1 个因网络抖动失败就全都回滚，比部分成功更难处理。
     */
    fun saveReleaseEdit() {
        val cur = _ui.value.editingRelease ?: return
        if (cur.saving) return
        val draft = cur.draft
        if (!draft.isDirty) {
            _ui.update { it.copy(editingRelease = cur.copy(error = "没有改动")) }
            return
        }
        _ui.update { it.copy(editingRelease = cur.copy(saving = true, error = null)) }

        viewModelScope.launch {
            val failures = mutableListOf<String>()
            val releaseId = draft.original.id
            var step = 0
            val totalSteps = draft.toDelete.size + draft.toRename.size + draft.toUpload.size

            fun tick(text: String) {
                step++
                _ui.update {
                    it.copy(
                        editingRelease = it.editingRelease?.copy(
                            progress = if (totalSteps > 0) "$text（$step/$totalSteps）" else text
                        )
                    )
                }
            }

            // 1) 删除
            draft.toDelete.forEach { item ->
                tick("删除附件 ${item.asset.name}")
                runCatching { api.deleteReleaseAsset(owner, repo.name, item.asset.id) }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        AppLog.w(TAG, "删除附件失败：${item.asset.name}", e)
                        failures += "删除 ${item.asset.name}：${friendlyOrMsg(e)}"
                    }
            }

            // 2) 改名
            draft.toRename.forEach { (assetId, newName) ->
                tick("重命名附件为 $newName")
                runCatching { api.renameReleaseAsset(owner, repo.name, assetId, newName) }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        AppLog.w(TAG, "附件改名失败：$newName", e)
                        failures += "改名 $newName：${friendlyOrMsg(e)}"
                    }
            }

            // 3) 上传
            draft.toUpload.forEach { item ->
                tick("上传 ${item.name}")
                runCatching {
                    api.uploadAsset(owner, repo.name, releaseId, item.file, assetName = item.name)
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    AppLog.w(TAG, "上传附件失败：${item.name}", e)
                    failures += "上传 ${item.name}：${friendlyOrMsg(e)}"
                }
            }

            // 4) 属性
            val titleChanged = draft.title != draft.original.name.orEmpty()
            val bodyChanged = draft.body != draft.original.body.orEmpty()
            val flagsChanged = draft.draft != draft.original.draft ||
                draft.prerelease != draft.original.prerelease
            // 标题留空在 GitHub 上等价于"用 tag 当标题"，所以空串按 null 处理更符合预期
            var updated: Release? = null
            if (titleChanged || bodyChanged || flagsChanged) {
                tick("保存发行版信息")
                runCatching {
                    api.updateRelease(
                        owner = owner,
                        repo = repo.name,
                        releaseId = releaseId,
                        name = if (titleChanged) draft.title.takeIf { it.isNotBlank() } else null,
                        // 提交前把软换行转成硬换行：用户在输入框按的回车，
                        // 在 Markdown 里只是软换行，渲染时会变成空格。
                        // 详见 ReleaseBodyText 的说明。
                        body = if (bodyChanged) ReleaseBodyText.forSubmit(draft.body) else null,
                        draft = if (draft.draft != draft.original.draft) draft.draft else null,
                        prerelease = if (draft.prerelease != draft.original.prerelease) draft.prerelease else null,
                    )
                }.onSuccess { updated = it }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        AppLog.w(TAG, "更新发行版失败", e)
                        failures += "保存信息：${friendlyOrMsg(e)}"
                    }
            }

            // 刷新：keepExisting 保住当前页不跳走
            loadReleases(keepExisting = true)

            if (failures.isEmpty()) {
                AppLog.i(TAG, "发行版编辑已保存：$releaseId")
                _ui.update {
                    it.copy(
                        editingRelease = it.editingRelease?.copy(
                            saving = false,
                            progress = null,
                            saved = updated ?: it.editingRelease?.draft?.original,
                        )
                    )
                }
            } else {
                // 有失败：把成功的部分也刷新出来，但整体算失败，不自动关对话框
                _ui.update {
                    it.copy(
                        editingRelease = it.editingRelease?.copy(
                            saving = false,
                            progress = null,
                            error = "有 ${failures.size} 项没成功：${failures.joinToString("；")}",
                        )
                    )
                }
            }
        }
    }

    private fun friendlyOrMsg(e: Throwable): String =
        if (e is AuthError) friendly(e) else (e.message ?: "未知错误")

    /** 关闭编辑结果（成功提示或错误都已读）。*/
    fun clearEditingRelease() {
        _ui.update { it.copy(editingRelease = null) }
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
