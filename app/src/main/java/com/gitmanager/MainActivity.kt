package com.gitmanager

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.gitmanager.data.AppLog
import com.gitmanager.data.LocalRepoStore
import com.gitmanager.data.TokenStore
import com.gitmanager.github.Repo
import com.gitmanager.theme.schemeFor
import com.gitmanager.ui.*

class MainActivity : ComponentActivity() {


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tokenStore = TokenStore(applicationContext)
        val settings = com.gitmanager.data.SettingsStore(applicationContext)

        setContent {
            val dark = isSystemInDarkTheme()
            // 主题色是可变状态：在 AppearanceScreen 里改完要立刻生效，
            // 所以用 mutableStateOf 承载，而不是每次重建 Activity
            var accent by remember { mutableStateOf(settings.accent) }

            // 规范 §2.1：颜色只从主题的 colorScheme 取，各页面不得直接引用色板
            MaterialTheme(colorScheme = schemeFor(seed = accent.color, dark = dark)) {
                AppRoot(
                    tokenStore = tokenStore,
                    settingsStore = settings,
                    accent = accent,
                    onAccentChange = { v ->
                        accent = v
                        settings.accent = v
                    },
                )
            }
        }
    }
}

@Composable
private fun AppRoot(
    tokenStore: TokenStore,
    settingsStore: com.gitmanager.data.SettingsStore,
    accent: com.gitmanager.theme.AccentOption,
    onAccentChange: (com.gitmanager.theme.AccentOption) -> Unit,
) {

    // 安全密码是否已设置。用计数器的形式携带，改完密码后能触发重组，
    // 设置页的"已设置/未设置"文案才会跟着变
    var safetyPasswordVersion by remember { mutableIntStateOf(0) }
    val hasSafetyPassword = remember(safetyPasswordVersion) {
        settingsStore.hasSafetyPassword
    }

    // 自动刷新开关：读一次作为初值，改的时候同步写盘。
    // 用 mutableStateOf 而不是直接读 Store：Compose 需要它可观察才会重组。
    var autoRefreshRemote by remember { mutableStateOf(settingsStore.autoRefreshRemote) }
    var autoCheckUpdate by remember { mutableStateOf(settingsStore.autoCheckUpdate) }
    var dangerGuard by remember { mutableStateOf(settingsStore.dangerGuard) }

    // MCP 本地服务。主机挂在 Application 上（Activity 重建不会把它断掉），
    // 所以这里拿到的是同一个实例。
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
        as com.gitmanager.GitManagerApp
    val mcpHost = appContext.mcpHost
    val mcpState by mcpHost.state.collectAsState()
    var mcpEnabled by remember { mutableStateOf(settingsStore.mcpEnabled) }

    // 开关是开着的就把服务拉起来。
    // **必须在这里（UI 组合之后）而不是 Application.onCreate**：
    // Android 12+ 禁止后台启动前台服务，从 Application 启会被系统直接拒掉。
    LaunchedEffect(Unit) { mcpHost.ensureRunningIfEnabled() }

    // McpHost 会自己改 settings.mcpEnabled（例如用户在常驻通知上点「停止」），
    // 状态一变就把开关同步回来，否则界面与真实状态会不一致
    LaunchedEffect(mcpState) { mcpEnabled = settingsStore.mcpEnabled }

    // session 每退出/切换账号就 +1。
    // ViewModel 挂在 Activity 的 ViewModelStore 上，仅靠 loggedIn 切 UI 不会销毁它，
    // 结果就是：A 退出 → B 登录 → 屏幕上还是 A 的仓库。用 key 强制换新实例。
    var session by remember { mutableIntStateOf(0) }
    var loggedIn by remember { mutableStateOf(tokenStore.isLoggedIn()) }

    if (!loggedIn) {
        val vm: LoginViewModel = viewModel(
            key = "login-$session",
            factory = viewModelFactory { initializer { LoginViewModel(tokenStore) } },
        )
        val state by vm.state.collectAsState()

        LaunchedEffect(state) {
            if (state is LoginState.Success) loggedIn = true
        }

        LoginScreen(
            state = state,
            onStart = vm::startLogin,
            onCancel = vm::cancel,
            onPatLogin = vm::loginWithPat,
            onDiagnose = vm::diagnose,
        )
    } else {
        LoggedInApp(
            tokenStore = tokenStore,
            session = session,
            accent = accent,
            onAccentChange = onAccentChange,
            autoRefreshRemote = autoRefreshRemote,
            onAutoRefreshRemoteChange = { v ->
                autoRefreshRemote = v
                settingsStore.autoRefreshRemote = v
            },
            autoCheckUpdate = autoCheckUpdate,
            onAutoCheckUpdateChange = { v ->
                autoCheckUpdate = v
                settingsStore.autoCheckUpdate = v
            },
            dangerGuard = dangerGuard,
            onDangerGuardChange = { v ->
                dangerGuard = v
                settingsStore.dangerGuard = v
            },
            settingsStore = settingsStore,
            mcpHost = mcpHost,
            mcpState = mcpState,
            mcpEnabled = mcpEnabled,
            onMcpEnabledChange = { v ->
                mcpEnabled = v
                mcpHost.setEnabled(v)
            },
            hasSafetyPassword = hasSafetyPassword,
            safetyPasswordVersion = safetyPasswordVersion,
            onSafetyPasswordChange = { safetyPasswordVersion += 1 },
            verifySafetyPassword = { settingsStore.verifySafetyPassword(it) },
            setSafetyPassword = { settingsStore.setSafetyPassword(it) },
            clearSafetyPassword = { settingsStore.clearSafetyPassword() },
            onLoggedOut = {
                session += 1
                loggedIn = false
            },
            onSessionRestart = { session += 1 },
        )
    }
}

/**
 * 登录后的主界面：底栏三 Tab + 详情页。
 *
 * 导航用手写状态而不是 Navigation-Compose：
 * 目前只有「列表 → 详情」一层，引入导航库会让返回栈多一层需要验证的抽象。
 * 层级语义严格按规范附录 H 的七层模型实现。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoggedInApp(
    tokenStore: TokenStore,
    session: Int,
    accent: com.gitmanager.theme.AccentOption,
    onAccentChange: (com.gitmanager.theme.AccentOption) -> Unit,
    autoRefreshRemote: Boolean,
    onAutoRefreshRemoteChange: (Boolean) -> Unit,
    autoCheckUpdate: Boolean,
    onAutoCheckUpdateChange: (Boolean) -> Unit,
    dangerGuard: com.gitmanager.data.DangerGuard,
    onDangerGuardChange: (com.gitmanager.data.DangerGuard) -> Unit,
    hasSafetyPassword: Boolean,
    safetyPasswordVersion: Int,
    onSafetyPasswordChange: () -> Unit,
    verifySafetyPassword: (String) -> Boolean,
    setSafetyPassword: (String) -> Unit,
    clearSafetyPassword: () -> Unit,
    settingsStore: com.gitmanager.data.SettingsStore,
    mcpHost: com.gitmanager.mcp.McpHost,
    mcpState: com.gitmanager.mcp.McpState,
    mcpEnabled: Boolean,
    onMcpEnabledChange: (Boolean) -> Unit,
    onLoggedOut: () -> Unit,
    onSessionRestart: () -> Unit,
) {
    // autoRefresh 用 lambda 读取当前设置值而不是构造时快照：
    // ViewModel 的 key 只绑 session，改了开关不会重建实例，
    // 传值进去的话开关永远停留在打开 App 那一刻的取值
    val vm: RepoViewModel = viewModel(
        key = "repo-$session",
        factory = viewModelFactory {
            initializer { RepoViewModel(tokenStore, autoRefresh = { autoRefreshRemote }) }
        },
    )

    // 检查更新。key 不绑 session：更新检查与账号无关，
    // 换账号没必要重查一次（每日一次的节流也不该被换账号重置）
    val updateVm: UpdateViewModel = viewModel(
        key = "update",
        factory = viewModelFactory {
            initializer {
                UpdateViewModel(
                    settings = settingsStore,
                    currentVersion = BuildConfig.VERSION_NAME,
                    checker = com.gitmanager.update.UpdateChecker(
                        owner = UPDATE_REPO_OWNER,
                        repo = UPDATE_REPO_NAME,
                        // 有 token 就用：能提高 API 限额，没有也能查（公开仓库）
                        tokenProvider = { tokenStore.token() },
                    ),
                )
            }
        },
    )
    // 设置页自己的 ViewModel：承载 API 额度这类"设置页专有"的异步状态。
    // key 不绑 session：额度跟着当前 token 走，但刷新是用户手动点的，
    // 换账号后他再点一次即可，不需要替他把状态清掉
    val settingsVm: SettingsViewModel = viewModel(
        key = "settings",
        factory = viewModelFactory {
            initializer { SettingsViewModel(tokenStore = tokenStore) }
        },
    )
    val rateLimitState by settingsVm.rateLimit.collectAsState()

    val updateState by updateVm.state.collectAsState()
    val pendingAutoUpdate by updateVm.pendingAutoUpdate.collectAsState()

    // 整个登录后界面共用的协程作用域（Snackbar 之类的一次性动作）
    val scope = rememberCoroutineScope()

    /**
     * 登出时顺带吊销服务端 token。
     *
     * 之前只清本机记录，GitHub 侧的 token 一直有效 —— 共享设备上是真实风险。
     * 这里记住实例，避免每次退出都重建 OkHttpClient（它会复用连接池）。
     */
    // 「吊销当前令牌」的二次确认。这是不可逆操作，
    // 且会让本机立刻退出登录，必须确认
    var showRevokeCurrentConfirm by remember { mutableStateOf(false) }

    // 是否在登出时一并吊销服务端 token。默认开：安全优先，
    // 且"退出登录"的常识含义就是"这个凭据不能再用了"
    var revokeOnLogout by remember { mutableStateOf(true) }

    val logoutRevoker = remember(tokenStore) {
        com.gitmanager.data.LogoutRevoker(
            tokenStore = tokenStore,
            api = com.gitmanager.github.CredentialRevokeApi(
                config = com.gitmanager.github.GithubConfig(
                    clientId = BuildConfig.GITHUB_CLIENT_ID,
                ),
            ),
        )
    }

    // 每日首次进入时自动查一次。LaunchedEffect(Unit) 在本次 Activity
    // 生命周期内只跑一次；跨次的"每天一次"由 ViewModel 里的日期判断保证
    LaunchedEffect(Unit) { updateVm.autoCheckIfDue() }

    /**
     * 删除类操作是否需要验证。
     *
     * 这里把"有没有密码"和"用户选了哪一档"合成一个布尔量再往下传，
     * 而不是让每个调用点自己判断 —— 调用点有四五处，各写一遍
     * `if (hasPassword && guard != Never)` 迟早漏掉一处，
     * 而漏掉的表现是"某个删除操作不要密码了"，很难被发现。
     */
    val requirePasswordForDelete = dangerGuard.effective(
        hasPassword = hasSafetyPassword,
        isDelete = true,
    )

    // 本地仓库页的 ViewModel。持有一个打开的 GitRepo，所以生命周期必须
    // 与登录会话绑定（key 带 session），避免换账号后残留旧仓库句柄。
    // LocalContext 要在 composable 环境里取，所以先拿到 applicationContext
    val appCtx = LocalContext.current.applicationContext
    val localVm: LocalRepoViewModel = viewModel(
        key = "local-$session",
        factory = viewModelFactory {
            initializer {
                LocalRepoViewModel(
                    store = LocalRepoStore(appCtx),
                    // 用 lambda 而不是传当前 token 值：账号切换后 token 会变
                    tokenProvider = { tokenStore.token() },
                )
            }
        },
    )
    val state by vm.state.collectAsState()
    val account by vm.account.collectAsState()
    val avatar by vm.accountAvatar.collectAsState()
    val createState by vm.create.collectAsState()

    val context = LocalContext.current
    // Application 实例：日志页需要它拿到 LogFileStore
    val app = context.applicationContext as com.gitmanager.GitManagerApp

    // 三项手动权限的授权概况（设置页「权限获取」一行的副标题）。
    // 每次回到设置页都会重算 —— 用户是「跳出去授权→按返回」回来的，
    // 不重算的话副标题会一直显示"未授权"
    val permissionSummary = buildString {
        append("存储 ").append(if (com.gitmanager.data.AppPermissions.hasStorage(context)) "已授权" else "未授权")
        append(" · 通知 ").append(if (com.gitmanager.data.AppPermissions.hasNotification(context)) "已授权" else "未授权")
        append(" · 悬浮窗 ").append(if (com.gitmanager.data.AppPermissions.hasOverlay(context)) "已授权" else "未授权")
    }

    /**
     * 导出日志走系统分享（规范 D.8）。
     *
     * 不把路径塞给用户，因为 /data/data/... 这种路径对普通用户等于不存在。
     * 失败时明确提示，不静默 —— 用户以为导出成功、实际没拿到文件
     * 会让整个反馈流程失效。
     */
    fun shareLogs(fileName: String, subject: String, content: String) {
        if (content.isBlank()) {
            android.widget.Toast.makeText(context, "没有可导出的日志", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val full = com.gitmanager.data.LogExporter.deviceHeader(context) + "\n" + content
        val intent = com.gitmanager.data.LogExporter.buildShareIntent(
            context = context,
            fileName = fileName,
            content = full,
            subject = subject,
        )
        if (intent == null) {
            android.widget.Toast.makeText(context, "导出失败，请改用复制", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, subject))
        }.onFailure {
            android.widget.Toast.makeText(context, "没有可用的分享应用", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    // enum 不能直接交给 rememberSaveable（Bundle 不认任意类型，
    // 部分版本会抛 IllegalArgumentException）。存 name 字符串最稳。
    var tab by rememberSaveable(stateSaver = AppTabSaver) {
        mutableStateOf(AppTab.Remote)
    }
    // 当前打开的仓库； 表示在列表页
    var openedRepo by remember { mutableStateOf<Repo?>(null) }
    // 长按菜单的目标仓库（远端列表）
    var repoMenu by remember { mutableStateOf<Repo?>(null) }
    // 正在浏览 issue 的仓库（ = 不在 issue 页面）
    var issueRepo by remember { mutableStateOf<Repo?>(null) }
    // 正在配置 Pages 的仓库（ 表示不在部署页面）
    var deployRepo by remember { mutableStateOf<Repo?>(null) }
    // 操作结果的一次性提示
    var repoToast by remember { mutableStateOf<String?>(null) }
    var showLogoutConfirm by remember { mutableStateOf(false) }
    /**
     * 这次弹确认框是因为**登录已失效**，而不是用户主动要退出。
     *
     * 两者要走的动作完全一样（清凭据 → 回登录页），但话术必须不同：
     * 失效时还说"退出当前账号？"会让用户以为是自己点错了什么、
     * 或者担心正在编辑的内容要丢。说清"令牌失效了，需要重新授权"
     * 才能让他明白这不是他的操作造成的。
     */
    var reloginReason by remember { mutableStateOf<String?>(null) }
    // 「我的」页的子页面。用局部状态而不是全局导航库：只在 Mine tab 内部跳转
    var minePage by remember { mutableStateOf(MinePage.Root) }

    // 账号列表用 session/minePage 作 key 重新读取：
    // 切换或删除后这两个值会变，否则页面一直显示改动前的列表
    val accounts = remember(session, minePage) { tokenStore.accounts() }
    // 尚未实现的入口，点了给出明确提示而不是静默无响应
    var pending by remember { mutableStateOf<String?>(null) }
    // 打不开链接时给出提示，不允许静默失败（规范 §7.6）
    var openFailed by remember { mutableStateOf(false) }

    // ---- 部署页面：独立于仓库详情页 ----
    // 同样从长按菜单进入，所以用独立状态而不是 openedRepo 的子页面。
    // 与 issueRepo 互斥：进部署页时 issueRepo 一定是 null。
    deployRepo?.let { target ->
        val deployVm: DeployViewModel = viewModel(
            key = "deploy-${target.id}-$session",
            factory = viewModelFactory { initializer { DeployViewModel(tokenStore, target) } },
        )
        val deployUi by deployVm.ui.collectAsState()
        // repoSnackbar 定义在下面（Scaffold 那一段），这里够不到，
        // 所以本分支自带一个宿主 —— 与 detailVm 分支同样的做法
        val deploySnackbar = remember { SnackbarHostState() }
        Scaffold(snackbarHost = { SnackbarHost(deploySnackbar) }) { _ ->
        DeployScreen(
            repoFullName = target.fullName,
            repoIsPrivate = target.private,
            ui = deployUi,
            onSelectBranch = deployVm::selectBranch,
            onSelectPath = deployVm::selectPath,
            onEnable = deployVm::enable,
            onUpdate = deployVm::updateSource,
            onDisable = deployVm::disable,
            onReload = deployVm::reload,
            onOpenUrl = { url ->
                // 打不开不能静默（规范 §7.6）
                if (!com.gitmanager.util.WebLauncher.open(context, url)) {
                    scope.launch {
                        deploySnackbar.showSnackbar("打不开链接，设备上没有可用的浏览器")
                    }
                }
            },
            onDismissNotice = deployVm::clearNotice,
            onBack = { deployRepo = null },
        )
        }
        return@LoggedInApp
    }

    // ---- Issue 浏览：独立于仓库详情页 ----
    // 从远端列表长按进入，所以它不是 openedRepo 的子页面，
    // 用独立的 issueRepo 状态。两者互斥：进 issue 时 openedRepo 一定是 null。
    issueRepo?.let { target ->
        IssueHost(
            repo = target,
            tokenStore = tokenStore,
            onClose = { issueRepo = null },
        )
        return@LoggedInApp
    }

    // ---- 第 5 层：详情页返回 ----
    // 详情页在整个 Scaffold 之外单独渲染，所以这里只需处理列表页的返回。
    val current = openedRepo
    if (current != null) {
        val detailVm: RepoDetailViewModel = viewModel(
            key = "detail-${current.id}-$session",
            factory = viewModelFactory { initializer { RepoDetailViewModel(tokenStore, current) } },
        )
        val detailUi by detailVm.ui.collectAsState()

        // 链接打不开时用 Snackbar 提示：详情页是独立渲染的分支，
        // 没有 Scaffold 承载，所以这里套一个最小宿主
        val snackbarHost = remember { SnackbarHostState() }
        LaunchedEffect(openFailed) {
            if (openFailed) {
                snackbarHost.showSnackbar("无法打开链接，请检查是否安装了浏览器")
                openFailed = false
            }
        }

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHost) },
        ) { _ ->
            // 链接/下载统一出口：打不开不能静默（规范 §7.6）
            val openUrl: (String) -> Unit = { url ->
                openFailed = !com.gitmanager.util.WebLauncher.open(context, url)
            }

            // 返回：先让子页面消费（文件→目录、详情→列表），
            // 子页面都处理不了才退出仓库详情页。
            val back: () -> Unit = {
                if (!detailVm.navigateBack()) openedRepo = null
            }

            val branch = detailUi.selectedBranch ?: current.defaultBranch
            when (detailUi.page) {
                DetailPage.Home -> RepoDetailScreen(
                    repo = current,
                    ui = detailUi,
                    onBack = { openedRepo = null },
                    onRetry = detailVm::loadAll,
                    onOpenCommit = detailVm::openCommit,
                    onCloseCommit = detailVm::closeCommit,
                    onOpenUrl = openUrl,
                    onOpenReleases = { detailVm.navigateTo(DetailPage.Releases) },
                    onOpenCode = { detailVm.navigateTo(DetailPage.Code) },
                    onOpenCommits = { detailVm.navigateTo(DetailPage.Commits) },
                    onSelectBranch = detailVm::selectBranch,
                    onRefreshBranches = detailVm::refreshBranches,
                )

                DetailPage.Releases -> {
                    // 每次进入这一页都刷一次：列表可能已经在别处被改过
                    // （本地仓库发布/删除 Release），而 ViewModel 是缓存复用的。
                    // 关掉自动刷新的用户在这儿不刷 —— 省流量是关它的主要理由，
                    // 页面上还有「重试」按钮可手动拉
                    LaunchedEffect(Unit) {
                        if (autoRefreshRemote) detailVm.refreshReleases()
                    }
                    ReleasesScreen(
                        repoName = current.name,
                        repoFullName = current.fullName,
                        ui = detailUi,
                        onBack = back,
                        onOpenRelease = detailVm::openRelease,
                        onRetry = detailVm::loadAll,
                        onOpenUrl = openUrl,
                    )
                }

                DetailPage.ReleaseDetail -> {
                    val release = detailUi.openedReleaseId?.let { detailUi.releaseById(it) }
                    if (release == null) {
                        // release 列表被刷新掉了：回到列表，不要停在空白页
                        LaunchedEffect(Unit) { detailVm.navigateBack() }
                    } else {
                        ReleaseDetailScreen(
                            repoName = current.name,
                            repoFullName = current.fullName,
                            release = release,
                            isLatest = release.id == detailUi.latestRelease?.id,
                            onBack = back,
                            onOpenUrl = openUrl,
                            deleting = detailUi.deletingRelease,
                            onDeleteRelease = { detailVm.deleteRelease(release.id) },
                            onClearDeleteResult = detailVm::clearDeletingRelease,
                            onDeleted = { detailVm.navigateBack() },
                            editing = detailUi.editingRelease,
                            onBeginEdit = { detailVm.beginEditRelease(release) },
                            onCancelEdit = detailVm::cancelEditRelease,
                            onSaveEdit = detailVm::saveReleaseEdit,
                            onEditTitle = detailVm::editTitle,
                            onEditBody = detailVm::editBody,
                            onEditDraftFlag = detailVm::editDraftFlag,
                            onEditPrerelease = detailVm::editPrerelease,
                            onMarkAssetDeleted = detailVm::markAssetDeleted,
                            onUndoAssetDeleted = detailVm::undoAssetDeleted,
                            onEditAssetName = detailVm::editAssetName,
                            onAddAssetFile = detailVm::addAssetFile,
                            onRemovePendingAsset = detailVm::removePendingAsset,
                            onStartRenameAsset = detailVm::startRenameAsset,
                            onCancelRenameAsset = detailVm::cancelRenameAsset,
                            onCheckNameConflict = { name, except ->
                                detailUi.editingRelease?.draft
                                    ?.nameConflict(name, except) == true
                            },
                            hasSafetyPassword = requirePasswordForDelete,
                            verifySafetyPassword = verifySafetyPassword,
                        )
                    }
                }


                DetailPage.Code -> CodeScreen(
                    repoName = current.name,
                    branch = branch,
                    ui = detailUi,
                    onBack = back,
                    onOpenEntry = detailVm::openCodeEntry,
                    onGoPath = detailVm::loadCode,
                    onRetry = { detailVm.loadCode(detailUi.codePath) },
                    onCloseFile = detailVm::closeFile,
                )

                DetailPage.Commits -> CommitsScreen(
                    repoName = current.name,
                    branch = branch,
                    ui = detailUi,
                    onBack = back,
                    onOpenCommit = detailVm::openCommit,
                    onCloseCommit = detailVm::closeCommit,
                    onSelectBranch = detailVm::selectBranch,
                    onRetry = { detailVm.loadCommits(detailUi.selectedBranch) },
                )
            }
        }
        return
    }

    // 切换底部 tab 之前，先把**离开的那个** tab 复位到它自己的首页。
    //
    // 这些状态挂在 Activity 层（不是各自页面的 remember），所以不会随页面
    // 被拆掉而消失：不清的话「我的」会停在设置页、本地仓库页会还开着
    // 上次那个仓库，切走再回来看到的是半截而不是首页。
    //
    // 只复位离开的那个：进来的那个 tab 本来就该从它的首页开始
    //（上一次离开时已经复位过了）；首次进入时它还没被打开过。
    val resetTab: (AppTab) -> Unit = { from ->
        when (from) {
            // 仓库详情是整屏渲染（盖住底栏）的，正常情况下切不到别处；
            // 但一旦以后底栏常驻，这里不清就会停在详情页
            AppTab.Remote -> openedRepo = null
            // 忙的时候不打断，交给 VM 自己判断（见 resetToPickerIfIdle）
            AppTab.Local -> localVm.resetToPickerIfIdle()
            AppTab.Mine -> minePage = MinePage.Root
        }
    }

    // ---- 第 6 层：非首页 tab 按返回切回远端 ----
    // 第 7 层（双击退出）用系统默认行为，不拦截。
    // 「我的」子页面要先消费返回（日志/账号管理 → 我的），
    // 否则按返回会直接从子页面跳回仓库列表，层级显得很怪
    BackHandler(enabled = minePage != MinePage.Root) { minePage = MinePage.Root }
    BackHandler(enabled = minePage == MinePage.Root && tab != AppTab.Remote) {
        // 和点底栏一样走复位：返回是"回到上一层"，不是留在原地
        resetTab(tab)
        tab = AppTab.Remote
    }

    // 「吊销当前令牌」确认。
    //
    // 和「退出登录」分开成两个对话框，因为语义不同：
    // 退出的重点是"离开这台设备"，吊销的重点是"这个令牌作废"。
    // 前者失败无所谓，后者是不可逆动作，必须讲清后果。
    if (showRevokeCurrentConfirm) {
        AlertDialog(
            onDismissRequest = { showRevokeCurrentConfirm = false },
            title = { Text("吊销当前令牌？") },
            text = {
                Text(
                    "该令牌会在 GitHub 上立即失效，无法恢复。" +
                        "本机会随即退出登录，下次使用需要重新授权。" +
                        "如果这个令牌还被其他工具共用，它们也会失效。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showRevokeCurrentConfirm = false
                    val login = tokenStore.currentLogin()
                    val token = logoutRevoker.takeToken(login ?: "")
                        ?: tokenStore.token()
                    // 先本地登出（立刻生效），再后台吊销
                    val stillLoggedIn = if (login != null) {
                        tokenStore.removeAccount(login)
                    } else {
                        vm.logout(); false
                    }
                    if (stillLoggedIn) onSessionRestart() else onLoggedOut()
                    if (token != null) {
                        scope.launch {
                            logoutRevoker.revokeToken(token, login ?: "current")
                        }
                    }
                }) { Text("吊销", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showRevokeCurrentConfirm = false }) { Text("取消") }
            },
        )
    }

    if (showLogoutConfirm) {
        AlertDialog(
            onDismissRequest = { showLogoutConfirm = false; reloginReason = null },
            title = { Text(if (reloginReason != null) "需要重新登录" else "退出当前账号？") },
            text = {
                Column {
                    // 多账号下必须讲清楚"只退这一个"，否则用户会担心其他账号被一起清掉
                    Text(
                        when {
                            // 登录失效：讲清原因，并说明要重新授权。
                            // 不能复用"退出"的说法，否则用户会以为是自己的操作
                            reloginReason != null ->
                                "${reloginReason}。需要重新授权后继续使用" +
                                    if (accounts.size > 1) "，其他已保存的账号不受影响。" else "。"
                            accounts.size > 1 ->
                                "将移除 ${account} 的登录凭据，其他已保存的账号不受影响。"
                            else -> "将清除本机保存的登录凭据，下次需要重新授权。"
                        },
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Checkbox(
                            checked = revokeOnLogout,
                            onCheckedChange = { revokeOnLogout = it },
                        )
                        Column(Modifier.weight(1f)) {
                            Text("同时吊销服务器上的令牌", style = MaterialTheme.typography.bodyMedium)
                            // 这句不能省：用户要知道吊销是不可逆的，
                            // 而且如果这个 token 是从别处拿来共用的，吊销会影响别处
                            Text(
                                "吊销后该令牌立即失效、无法恢复。" +
                                    "若这个令牌还被其他工具共用，它们也会失效。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutConfirm = false
                    reloginReason = null
                    val login = tokenStore.currentLogin()

                    // 顺序很关键：必须先把 token 取出来再删本地记录，
                    // 否则删除后就再也拿不到它的 token 去吊销了
                    val tokenToRevoke = if (revokeOnLogout && login != null) {
                        logoutRevoker.takeToken(login)
                    } else {
                        null
                    }

                    // 本地登出立刻生效，不等网络 —— 用户点了退出就该马上退出
                    val stillLoggedIn = if (login != null) {
                        tokenStore.removeAccount(login)
                    } else {
                        vm.logout(); false
                    }
                    if (stillLoggedIn) onSessionRestart() else onLoggedOut()

                    // 吊销放到后面，后台跑。失败也不影响已经完成的登出
                    if (tokenToRevoke != null) {
                        scope.launch { logoutRevoker.revokeToken(tokenToRevoke, login!!) }
                    }
                }) { Text(if (reloginReason != null) "重新登录" else "退出", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutConfirm = false; reloginReason = null }) { Text("取消") }
            },
        )
    }

    pending?.let { name ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(name) },
            text = { Text("这个页面还没做，下一步会补上。") },
            confirmButton = {
                TextButton(onClick = { pending = null }) { Text("知道了") }
            },
        )
    }

    // 创建仓库向导是模态流程：进入后整屏接管，
    // 不渲染 Tab 内容，避免底栏和切 Tab 把它顶掉或叠两层 Scaffold
    if (createState !is CreateRepoState.Idle) {
        CreateRepoScreen(
            state = createState,
            ownerLogin = account,
            onClose = vm::cancelCreate,
            onBasicsChange = vm::updateBasics,
            onNext = vm::toConfig,
            onBackStep = vm::backToBasics,
            onConfigChange = { p, r, g, l, clear ->
                vm.updateConfig(
                    private = p,
                    addReadme = r,
                    gitignore = g,
                    license = l,
                    clearLicense = clear,
                )
            },
            onSubmit = vm::submitCreate,
            onRetryAfterLogin = { vm.cancelCreate(); showLogoutConfirm = true },
        )
        return
    }

    // 操作结果的 Snackbar 宿主。必须挂在 Scaffold 上才可见 ——
    // 只在末尾 showSnackbar 而没有 host 的话，提示会静默丢掉
    val repoSnackbar = remember { SnackbarHostState() }
    LaunchedEffect(repoToast) {
        repoToast?.let {
            repoSnackbar.showSnackbar(it)
            repoToast = null
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(repoSnackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        tab.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    if (tab == AppTab.Remote) {
                        // 新建仓库放在刷新左边：惯例是"创建"在右、
                        // "刷新"最右，但这里刷新是高频操作，放最右更顺手
                        IconButton(
                            onClick = vm::startCreate,
                            // 向导已打开时不再响应，避免叠加
                            enabled = createState is CreateRepoState.Idle,
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "新建仓库")
                        }
                        IconButton(
                            onClick = vm::load,
                            // 加载中禁用，避免连点造成请求叠加（规范 §6.4）
                            enabled = state !is RepoListState.Loading,
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新")
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = {
                            // 点当前这个 tab 不做事：那会把页面硬复位，
                            // 用户明明只想留在原地
                            if (tab != t) {
                                resetTab(tab)
                                tab = t
                            }
                        },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        },
    ) { padding ->
        // 用 padding 而不是再套一层 Box：三个页面各自管理滚动，
        // 外层加滚动容器会破坏 LazyColumn 的回收
        Box(
            Modifier.padding(padding).fillMaxSize(),
        ) {
            when (tab) {
                AppTab.Remote -> RepoScreenContent(
                    state = state,
                    onReload = vm::load,
                    onLoadMore = vm::loadMore,
                    onRepoClick = { openedRepo = it },
                    onRelogin = {
                        reloginReason = "当前令牌已失效"
                        showLogoutConfirm = true
                    },
                    onRepoLongClick = { repoMenu = it },
                )

                AppTab.Local -> LocalRepoScreen(
                    vm = localVm,
                    // 已加载的远端仓库列表：clone 时可直接选，免手打地址。
                    // 只取成功加载后的列表；加载中/失败时给空表，
                    // 用户仍可手打地址，功能不受影响
                    remoteRepos = (state as? RepoListState.Loaded)?.repos.orEmpty(),
                    hasSafetyPassword = requirePasswordForDelete,
                    verifySafetyPassword = verifySafetyPassword,
                    accountLogin = account,
                )

                AppTab.Mine -> when (minePage) {
                    MinePage.Root -> MineScreen(
                        account = AccountInfo(
                            login = account ?: "未登录",
                            avatarUrl = avatar,
                            subtitle = null,
                        ),
                        onAccountManage = { minePage = MinePage.Accounts },
                        crashSubtitle = runCatching {
                            app.logFiles.crashFiles().size
                        }.getOrDefault(0).takeIf { it > 0 }?.let { "$it 次崩溃记录" },
                        onCrashLogs = { minePage = MinePage.CrashLogs },
                        onRuntimeLogs = { minePage = MinePage.RuntimeLogs },
                        onSettings = { minePage = MinePage.Settings },
                    )

                    MinePage.Accounts -> AccountsScreen(
                        accounts = accounts,
                        currentLogin = tokenStore.currentLogin(),
                        onBack = { minePage = MinePage.Root },
                        onSwitch = { login ->
                            if (tokenStore.switchTo(login)) {
                                // 必须重建整个会话：ViewModel 挂在 Activity 上，
                                // 只换 token 不会触发它们重新加载，屏幕上还是旧账号的数据
                                onSessionRestart()
                            }
                        },
                        onRemove = { login ->
                            // 同退出登录：必须趁记录还在时取出"这一个"账号的 token。
                            // 用 tokenOf(login) 而不是 token() —— 后者是当前账号的，
                            // 移除其他账号时会吊销错人，把当前账号踢下线
                            val tokenToRevoke = if (revokeOnLogout) {
                                logoutRevoker.takeToken(login)
                            } else {
                                null
                            }
                            val stillLoggedIn = tokenStore.removeAccount(login)
                            if (stillLoggedIn) {
                                onSessionRestart()
                            } else {
                                onLoggedOut()
                            }
                            if (tokenToRevoke != null) {
                                scope.launch { logoutRevoker.revokeToken(tokenToRevoke, login) }
                            }
                        },
                        onAdd = { minePage = MinePage.Login },
                        revokeOnLogout = revokeOnLogout,
                        onRevokeOnLogoutChange = { revokeOnLogout = it },
                    )

                    MinePage.CrashLogs -> LogsScreen(
                        kind = LogKind.Crash,
                        fileStore = app.logFiles,
                        onBack = { minePage = MinePage.Root },
                        onExport = { content -> shareLogs("crash-logs.txt", "Git 管理器 崩溃日志", content) },
                    )

                    MinePage.RuntimeLogs -> LogsScreen(
                        kind = LogKind.Runtime,
                        fileStore = app.logFiles,
                        onBack = { minePage = MinePage.Root },
                        onExport = { content -> shareLogs("runtime-logs.txt", "Git 管理器 运行日志", content) },
                    )

                    MinePage.Settings -> {
                        SettingsScreen(
                            onBack = { minePage = MinePage.Root },
                            onAppearance = { minePage = MinePage.Appearance },
                            accent = accent,
                            autoRefreshRemote = autoRefreshRemote,
                            onAutoRefreshRemoteChange = onAutoRefreshRemoteChange,
                            hasSafetyPassword = hasSafetyPassword,
                            onSafetyPassword = { minePage = MinePage.SafetyPassword },
                            currentVersion = BuildConfig.VERSION_NAME,
                            updateState = updateState,
                            onCheckUpdate = updateVm::manualCheck,
                            onDismissUpdateResult = updateVm::clearResult,
                            autoCheckUpdate = autoCheckUpdate,
                            onAutoCheckUpdateChange = onAutoCheckUpdateChange,
                            dangerGuard = dangerGuard,
                            onDangerGuard = { minePage = MinePage.DangerGuard },
                            rateLimit = rateLimitState,
                            onRefreshRateLimit = settingsVm::refreshRateLimit,
                            accountLogin = account,
                            mcpEnabled = mcpEnabled,
                            mcpStateText = com.gitmanager.ui.mcpStateText(mcpState, mcpEnabled),
                            onMcpEnabledChange = onMcpEnabledChange,
                            onMcpOpen = { minePage = MinePage.McpServer },
                            onPermissions = { minePage = MinePage.Permissions },
                            permissionSummary = permissionSummary,

                            // 打不开不能静默（规范 §7.6）：NooB 常见，
                            // 用户点了没反应会以为按钮坏了
                            onOpenUrl = { url ->
                                if (!com.gitmanager.util.WebLauncher.open(context, url)) {
                                    scope.launch {
                                        repoSnackbar.showSnackbar("打不开链接，设备上没有可用的浏览器")
                                    }
                                }
                            },
                        )
                    }

                    MinePage.SafetyPassword -> SafetyPasswordScreen(
                        onBack = { minePage = MinePage.Settings },
                        hasPassword = hasSafetyPassword,
                        verify = verifySafetyPassword,
                        onSet = { pw ->
                            setSafetyPassword(pw)
                            onSafetyPasswordChange()
                        },
                        onClear = {
                            clearSafetyPassword()
                            onSafetyPasswordChange()
                        },
                    )

                    MinePage.DangerGuard -> DangerGuardScreen(
                        current = dangerGuard,
                        hasPassword = hasSafetyPassword,
                        verify = verifySafetyPassword,
                        onSelect = onDangerGuardChange,
                        onBack = { minePage = MinePage.Settings },
                    )

                    MinePage.McpServer -> {
                        // 工具列表一次性构造（只读常量），不随重组重建
                        // 含写工具：闸门关闭时界面按分组把它们整组隐藏
                        val mcpTools = remember { mcpHost.allTools(includeWrites = true) }
                        // 端口与令牌都要是**可观察状态**：
                        // 它们是 SharedPreferences 里的普通值，改完不会触发重组，
                        // 直接读 settings 的话界面会停在改之前的值
                        var mcpPort by remember { mutableStateOf(settingsStore.mcpPort) }
                        var mcpToken by remember { mutableStateOf(settingsStore.mcpToken) }
                        var mcpRequireToken by remember { mutableStateOf(settingsStore.mcpRequireToken) }
                        val mcpDisabled by mcpHost.disabledTools.collectAsState()
                        val mcpWriteEnabled by mcpHost.writeEnabled.collectAsState()

                        McpServerScreen(
                            state = mcpState,
                            enabled = mcpEnabled,
                            port = mcpPort,
                            token = mcpToken,
                            requireToken = mcpRequireToken,
                            onToggleRequireToken = { want ->
                                mcpRequireToken = want
                                mcpHost.setRequireToken(want)
                            },
                            disabledTools = mcpDisabled,
                            tools = mcpTools,
                            hasNotificationPermission =
                                com.gitmanager.data.AppPermissions.hasNotification(context),
                            hasOverlayPermission =
                                com.gitmanager.data.AppPermissions.hasOverlay(context),
                            onToggleServer = onMcpEnabledChange,
                            onPortChange = { p ->
                                mcpPort = p
                                settingsStore.mcpPort = p
                                mcpHost.restart()
                            },
                            onResetToken = { mcpToken = settingsStore.resetMcpToken() },
                            onToolToggle = { name, enabled -> mcpHost.setToolEnabled(name, enabled) },
                            onOpenPermissions = { minePage = MinePage.Permissions },
                            writeEnabled = mcpWriteEnabled,
                            hasSafetyPassword = hasSafetyPassword,
                            verifySafetyPassword = verifySafetyPassword,
                            onToggleWrite = mcpHost::setWriteEnabled,
                            onBack = { minePage = MinePage.Settings },
                        )
                    }

                    MinePage.Permissions -> PermissionsScreen(
                        onBack = { minePage = MinePage.Settings },
                    )

                    MinePage.Appearance -> AppearanceScreen(
                        accent = accent,
                        onAccentChange = onAccentChange,
                        onBack = { minePage = MinePage.Settings },
                    )

                    MinePage.Login -> {
                        // 新增账号走完整登录流程
                        AddAccountScreen(
                            tokenStore = tokenStore,
                            onDone = { ok ->
                                minePage = MinePage.Root
                                // 无论成功还是放弃都重建会话：
                                // 新增期间当前 token 槽位被清空过，已有 ViewModel
                                // 可能读到过 null 并进入错误态。重建一次最省心，
                                // 也避免"放弃后列表显示加载失败"的怪现象。
                                onSessionRestart()
                                if (!ok) {
                                    AppLog.i("Accounts", "已取消新增账号")
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    // 待验证安全密码的远端仓库删除目标
    var pendingDeleteRepo: Repo? by remember { mutableStateOf(null) }

    pendingDeleteRepo?.let { target ->
        SafetyPasswordDialog(
            title = "输入安全密码",
            message = "删除远端仓库 ${target.fullName} 后无法恢复，此操作需要安全密码。",
            verify = verifySafetyPassword,
            onVerified = {
                pendingDeleteRepo = null
                vm.deleteRepo(target) { _, msg -> repoToast = msg }
            },
            onDismiss = { pendingDeleteRepo = null },
        )
    }

    // 手动检查更新的结果展示（自动检查走下面的 pendingAutoUpdate，不在这里弹）
    (updateState as? UpdateUiState.Result)?.let { r ->
        UpdateResultDialog(
            result = r.check,
            onDismiss = updateVm::clearResult,
            onOpenUrl = { url ->
                if (!com.gitmanager.util.WebLauncher.open(context, url)) {
                    scope.launch {
                        repoSnackbar.showSnackbar("打不开链接，设备上没有可用的浏览器")
                    }
                }
            },
            onRetry = updateVm::manualCheck,
        )
    }

    // 自动检查发现新版本：不弹模态框打断用户，用 Snackbar 提示一次
    LaunchedEffect(pendingAutoUpdate) {
        val update = pendingAutoUpdate ?: return@LaunchedEffect
        val action = repoSnackbar.showSnackbar(
            message = "发现新版本 ${update.latestVersion}",
            actionLabel = "查看",
            withDismissAction = true,
            duration = SnackbarDuration.Long,
        )
        if (action == SnackbarResult.ActionPerformed) {
            com.gitmanager.util.WebLauncher.open(context, update.releaseUrl)
        }
        updateVm.dismissPending()
    }

    // 远端仓库长按菜单
    repoMenu?.let { target ->
        RemoteRepoActionSheet(
            repo = target,
            canDeleteRepo = tokenStore.canDeleteRepo(),
            loadBranches = { vm.branchNames(target) },
            onSetDefaultBranch = { branch ->
                repoMenu = null
                vm.updateRepo(target, defaultBranch = branch) { _, msg -> repoToast = msg }
            },
            onOpenIssues = {
                val t = repoMenu
                repoMenu = null
                issueRepo = t
            },
            onDeploy = {
                val t = repoMenu
                repoMenu = null
                deployRepo = t
            },
            onDismiss = { repoMenu = null },
            onDelete = {
                repoMenu = null
                // 删远端仓库不可恢复，且影响协作者：确认之后再要密码
                if (requirePasswordForDelete) {
                    pendingDeleteRepo = target
                } else {
                    vm.deleteRepo(target) { _, msg -> repoToast = msg }
                }
            },
            onRename = { newName ->
                repoMenu = null
                vm.updateRepo(target, newName = newName) { _, msg -> repoToast = msg }
            },
            onToggleVisibility = { makePrivate ->
                repoMenu = null
                vm.updateRepo(target, private = makePrivate) { _, msg -> repoToast = msg }
            },
        )
    }

}

/** 「我的」页的子页面层级。*/
private enum class MinePage {
    Root, Accounts, CrashLogs, RuntimeLogs, Login, Settings, Appearance, SafetyPassword, DangerGuard,
    McpServer, Permissions
}

/**
 * enum 不能直接交给 rememberSaveable：Bundle 不认任意类型，
 * 部分版本会抛 IllegalArgumentException。存 name 字符串最稳。
 */
private val AppTabSaver: androidx.compose.runtime.saveable.Saver<AppTab, String> =
    androidx.compose.runtime.saveable.Saver(
        save = { it.name },
        restore = { name -> AppTab.entries.firstOrNull { it.name == name } ?: AppTab.Remote },
    )
