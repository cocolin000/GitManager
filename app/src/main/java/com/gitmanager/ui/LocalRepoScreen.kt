package com.gitmanager.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gitmanager.data.LocalRepoStore
import com.gitmanager.git.CommitDetail
import com.gitmanager.git.CommitSummary
import com.gitmanager.git.FileState
import com.gitmanager.git.FileStatus
import com.gitmanager.git.IgnoreProfile
import com.gitmanager.github.LicenseTemplate
import com.gitmanager.github.LicenseText
import com.gitmanager.git.BlameLine
import com.gitmanager.git.BranchInfo
import com.gitmanager.git.ConflictSide
import com.gitmanager.git.RepoOperation
import com.gitmanager.git.RemoteInfo
import com.gitmanager.git.StashEntry
import com.gitmanager.git.RepoStatus
import com.gitmanager.git.ResetMode
import com.gitmanager.git.ChangeType
import java.io.File

/**
 * 本地仓库页。
 *
 * 三个层级：
 *   1. Picker  —— 最近仓库列表 + 打开/初始化入口
 *   2. Ready   —— 有提交的仓库：改动列表 + 历史
 *   3. EmptyRepo —— 刚 init 没提交：引导用户暂存并首次提交
 */
@Composable
fun LocalRepoScreen(
    vm: LocalRepoViewModel,
    /** 已登录账号的远端仓库，用于 clone 时直接选，省去手打地址 */
    remoteRepos: List<com.gitmanager.github.Repo> = emptyList(),
    /** 是否设置了安全密码。未设置时高危操作只保留原有的确认框，不额外拦。*/
    hasSafetyPassword: Boolean = false,
    /** 校验安全密码。返回 true 表示通过。*/
    verifySafetyPassword: (String) -> Boolean = { true },
    /** 当前登录账号名，用作 LICENSE 版权人的默认值。*/
    accountLogin: String? = null,
) {
    val state by vm.state.collectAsState()
    val cloneState by vm.cloneProgress.collectAsState()
    val canUndoReset by vm.canUndoReset.collectAsState()
    val releaseBusy by vm.releaseBusy.collectAsState()
    val releaseProgress by vm.releaseProgress.collectAsState()
    val context = LocalContext.current

    // 没有权限时先引导，其余情况才渲染正常界面
    var hasPermission by remember { mutableStateOf(hasStoragePermission(context)) }

    if (!hasPermission) {
        PermissionGate(onGranted = { hasPermission = true })
        return
    }

    // clone 的进度/结果提示：跨 Picker 和 Ready 两个阶段都要能显示，
    // 所以放在状态分发之外
    cloneState?.let {
        CloneProgressDialog(state = it, onDismiss = vm::dismissCloneState)
    }

    when (val s = state) {
        is LocalUiState.Picker -> {
            // 长按菜单的目标项；非空即显示弹窗
            var menuTarget by remember { mutableStateOf<RecentRepo?>(null) }

            PickerContent(
                recent = s.recent,
                onOpen = { path -> vm.open(File(path)) },
                onOpenDir = { dir, init -> vm.open(dir, init) },
                onLongPress = { menuTarget = it },
                remoteRepos = remoteRepos,
                onClone = { url, parent, name -> vm.clone(url, parent, name) },
            )

            menuTarget?.let { target ->
                LocalRepoActionSheet(
                    target = target,
                    onDismiss = { menuTarget = null },
                    onRemove = {
                        menuTarget = null
                        vm.forgetRecent(target.path)
                    },
                    onOpen = {
                        menuTarget = null
                        vm.open(File(target.path))
                    },
                )
            }
        }

        is LocalUiState.Ready -> ReadyContent(
            state = s,
            onBack = vm::close,
            onRefresh = vm::refresh,
            onStage = vm::stageOne,
            onUnstage = vm::unstageOne,
            onStageAll = vm::stageAll,
            onUnstageAll = vm::unstageAll,
            onCommit = vm::commit,
            onLoadMore = vm::loadMoreLog,
            onOpenDetail = { sha, cb -> vm.loadCommitDetail(sha, cb) },
            onConsumeMessage = vm::consumeMessage,
            onStash = vm::stash,
            onStashApply = vm::stashApply,
            onStashPop = vm::stashPop,
            onStashDrop = vm::stashDrop,
            onCreateBranch = vm::createBranch,
            onCheckoutBranch = vm::checkoutBranch,
            onDeleteBranch = vm::deleteBranch,
            onRenameBranch = vm::renameBranch,
            onCreateTag = { n, m, a -> vm.createTag(n, m, a, null, null) },
            onDeleteTag = vm::deleteTag,
            onSetRemote = vm::setRemote,
            onRemoveRemote = vm::removeRemote,
            onWriteGitignore = vm::writeGitignore,
            onWriteLicense = vm::writeLicense,
            existingLicenseName = vm.licenseFileName,
            defaultYear = remember { java.time.LocalDate.now().year.toString() },
            defaultHolder = LicenseText.defaultHolder(accountLogin),
            // ------------------------------------------------------ 三期
            onMerge = { b, noFf -> vm.merge(b, noFf) },
            onRebase = vm::rebase,
            onResolveConflict = vm::resolveConflict,
            onLoadConflictContent = { path, cb -> vm.loadConflictContent(path, cb) },
            onSaveResolvedContent = vm::saveResolvedContent,
            onCommitMerge = vm::commitMerge,
            onRebaseContinue = vm::rebaseContinue,
            onRebaseSkip = vm::rebaseSkip,
            onAbortOperation = { vm.abortOperation() },
            onLoadBlame = { path, cb -> vm.loadBlame(path, cb) },
            onSwitchVersion = { sha, mode -> vm.switchToVersion(sha, mode) },
            canUndoReset = canUndoReset,
            onUndoReset = { vm.undoVersionSwitch() },
            remoteRepos = remoteRepos,
            onBindRemote = { name, url -> vm.bindRemote(name, url) { _, _ -> } },
            onFetch = { vm.fetch() },
            onPull = { vm.pull() },
            onPush = { force -> vm.push(force = force) },
            onPushTags = { vm.pushTags() },
            onFetchTags = { vm.fetchTags() },
            releaseBusy = releaseBusy,
            releaseProgress = releaseProgress,
            onPublishRelease = { tag, title, body, draft, pre, files ->
                vm.publishRelease(tag, title, body, draft, pre, files)
            },
            onDeleteRemoteBranch = { b -> vm.deleteRemoteBranch(b) },
            hasSafetyPassword = hasSafetyPassword,
            verifySafetyPassword = verifySafetyPassword,
        )

        is LocalUiState.EmptyRepo -> EmptyRepoContent(
            state = s,
            onBack = vm::close,
            onStage = vm::stageOne,
            onUnstage = vm::unstageOne,
            onStageAll = vm::stageAll,
            onCommit = vm::commit,
            onWriteGitignore = vm::writeGitignore,
            onConsumeMessage = vm::consumeMessage,
        )

        is LocalUiState.Error -> ErrorContent(
            message = s.message,
            onBack = vm::close,
            // 只有当前仍然指向某个目录时，重建才有意义
            onReinit = if (vm.currentRepoPath() != null) vm::reinit else null,
        )

        LocalUiState.NeedPermission -> PermissionGate(onGranted = { hasPermission = true })
    }
}

// ------------------------------------------------------------------ 权限

/**
 * 是否有「所有文件访问」权限。
 *
 * Android 11+ 必须用 MANAGE_EXTERNAL_STORAGE，这个权限无法通过运行时
 * 弹窗申请，只能跳系统设置页让用户手动开。所以这里只做检查，
 * 引导逻辑交给 [PermissionGate]。
 */
private fun hasStoragePermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        // Android 10 及以下：只要拿到读权限就够（写由 WRITE 覆盖）
        context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
}

@Composable
private fun PermissionGate(onGranted: () -> Unit) {
    val context = LocalContext.current
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) onGranted() }

    Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Default.Place,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.height(16.dp))
            Text("需要文件访问权限", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "本地仓库要读写 .git 目录，必须拿到真实文件路径。\n" +
                    "系统文件选择器（SAF）给的是 content:// 地址，git 无法在上面工作，所以需要「所有文件访问」权限。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // 跳「所有文件访问」设置页
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:${context.packageName}"),
                            )
                        )
                    }.onFailure {
                        // 部分 ROM 没有这个页面，退回应用详情页
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}"),
                            )
                        )
                    }
                } else {
                    launcher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
            }) { Text("去授权") }

            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onGranted) { Text("我已授权，刷新") }
        }
    }
}

// --------------------------------------------------------------- Picker 层

/**
 * clone 的默认父目录。
 *
 * 用 `Download/GitManager` 而不是外部存储根目录：
 *  - 根目录下 clone 会扔一堆文件夹在那儿，用户找不到
 *  - Download 是用户能自己用文件管理器访问、且通常不需要额外权限的位置
 * 无外部存储时回退到应用私有目录（不理想但至少能用）。
 */
internal fun defaultCloneParent(): File {
    val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    val dir = if (base != null && base.exists()) File(base, "GitManager") else null
    return dir ?: File(Environment.getExternalStorageDirectory(), "GitManager")
}

@Composable
private fun PickerContent(
    recent: List<RecentRepo>,
    onOpen: (String) -> Unit,
    onOpenDir: (File, Boolean) -> Unit,
    onLongPress: (RecentRepo) -> Unit,
    remoteRepos: List<com.gitmanager.github.Repo>,
    onClone: (url: String, parentDir: File, name: String?) -> Unit,
) {
    var showPicker by remember { mutableStateOf(false) }
    var showClone by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        // 标题不在这里重复：外层 Scaffold 的顶栏已经显示了「本地仓库」，
        // 内层再写一遍是同一个词连续出现两次，纯占地方。
        // 这一行只放操作按钮，右对齐。
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = { showClone = true }) {
                Text("Clone")
            }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { showPicker = true }) {
                Icon(Icons.Default.Add, contentDescription = null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("打开")
            }
        }

        if (recent.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "还没有本地仓库",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "点右上角「打开」，选一个目录。\n如果目录还不是 git 仓库，可以直接初始化为新仓库。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        } else {
            // 与远端列表用同一套卡片（RepoCard）：同样是"仓库列表"，
            // 两边样式必须一致，否则切 Tab 像换了另一个 App
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
            ) {
                items(recent, key = { it.path }) { r ->
                    RepoCard(
                        title = r.name,
                        subtitle = if (r.exists) r.path else "路径已失效：${r.path}",
                        dimmed = !r.exists,
                        leadingIcon = {
                            LocalPlaceIcon(
                                tint = if (r.exists) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outline
                            )
                        },
                        onClick = { if (r.exists) onOpen(r.path) },
                        onLongClick = { onLongPress(r) },
                    )
                }
            }
        }
    }

    if (showClone) {
        CloneDialog(
            remoteRepos = remoteRepos,
            defaultParent = defaultCloneParent(),
            onDismiss = { showClone = false },
            onClone = { url, parent, name ->
                showClone = false
                onClone(url, parent, name)
            },
        )
    }

    if (showPicker) {
        DirPickerDialog(
            title = "选择仓库目录",
            confirmText = "使用此目录",
            onDismiss = { showPicker = false },
            onConfirm = { dir ->
                showPicker = false
                // 有 .git 就打开，没有就问用户是否初始化
                onOpenDir(dir, !com.gitmanager.git.GitRepo.isRepo(dir))
            },
        )
    }
}

/**
 * 本地仓库的长按操作菜单。
 *
 * "移除"的文案刻意写成「从列表移除」而不是「删除仓库」：
 * 这个操作只清最近记录，磁盘上的 .git 和文件一个都不动。
 * 说成删除会让用户以为代码被删了。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocalRepoActionSheet(
    target: RecentRepo,
    onDismiss: () -> Unit,
    onRemove: () -> Unit,
    onOpen: () -> Unit,
) {
    var confirmRemove by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                Text(
                    target.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    target.path,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(8.dp))
            Divider()

            if (target.exists) {
                SheetAction("打开") { onOpen() }
                Divider(Modifier.padding(horizontal = 20.dp))
            }

            SheetAction(
                label = "从列表移除",
                danger = true,
                subtitle = "只移除这条记录，不会删除磁盘上的任何文件",
            ) { confirmRemove = true }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("从列表移除？") },
            text = {
                Column {
                    Text(target.name, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "只是不再显示在最近列表里。\n仓库目录和其中的文件不会被删除。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    onRemove()
                }) { Text("移除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text("取消") }
            },
        )
    }
}

// ---------------------------------------------------------------- Ready 层

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun ReadyContent(
    state: LocalUiState.Ready,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onStage: (FileStatus) -> Unit,
    onUnstage: (FileStatus) -> Unit,
    onStageAll: () -> Unit,
    onUnstageAll: () -> Unit,
    onCommit: (String, String, String) -> Unit,
    onLoadMore: () -> Unit,
    onOpenDetail: (String, (CommitDetail?) -> Unit) -> Unit,
    onConsumeMessage: () -> Unit,
    onStash: (String?) -> Unit,
    onStashApply: (Int) -> Unit,
    onStashPop: (Int) -> Unit,
    onStashDrop: (Int) -> Unit,
    onCreateBranch: (String, Boolean, String?) -> Unit,
    onCheckoutBranch: (String) -> Unit,
    onDeleteBranch: (String, Boolean) -> Unit,
    onRenameBranch: (String?, String) -> Unit,
    onCreateTag: (String, String?, Boolean) -> Unit,
    /** 第二个参数 = 是否连远端 origin 上的同名标签一起删 */
    onDeleteTag: (String, Boolean) -> Unit,
    onSetRemote: (String, String) -> Unit,
    onRemoveRemote: (String) -> Unit,
    onWriteGitignore: (IgnoreProfile) -> Unit,
    onWriteLicense: (LicenseTemplate, String, String) -> Unit,
    existingLicenseName: String?,
    defaultYear: String,
    defaultHolder: String,
    // ---------------------------------------------------------------- 三期
    onMerge: (String, Boolean) -> Unit,
    onRebase: (String) -> Unit,
    onResolveConflict: (String, ConflictSide) -> Unit,
    onLoadConflictContent: (String, (String?) -> Unit) -> Unit,
    onSaveResolvedContent: (String, String) -> Unit,
    onCommitMerge: (String?) -> Unit,
    onRebaseContinue: () -> Unit,
    onRebaseSkip: () -> Unit,
    onAbortOperation: () -> Unit,
    onLoadBlame: (String, (List<BlameLine>) -> Unit) -> Unit,
    onSwitchVersion: (String, ResetMode) -> Unit,
    canUndoReset: Boolean,
    onUndoReset: () -> Unit,
    // ------------------------------------------------------- 远端同步
    remoteRepos: List<com.gitmanager.github.Repo>,
    onBindRemote: (name: String, url: String) -> Unit,
    onFetch: () -> Unit,
    onPull: () -> Unit,
    onPush: (force: Boolean) -> Unit,
    onPushTags: () -> Unit,
    onFetchTags: () -> Unit,
    hasSafetyPassword: Boolean,
    verifySafetyPassword: (String) -> Boolean,
    onDeleteRemoteBranch: (branch: String) -> Unit,
    // ------------------------------------------------------------- 发布
    releaseBusy: Boolean,
    releaseProgress: String?,
    onPublishRelease: (
        tagName: String,
        title: String?,
        body: String?,
        draft: Boolean,
        prerelease: Boolean,
        files: List<Pair<java.io.File, String>>,
    ) -> Unit,
) {
    BackHandler(enabled = true) { onBack() }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            onConsumeMessage()
        }
    }

    // 发布目标仓库由远端地址推断；remotes 变了才需要重算
    val githubSlug = remember(state.remotes) {
        val origin = state.remotes.firstOrNull { it.name == "origin" } ?: state.remotes.firstOrNull()
        com.gitmanager.git.GitRemote.githubSlug(origin?.url)
    }

    var detailHolder by remember { mutableStateOf(emptyList<CommitDetail>()) }
    val detail = detailHolder.firstOrNull()
    // blame 结果单独放：它是"查看某文件的逐行归属"，
    // 与提交详情是并列的两层，不该塞进同一个状态
    var blameHolder by remember { mutableStateOf<Pair<String, List<BlameLine>>?>(null) }

    // Tab 顺序按使用频率排：改动 > 历史 > 分支 > 储藏 > 标签 > 远程
    // 改动静止时用户最常看历史，所以历史放第二位而不是最后
    // "冲突"页签只在有冲突时出现 —— 常驻会让人以为仓库总有冲突
    // 有未解决冲突时自动跳到这个页签，否则用户根本不知道要来处理
    val tabs = buildList {
        add("改动")
        add("历史")
        add("分支")
        if (state.conflicts.isNotEmpty()) add("冲突 ${state.conflicts.size}")
        add("储藏")
        add("标签")
        add("远程")
        add("子模块")
        add("发布")
    }
    // 没有绑定远端仓库时禁用的页签（可见但不可点）。
    // 隐藏它们反而更糟：用户找不到"发布"会以为功能丢了。
    // 「发布」天然依赖远端（要往 GitHub 发 release）。
    // 「子模块」在技术上并不要求父仓库有远端（.gitmodules 是本地文件），
    // 这里按产品约定一起禁用：没绑远端时加进去的子模块也无法拉取。
    val remoteRequired = setOf("子模块", "发布")
    val hasRemote = state.remotes.isNotEmpty()

    // 用 Pager 承载页签内容，页签栏只负责指示与跳转。
    // 这样左右滑动就能换页签（手机上是更自然的操作），
    // 而 tab 直接由 pager 当前位置推导，不必再手工同步两份状态。
    val pagerState = rememberPagerState(pageCount = { tabs.size })
    val scope = rememberCoroutineScope()
    val tab = pagerState.currentPage.coerceAtMost(tabs.lastIndex)

    val conflictIndex = tabs.indexOfFirst { it.startsWith("冲突") }
    // 一旦出现冲突，自动切过去（只在从"无冲突"变成"有冲突"时触发一次）
    var lastConflictCount by remember { mutableStateOf(0) }
    LaunchedEffect(state.conflicts.size) {
        if (state.conflicts.isNotEmpty() && lastConflictCount == 0 && conflictIndex >= 0) {
            pagerState.animateScrollToPage(conflictIndex)
        }
        lastConflictCount = state.conflicts.size
    }
    // 页签数量会随冲突状态变化，收敛到有效页避免越界
    LaunchedEffect(tabs.size) {
        if (pagerState.currentPage > tabs.lastIndex) {
            pagerState.scrollToPage(tabs.lastIndex)
        }
    }

    // Tab 的 enabled 只挡住点击，挡不住手势滑动。滑进禁用页时弹回上一个
    // 可用的页，否则用户能靠左右滑动绕过禁用。
    LaunchedEffect(pagerState.settledPage, hasRemote) {
        val target = tabs.getOrNull(pagerState.settledPage)
        if (!hasRemote && target != null && target in remoteRequired) {
            val fallback = tabs.indexOfLast { it !in remoteRequired }
                .coerceAtLeast(0)
            pagerState.animateScrollToPage(fallback)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            File(state.status.path).name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            buildString {
                                append(state.currentBranch ?: "游离 HEAD")
                                if (state.status.files.isNotEmpty()) {
                                    append(" · ${state.status.files.size} 处改动")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(onClick = onRefresh, enabled = !state.busy) { Text("刷新") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ScrollableTabRow(
                selectedTabIndex = tab,
                edgePadding = 8.dp,
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                tabs.forEachIndexed { i, title ->
                    val disabled = !hasRemote && title in remoteRequired
                    Tab(
                        selected = tab == i && !disabled,
                        enabled = !disabled,
                        // 禁用的页签点不动，页面也不该被滑过去
                        onClick = { scope.launch { pagerState.animateScrollToPage(i) } },
                        text = {
                            Text(
                                title,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (disabled) {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                } else {
                                    LocalContentColor.current
                                },
                            )
                        },
                    )
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f),
                // 页签栏本身可横向滚动，pager 默认的 fling 行为已够用
                key = { page -> tabs.getOrNull(page) ?: "page-$page" },
            ) { page ->
            val pageTitle = tabs.getOrNull(page)
            // 手势滑动挡不住（上面那个 effect 是滑到位之后才弹回，动画途中
            // 内容已经渲染了）。所以这里再兜一层，直接不给渲染真实内容。
            if (!hasRemote && pageTitle != null && pageTitle in remoteRequired) {
                RemoteRequiredHint(pageTitle)
            } else {
            // 用页签名字分派而不是数字索引：冲突页签是按条件插入的，
            // 用下标会在有/无冲突两种布局间错位
            when (pageTitle) {
                "改动" -> ChangesTab(state, onStage, onUnstage, onStageAll, onUnstageAll,
                    onCommit, onWriteGitignore, onWriteLicense,
                    existingLicenseName, defaultYear, defaultHolder)
                "历史" -> HistoryTab(
                    state = state,
                    onLoadMore = onLoadMore,
                    onOpenDetail = onOpenDetail,
                    onDetail = { d -> detailHolder = if (d != null) listOf(d) else emptyList() },
                    onSwitchVersion = onSwitchVersion,
                    canUndoReset = canUndoReset,
                    onUndoReset = onUndoReset,
                )
                "分支" -> BranchesTab(
                    hasSafetyPassword = hasSafetyPassword,
                    verifySafetyPassword = verifySafetyPassword,
                    state = state,
                    onCreate = onCreateBranch,
                    onCheckout = onCheckoutBranch,
                    onDelete = onDeleteBranch,
                    onRename = onRenameBranch,
                    onMerge = onMerge,
                    onRebase = onRebase,
                    onDeleteRemote = onDeleteRemoteBranch,
                )
                "储藏" -> StashesTab(state, onStash, onStashApply, onStashPop, onStashDrop)
                "标签" -> TagsTab(
                    state = state,
                    hasSafetyPassword = hasSafetyPassword,
                    verifySafetyPassword = verifySafetyPassword,
                    onCreate = onCreateTag,
                    onDelete = onDeleteTag,
                    onPushTags = onPushTags,
                    onFetchTags = onFetchTags,
                )
                "远程" -> RemotesTab(
                    hasSafetyPassword = hasSafetyPassword,
                    verifySafetyPassword = verifySafetyPassword,
                    state = state,
                    onSet = onSetRemote,
                    onRemove = onRemoveRemote,
                    remoteRepos = remoteRepos,
                    onBind = onBindRemote,
                    onFetch = onFetch,
                    onPull = onPull,
                    onPush = onPush,
                )
                "子模块" -> SubmodulesTab(state)
                "发布" -> ReleaseTab(
                    slug = githubSlug,
                    busy = releaseBusy,
                    progress = releaseProgress,
                    existingTags = state.tags.map { it.name },
                    onPublish = onPublishRelease,
                )
                else -> ConflictsTab(
                    state = state,
                    onResolve = onResolveConflict,
                    onLoadContent = onLoadConflictContent,
                    onSaveContent = onSaveResolvedContent,
                    onCommitMerge = onCommitMerge,
                    onContinue = onRebaseContinue,
                    onSkip = onRebaseSkip,
                    onAbort = onAbortOperation,
                    onOpenDetail = { sha, cb -> onOpenDetail(sha, cb) },
                )
            }
            }
            }
        }
    }


    blameHolder?.let { (path, lines) ->
        BlameSheet(path = path, lines = lines, onDismiss = { blameHolder = null })
    }

    detail?.let { d ->
        CommitDetailSheetWrapper(
            detail = d,
            onDismiss = { detailHolder = emptyList() },
            onBlame = { path ->
                // 一次只看一个文件，先关详情避免两层 sheet 打架
                detailHolder = emptyList()
                onLoadBlame(path) { lines -> blameHolder = path to lines }
            },
        )
    }
}

/** 改动 Tab：改动列表 + 提交栏 + .gitignore 快捷入口 */
@Composable
private fun ChangesTab(
    state: LocalUiState.Ready,
    onStage: (FileStatus) -> Unit,
    onUnstage: (FileStatus) -> Unit,
    onStageAll: () -> Unit,
    onUnstageAll: () -> Unit,
    onCommit: (String, String, String) -> Unit,
    onWriteGitignore: (IgnoreProfile) -> Unit,
    onWriteLicense: (LicenseTemplate, String, String) -> Unit,
    existingLicenseName: String?,
    defaultYear: String,
    defaultHolder: String,
) {
    var showIgnore by remember { mutableStateOf(false) }
    var showLicense by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        ChangeList(
            status = state.status,
            busy = state.busy,
            onStage = onStage,
            onUnstage = onUnstage,
            onStageAll = onStageAll,
            onUnstageAll = onUnstageAll,
            modifier = Modifier.weight(1f),
        )

        // LICENSE 入口常驻：新仓库加许可证是常见操作，
        // 不该像 .gitignore 那样藏在"改动过多"的告警里
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                existingLicenseName?.let { "许可证：$it" } ?: "未添加许可证",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { showLicense = true }) {
                Text(if (existingLicenseName != null) "替换许可证" else "添加许可证")
            }
        }

        // 改动很多时给个 .gitignore 入口：
        // 上千条未跟踪文件基本只有一个原因 —— 忘了忽略构建产物
        if (state.status.files.size >= 50) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "改动较多，可能是构建产物未忽略",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { showIgnore = true }) { Text("生成 .gitignore") }
                }
            }
        }

        if (state.status.canCommit) {
            CommitBar(
                busy = state.busy,
                stagedCount = state.status.stagedFiles.size,
                onCommit = onCommit,
            )
        }
    }

    if (showIgnore) {
        IgnoreProfileDialog(
            onDismiss = { showIgnore = false },
            onPick = { p ->
                showIgnore = false
                onWriteGitignore(p)
            },
        )
    }

    if (showLicense) {
        LicensePickerDialog(
            existingFileName = existingLicenseName,
            defaultYear = defaultYear,
            defaultHolder = defaultHolder,
            onDismiss = { showLicense = false },
            onConfirm = { t, y, h ->
                showLicense = false
                onWriteLicense(t, y, h)
            },
        )
    }
}

/** 历史 Tab */
@Composable
private fun HistoryTab(
    state: LocalUiState.Ready,
    onLoadMore: () -> Unit,
    onOpenDetail: (String, (CommitDetail?) -> Unit) -> Unit,
    onDetail: (CommitDetail?) -> Unit,
    onSwitchVersion: (String, ResetMode) -> Unit,
    canUndoReset: Boolean,
    onUndoReset: () -> Unit,
) {
    HistorySection(
        log = state.log,
        loadingMore = state.loadingMore,
        hasMore = state.hasMore,
        onLoadMore = onLoadMore,
        onOpen = { sha -> onOpenDetail(sha, onDetail) },
        onSwitchVersion = onSwitchVersion,
        canUndoReset = canUndoReset,
        onUndoReset = onUndoReset,
    )
}

/** 改动文件列表 */
@Composable
private fun ChangeList(
    status: RepoStatus,
    busy: Boolean,
    onStage: (FileStatus) -> Unit,
    onUnstage: (FileStatus) -> Unit,
    onStageAll: () -> Unit,
    onUnstageAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val stagedCount = status.stagedFiles.size
    val unstagedCount = status.files.size - stagedCount

    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "改动 ${status.files.size} 个",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (stagedCount > 0) {
                Text(
                    "已暂存 $stagedCount",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // 批量操作栏：只在有对应目标时出现，避免一排永远点不动的灰按钮
        if (status.files.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (unstagedCount > 0) {
                    FilledTonalButton(
                        onClick = onStageAll,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                    ) { Text("全部暂存", style = MaterialTheme.typography.labelMedium) }
                }
                if (stagedCount > 0) {
                    OutlinedButton(
                        onClick = onUnstageAll,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                    ) { Text("全部取消暂存", style = MaterialTheme.typography.labelMedium) }
                }
            }
        }

        if (status.files.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "工作区干净，没有待提交的改动",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                items(status.files, key = { it.path }) { f ->
                    FileRow(f, busy, onStage, onUnstage)
                }
            }
        }
    }
}

/**
 * 单个改动文件。
 *
 * 交互设计：**整行不可点**，所有变更都由右上角那个明确的按钮触发。
 * 之前整行 clickable 的问题：用户想滚动或只是点开看看，
 * 却把文件暂存状态改了，而且没有任何撤销提示 —— 属于隐式状态变更。
 *
 * 按钮文案直接写明动作（"暂存" / "取消"），不用勾选框：
 * 勾选框表达的是"选中"，而这里语义是"执行一个动作"。
 */
@Composable
private fun FileRow(
    f: FileStatus,
    busy: Boolean,
    onStage: (FileStatus) -> Unit,
    onUnstage: (FileStatus) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 暂存态用左侧色条表达，不占用点击语义
        Box(
            Modifier
                .width(3.dp)
                .height(28.dp)
                .background(
                    if (f.staged) MaterialTheme.colorScheme.primary
                    else Color.Transparent,
                    RoundedCornerShape(2.dp),
                ),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                f.fileName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    f.state.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = stateColor(f.state),
                )
                if (f.dirName.isNotEmpty()) {
                    Text(
                        " · " + f.dirName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (f.hasUnstaged && f.staged) {
                    Text(
                        " · 另有未暂存改动",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        if (f.staged) {
            OutlinedButton(
                onClick = { onUnstage(f) },
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.height(30.dp),
            ) {
                Text("取消暂存", style = MaterialTheme.typography.labelSmall)
            }
        } else {
            FilledTonalButton(
                onClick = { onStage(f) },
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.height(30.dp),
            ) {
                Text("暂存", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun stateColor(s: FileState): Color = when (s) {
    FileState.Conflicting -> MaterialTheme.colorScheme.error
    FileState.Untracked -> MaterialTheme.colorScheme.primary
    FileState.Deleted -> MaterialTheme.colorScheme.error
    FileState.Added -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** 提交栏：点开弹输入框 */
@Composable
private fun CommitBar(
    busy: Boolean,
    stagedCount: Int,
    onCommit: (String, String, String) -> Unit,
) {
    var showDialog by remember { mutableStateOf(false) }

    Surface(tonalElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "$stagedCount 个文件已暂存",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { showDialog = true }, enabled = !busy) {
                Text(if (busy) "提交中…" else "提交")
            }
        }
    }

    if (showDialog) {
        CommitDialog(
            onDismiss = { showDialog = false },
            onConfirm = { msg, name, email ->
                showDialog = false
                onCommit(msg, name, email)
            },
        )
    }
}

/** 提交信息输入框，含身份配置 */
@Composable
private fun CommitDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String, String) -> Unit,
) {
    // 身份默认值从上次输入里带出来，减少重复劳动。
    // 注意 context 要在 composable 环境取，不能放进 remember 的计算块里。
    val ctx = LocalContext.current
    val store = remember(ctx) { LocalRepoStore(ctx.applicationContext) }
    var message by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(store.lastName.orEmpty()) }
    var email by remember { mutableStateOf(store.lastEmail.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("提交", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column {
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    label = { Text("提交信息") },
                    placeholder = { Text("简述这次改了什么") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("提交者姓名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("提交者邮箱") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(message, name, email) },
                enabled = message.isNotBlank() && name.isNotBlank() && email.isNotBlank(),
            ) { Text("提交") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 弹窗里的一行操作项 */
@Composable
private fun MenuAction(
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (danger) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 历史提交区 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun HistorySection(
    log: List<CommitSummary>,
    loadingMore: Boolean,
    hasMore: Boolean,
    onLoadMore: () -> Unit,
    onOpen: (String) -> Unit,
    onSwitchVersion: (String, ResetMode) -> Unit,
    canUndoReset: Boolean,
    onUndoReset: () -> Unit,
) {
    // 长按弹出的操作菜单：承载"切换到该版本"这个低频但必要的操作
    var menuFor by remember { mutableStateOf<CommitSummary?>(null) }
    var confirmSwitch by remember { mutableStateOf<CommitSummary?>(null) }
    // 必须包一层 Column(fillMaxSize)：页签内容会被放进 Pager 的单个页面，
    // 而一个页面只接受**一个**根布局节点。把 Divider/Row/LazyColumn 并列
    // 发射出去，多个节点会在同一原点重叠，页面尺寸又只取第一个节点
    // （Divider 约 1dp）—— 表现为「历史页一片空白」，滑动时的残影还会漏到
    // 相邻页签下面。其他页签都以 Column(fillMaxSize) 为根，这里保持一致。
    Column(Modifier.fillMaxSize()) {
        Divider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "提交历史",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (log.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                Text(
                    "暂无提交记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            // 不能在这里用 return@Column 提前退出：Column 的 content 是
            // @Composable ColumnScope.() -> Unit，提前 return 会让 Composer
            // 少关一层 group，slot table 结构被破坏，运行期直接
            // ArrayIndexOutOfBoundsException（ComposerImpl.endGroup）。
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(log, key = { it.sha }) { c ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = { onOpen(c.sha) },
                                onLongClick = { menuFor = c },
                            )
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(
                            c.subject.ifBlank { "(无提交信息)" },
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${c.authorName} · ${TimeFormat.relativeOrDate(c.timeMillis)} · ${c.shortSha}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Divider(Modifier.padding(horizontal = 16.dp))
                }
                if (hasMore) {
                    item {
                        Box(
                            Modifier.fillMaxWidth().padding(10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            TextButton(onClick = onLoadMore, enabled = !loadingMore) {
                                Text(if (loadingMore) "加载中…" else "加载更多")
                            }
                        }
                    }
                }
            }
        }
    }

    menuFor?.let { c ->
        AlertDialog(
            onDismissRequest = { menuFor = null },
            title = { Text(c.shortSha) },
            text = {
                Column {
                    Text(c.subject.ifBlank { "(无提交信息)" })
                    Spacer(Modifier.height(10.dp))
                    if (canUndoReset) {
                        // 回退之后旧提交不在列表里了，没有这个入口
                        // 用户"退多了"就只能在命令行里救回来
                        TextButton(
                            onClick = { menuFor = null; onUndoReset() },
                            contentPadding = PaddingValues(0.dp),
                        ) { Text("撤销上一次版本切换") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    menuFor = null
                    confirmSwitch = c
                }) { Text("切换到该版本") }
            },
            dismissButton = { TextButton(onClick = { menuFor = null }) { Text("取消") } },
        )
    }

    // 切换版本前让用户选"未提交的改动怎么办"。
    // 默认 MIXED：三种模式里唯一既移动分支、又不丢任何内容的中间档。
    confirmSwitch?.let { c ->
        // 每次弹窗都重置成默认值，避免上次选了 HARD 这次手快点过去
        var mode by remember(c.sha) { mutableStateOf(ResetMode.MIXED) }
        AlertDialog(
            onDismissRequest = { confirmSwitch = null },
            title = { Text("切换到 ${c.shortSha}？") },
            text = {
                Column {
                    Text(
                        "当前分支会移动到「${c.subject.ifBlank { c.shortSha }}」这个版本。\n" +
                            "比它新的提交将不在当前分支上（可以之后用长按里的\n" +
                            "「撤销上一次版本切换」退回来）。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "未提交的改动怎么处理",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    ResetModeOption(
                        selected = mode == ResetMode.MIXED,
                        onSelect = { mode = ResetMode.MIXED },
                        title = "保留改动，取消暂存",
                        desc = "文件内容不变，只是从已暂存退回未暂存",
                    )
                    ResetModeOption(
                        selected = mode == ResetMode.SOFT,
                        onSelect = { mode = ResetMode.SOFT },
                        title = "保留改动，仍在暂存区",
                        desc = "适合刚才提交错了，想重新组织这次提交",
                    )
                    ResetModeOption(
                        selected = mode == ResetMode.HARD,
                        onSelect = { mode = ResetMode.HARD },
                        title = "丢弃改动，回退文件内容",
                        desc = "未提交的修改会被删除，基本无法恢复",
                        danger = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val sha = c.sha
                        val chosen = mode
                        confirmSwitch = null
                        onSwitchVersion(sha, chosen)
                    },
                ) {
                    Text(
                        if (mode == ResetMode.HARD) "丢弃并切换" else "切换",
                        color = if (mode == ResetMode.HARD) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSwitch = null }) { Text("取消") }
            },
        )
    }
}

/** 版本切换模式的一个单选项：标题 + 一句人话说明，HARD 用红色 */
@Composable
private fun ResetModeOption(
    selected: Boolean,
    onSelect: () -> Unit,
    title: String,
    desc: String,
    danger: Boolean = false,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (danger) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                desc,
                style = MaterialTheme.typography.labelSmall,
                color = if (danger) MaterialTheme.colorScheme.error.copy(alpha = 0.8f)
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 本地提交的改动详情。
 *
 * 用 ModalBottomSheet 而不是 AlertDialog：
 * AlertDialog 的内容区不能滚动，提交涉及几十个文件时会被裁掉，
 * 而且与远端仓库那边的交互（CommitDetailSheet）保持一致 ——
 * 同一个"看某次提交改了什么"的动作，不该有两种视觉形态。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CommitDetailSheetWrapper(
    detail: CommitDetail,
    onDismiss: () -> Unit,
    onBlame: (String) -> Unit = {},
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .padding(horizontal = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "提交改动",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    detail.summary.shortSha,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "关闭")
                }
            }

            Text(detail.summary.subject, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(2.dp))
            Text(
                "${detail.summary.authorName} · ${TimeFormat.relativeOrDate(detail.summary.timeMillis)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "${detail.files.size} 个文件  +${detail.totalAdditions} -${detail.totalDeletions}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
            Divider(Modifier.padding(vertical = 8.dp))

            LazyColumn(Modifier.weight(1f)) {
                items(detail.files, key = { it.path }) { f ->
                    // 二进制和被删除的文件没有可归属的行，点它们没意义
                    val canBlame = !f.binary && f.changeType != ChangeType.Deleted
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = canBlame) { onBlame(f.path) }
                            .padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                f.path.substringAfterLast('/'),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                f.path.substringBeforeLast('/', "") .ifEmpty { "/" } +
                                    " · " + f.changeType.label +
                                    if (f.binary) " · 二进制" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!f.binary) {
                            Text(
                                "+${f.additions} -${f.deletions}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------ EmptyRepo 层

/**
 * 空白仓库（刚 init、还没有任何提交）。
 *
 * 需求文档特别强调：这时 objects 为空是**正常**的，
 * 不能被标成"损坏仓库"。界面要给明确的引导文案。
 */
@Composable
private fun EmptyRepoContent(
    state: LocalUiState.EmptyRepo,
    onBack: () -> Unit,
    onStage: (FileStatus) -> Unit,
    onUnstage: (FileStatus) -> Unit,
    onStageAll: () -> Unit,
    onCommit: (String, String, String) -> Unit,
    onWriteGitignore: (IgnoreProfile) -> Unit,
    onConsumeMessage: () -> Unit,
) {
    BackHandler(enabled = true) { onBack() }
    var showIgnore by remember { mutableStateOf(false) }

    // 首次提交、暂存失败等反馈都发生在这个界面，
    // 没有 Snackbar 的话用户点完什么也看不到（正是"提交没反应"的观感来源之一）
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            onConsumeMessage()
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
    Column(Modifier.padding(padding).fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
            }
            Column(Modifier.weight(1f)) {
                Text(
                    File(state.status.path).name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "全新仓库",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Surface(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(10.dp),
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    "仓库初始化成功，还没有提交任何代码",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "所有文件当前是「未跟踪」状态。点「暂存」选好要提交的文件，填写提交信息即可完成第一次提交。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                )
                Spacer(Modifier.height(8.dp))
                // 新仓库最该先做的是忽略构建产物，否则一提交就是上千个文件
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (state.hasGitignore) "已有 .gitignore" else "建议先生成 .gitignore",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { showIgnore = true }) {
                        Text(
                            if (state.hasGitignore) "追加规则" else "生成",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        ChangeList(
            status = state.status,
            busy = state.busy,
            onStage = onStage,
            onUnstage = onUnstage,
            onStageAll = onStageAll,
            onUnstageAll = {},
            modifier = Modifier.weight(1f),
        )
        if (state.status.canCommit) {
            CommitBar(busy = state.busy, stagedCount = state.status.stagedFiles.size, onCommit = onCommit)
        }
    }
    }

    if (showIgnore) {
        IgnoreProfileDialog(
            onDismiss = { showIgnore = false },
            onPick = { p ->
                showIgnore = false
                onWriteGitignore(p)
            },
        )
    }
}

// ------------------------------------------------------------------ Error

@Composable
private fun ErrorContent(
    message: String,
    onBack: () -> Unit,
    onReinit: (() -> Unit)? = null,
) {
    BackHandler(enabled = true) { onBack() }
    var confirmReinit by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Default.Close,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text("打不开这个仓库", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onBack) { Text("返回列表") }
                // 只有"仓库损坏"这一类错误值得提供重建入口
                if (onReinit != null) {
                    TextButton(onClick = { confirmReinit = true }) {
                        Text("重建仓库", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    if (confirmReinit && onReinit != null) {
        AlertDialog(
            onDismissRequest = { confirmReinit = false },
            title = { Text("重建仓库？") },
            text = {
                Text(
                    "将删除损坏的 .git 目录并重新初始化。\n\n" +
                    "工作区里的文件不会被删除。但原来的提交历史、分支、标签会全部丢失，无法恢复。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmReinit = false
                    onReinit()
                }) { Text("确认重建", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmReinit = false }) { Text("取消") } },
        )
    }
}

// ============================================================== 二期界面组件

/**
 * 统一的"操作行"：左边标题/副标题，右边一个或多个按钮。
 * 二期各列表都是这个形状，抽出来避免每个 Tab 重写一遍 Row/Text 排版。
 */
@Composable
private fun ListRow(
    title: String,
    subtitle: String? = null,
    emphasized: Boolean = false,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing()
    }
}

/**
 * 需要远端仓库才能用的页签，在没绑远端时显示的占位。
 *
 * 页签本身是禁用的，用户正常情况下点不进来；这块内容只会在
 * 手势滑动到一半、还没被弹回时短暂出现，所以文案要能独立说清原因。
 */
@Composable
private fun RemoteRequiredHint(tabName: String) {
    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            "「$tabName」需要先绑定远端仓库。\n到「远程」页添加一个远程地址后再使用。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 空列表占位 */
@Composable
private fun EmptyHint(text: String) {
    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 简单文本输入对话框，多处复用（新建分支/标签/远程/重命名） */
@Composable
private fun TextInputDialog(
    title: String,
    label: String,
    initial: String = "",
    supporting: String? = null,
    confirmText: String = "确定",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(label) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (supporting != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        supporting,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text.trim()) },
                enabled = text.isNotBlank(),
            ) { Text(confirmText) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 分支 Tab */
@Composable
private fun BranchesTab(
    state: LocalUiState.Ready,
    onCreate: (String, Boolean, String?) -> Unit,
    onCheckout: (String) -> Unit,
    onDelete: (String, Boolean) -> Unit,
    onRename: (String?, String) -> Unit,
    onMerge: (String, Boolean) -> Unit,
    onRebase: (String) -> Unit,
    onDeleteRemote: (String) -> Unit,
    hasSafetyPassword: Boolean,
    verifySafetyPassword: (String) -> Boolean,
) {
    var showCreate by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<String?>(null) }
    // 强制删除分支需要安全密码时的目标分支
    var forceDeleteBranch: String? by remember { mutableStateOf(null) }
    var remoteDeleteTarget by remember { mutableStateOf<String?>(null) }
    var pendingCheckout by remember { mutableStateOf<String?>(null) }
    // 点分支行弹出操作菜单：切换/合并/变基/改名/删除都放这里，
    // 全部平铺成一排按钮会挤爆手机宽度
    var menuTarget by remember { mutableStateOf<BranchInfo?>(null) }

    val locals = state.branches.filter { !it.isRemote }
    val remotes = state.branches.filter { it.isRemote }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "本地分支 ${locals.size}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = { showCreate = true },
                    enabled = !state.busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) { Text("新建", style = MaterialTheme.typography.labelMedium) }
            }
        }

        items(locals, key = { "b-" + it.name }) { b ->
            ListRow(
                title = b.name + if (b.isCurrent) "（当前）" else "",
                subtitle = buildString {
                    append(b.sha.take(7))
                    if (b.upstream != null) {
                        append(" → ").append(b.upstream)
                        if (b.ahead > 0) append(" ↑").append(b.ahead)
                        if (b.behind > 0) append(" ↓").append(b.behind)
                    }
                },
                emphasized = b.isCurrent,
                modifier = Modifier.clickable(enabled = !state.busy) { menuTarget = b },
            ) {
                Text(
                    "操作",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Divider(color = MaterialTheme.colorScheme.surfaceVariant)
        }

        if (remotes.isNotEmpty()) {
            item {
                Text(
                    "远程分支 ${remotes.size}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                )
            }
            items(remotes, key = { "r-" + it.name }) { b ->
                ListRow(
                    title = b.name,
                    subtitle = b.sha.take(7),
                ) {
                    TextButton(
                        // 必须带上远程分支全名做起点，否则会从当前 HEAD 建分支
                        onClick = { onCreate(b.displayName, true, b.name) },
                        enabled = !state.busy,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) { Text("检出", style = MaterialTheme.typography.labelMedium) }
                    TextButton(
                        // 删的是远端服务器上的分支，所以要在分支列表里
                        // 而不是"远程仓库地址"那一页 —— 用户想删分支时
                        // 一定先想到"分支"这个页签
                        onClick = { remoteDeleteTarget = b.name },
                        enabled = !state.busy,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Text(
                            "删除",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                Divider(color = MaterialTheme.colorScheme.surfaceVariant)
            }
        }
    }

    menuTarget?.let { b ->
        val isProtected = b.name == "main" || b.name == "master"
        AlertDialog(
            onDismissRequest = { menuTarget = null },
            title = {
                Text(b.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            text = {
                Column {
                    if (!b.isCurrent) {
                        MenuAction("切换到此分支") { menuTarget = null; pendingCheckout = b.name }
                        MenuAction("合并到当前分支") { menuTarget = null; onMerge(b.name, false) }
                        MenuAction("把当前分支变基到它上面") { menuTarget = null; onRebase(b.name) }
                    } else {
                        Text(
                            "这是当前所在分支",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MenuAction("重命名") { menuTarget = null; renameTarget = b.name }
                    if (!b.isCurrent && !isProtected) {
                        MenuAction("删除", danger = true) { menuTarget = null; deleteTarget = b.name }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { menuTarget = null }) { Text("关闭") } },
        )
    }

    if (showCreate) {
        TextInputDialog(
            title = "新建分支",
            label = "分支名",
            supporting = "将从当前 HEAD 拉出新分支并切换过去",
            confirmText = "创建",
            onDismiss = { showCreate = false },
            onConfirm = { name ->
                showCreate = false
                onCreate(name, true, null)
            },
        )
    }

    renameTarget?.let { old ->
        TextInputDialog(
            title = "重命名分支",
            label = "新名称",
            initial = old,
            supporting = "重命名 $old",
            confirmText = "重命名",
            onDismiss = { renameTarget = null },
            onConfirm = { name ->
                renameTarget = null
                onRename(old, name)
            },
        )
    }

    deleteTarget?.let { name ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除分支？") },
            text = {
                Text("将删除本地分支 $name。\n\n如果该分支有未合并的提交，会先失败提示；确认要强制删除时再点「强制删除」。")
            },
            confirmButton = {
                TextButton(onClick = {
                    val n = name
                    deleteTarget = null
                    onDelete(n, false)
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = {
                    // 强制删除会丢掉未合并的提交，和其它高危操作同级
                    deleteTarget = null
                    if (hasSafetyPassword) {
                        forceDeleteBranch = name
                    } else {
                        onDelete(name, true)
                    }
                }) { Text("强制删除", color = MaterialTheme.colorScheme.error) }
            },
        )
    }

    forceDeleteBranch?.let { name ->
        SafetyPasswordDialog(
            title = "输入安全密码",
            message = "强制删除分支 $name 会丢弃该分支上未合并的提交，此操作需要安全密码。",
            verify = verifySafetyPassword,
            onVerified = {
                forceDeleteBranch = null
                onDelete(name, true)
            },
            onDismiss = { forceDeleteBranch = null },
        )
    }

    pendingCheckout?.let { name ->
        AlertDialog(
            onDismissRequest = { pendingCheckout = null },
            title = { Text("切换分支？") },
            text = { Text("切换到 $name。\n\n如果工作区有未提交的改动且会冲突，切换会被拒绝 —— 可以先去「储藏」把改动存起来。") },
            confirmButton = {
                TextButton(onClick = {
                    pendingCheckout = null
                    onCheckout(name)
                }) { Text("切换") }
            },
            dismissButton = { TextButton(onClick = { pendingCheckout = null }) { Text("取消") } },
        )
    }

    // 删除远端分支的确认
    remoteDeleteTarget?.let { full ->
        // 远端分支名形如 origin/feature；删除要带全名，显示用短名
        val short = full.substringAfter('/')
        AlertDialog(
            onDismissRequest = { remoteDeleteTarget = null },
            title = { Text("删除远端分支？") },
            text = {
                Column {
                    Text(short, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "会从远端服务器上删除这个分支。其他人的本地分支不受影响，" +
                            "但基于它的合并请求会失效。\n\n" +
                            "本地如果还留着同名分支，可以之后重新推送恢复。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = full
                    remoteDeleteTarget = null
                    onDeleteRemote(target)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { remoteDeleteTarget = null }) { Text("取消") }
            },
        )
    }
}

/** 储藏 Tab */
@Composable
private fun StashesTab(
    state: LocalUiState.Ready,
    onStash: (String?) -> Unit,
    onApply: (Int) -> Unit,
    onPop: (Int) -> Unit,
    onDrop: (Int) -> Unit,
) {
    var showStash by remember { mutableStateOf(false) }
    var dropTarget by remember { mutableStateOf<StashEntry?>(null) }
    val hasChanges = state.status.files.isNotEmpty()

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "储藏 ${state.stashes.size} 条",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(
                onClick = { showStash = true },
                enabled = !state.busy && hasChanges,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) { Text("储藏当前改动", style = MaterialTheme.typography.labelMedium) }
        }

        if (!hasChanges) {
            Text(
                "工作区没有改动可储藏",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        if (state.stashes.isEmpty()) {
            EmptyHint("没有储藏记录。\n切分支前可以把改动存进这里。")
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(state.stashes, key = { "s-" + it.index }) { entry ->
                    ListRow(
                        title = entry.message.lineSequence().firstOrNull().orEmpty()
                            .ifBlank { "（无说明）" },
                        subtitle = "${entry.ref} · ${entry.sha.take(7)}",
                    ) {
                        TextButton(
                            onClick = { onPop(entry.index) },
                            enabled = !state.busy,
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) { Text("恢复", style = MaterialTheme.typography.labelMedium) }
                        TextButton(
                            onClick = { onApply(entry.index) },
                            enabled = !state.busy,
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) { Text("应用", style = MaterialTheme.typography.labelMedium) }
                        TextButton(
                            onClick = { dropTarget = entry },
                            enabled = !state.busy,
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) {
                            Text("丢弃", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Divider(color = MaterialTheme.colorScheme.surfaceVariant)
                }
            }
        }
    }

    if (showStash) {
        TextInputDialog(
            title = "储藏当前改动",
            label = "说明（可留空）",
            supporting = "未跟踪的新文件也会一起储藏，之后可在这里恢复",
            confirmText = "储藏",
            onDismiss = { showStash = false },
            onConfirm = { msg ->
                showStash = false
                onStash(msg.ifBlank { null })
            },
        )
    }

    dropTarget?.let { entry ->
        AlertDialog(
            onDismissRequest = { dropTarget = null },
            title = { Text("丢弃储藏？") },
            text = {
                Text("将永久删除 ${entry.ref}，无法恢复。\n\n只是想用一下内容的话，请用「应用」或「恢复」。")
            },
            confirmButton = {
                TextButton(onClick = {
                    val i = entry.index
                    dropTarget = null
                    onDrop(i)
                }) { Text("丢弃", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { dropTarget = null }) { Text("取消") } },
        )
    }
}

/** 标签 Tab */
@Composable
private fun TagsTab(
    state: LocalUiState.Ready,
    onCreate: (String, String?, Boolean) -> Unit,
    onDelete: (String, Boolean) -> Unit,
    onPushTags: () -> Unit,
    onFetchTags: () -> Unit,
    hasSafetyPassword: Boolean,
    verifySafetyPassword: (String) -> Boolean,
) {
    var showCreate by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<String?>(null) }
    // 等安全密码的标签名。写在 deleteTarget?.let 里面的话，
    // deleteTarget 被清空的那一帧这个状态就跟着没了
    var passwordTarget by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "标签 ${state.tags.size}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(
                onClick = { showCreate = true },
                enabled = !state.busy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) { Text("新建标签", style = MaterialTheme.typography.labelMedium) }
        }

        // 标签的同步按钮单独一行：标签不会随 push 自动上传，
        // 这是最容易被误解的一点，所以按钮旁边直接把话说清楚
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 0.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = onPushTags,
                enabled = !state.busy && state.tags.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) { Text("推到远端", style = MaterialTheme.typography.labelMedium) }
            FilledTonalButton(
                onClick = onFetchTags,
                enabled = !state.busy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) { Text("从远端拉取", style = MaterialTheme.typography.labelMedium) }
        }
        Text(
            "标签是给某个提交起的固定名字，用来标记发布版本（如 v1.2.0）。" +
                "它和分支不同：分支会随新提交前进，标签永远指向同一个提交，所以适合当版本号。" +
                "注意普通推送不会带上标签，需要在这里单独推。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        if (state.tags.isEmpty()) {
            EmptyHint("还没有标签。\n发布一个版本时用 v1.0.0 这类名称打标签。")
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(state.tags, key = { "t-" + it.name }) { t ->
                    ListRow(
                        title = t.name,
                        subtitle = buildString {
                            append(if (t.annotated) "附注标签" else "轻量标签")
                            append(" · ").append(t.sha.take(7))
                            if (!t.message.isNullOrBlank()) append(" · ").append(t.message)
                        },
                    ) {
                        TextButton(
                            onClick = { deleteTarget = t.name },
                            enabled = !state.busy,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Text("删除", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Divider(color = MaterialTheme.colorScheme.surfaceVariant)
                }
            }
        }
    }

    if (showCreate) {
        var name by remember { mutableStateOf("") }
        var msg by remember { mutableStateOf("") }
        var annotated by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text("新建标签") },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("标签名，如 v1.0.0") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = msg,
                        onValueChange = { msg = it },
                        label = { Text("说明（可选）") },
                        enabled = annotated,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = annotated, onCheckedChange = { annotated = it })
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "附注标签",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(
                        if (annotated) "记录打标签人和时间，适合发布版本"
                        else "只是一个指针，不记录额外信息",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val n = name
                        val m = msg
                        val a = annotated
                        showCreate = false
                        onCreate(n, m.ifBlank { null }, a)
                    },
                    enabled = name.isNotBlank(),
                ) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text("取消") } },
        )
    }

    deleteTarget?.let { name ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除标签 $name？") },
            text = {
                Text(
                    "「只删本地」只删这台设备上的标签。\n" +
                        "「删本地和远端」会同时从远端 origin 上删掉同名标签" +
                        "（远端本来就没有也算成功），别人将无法再通过这个标签取代码。\n\n" +
                        "⚠ 如果 GitHub 上有基于这个标签的 Release，删掉标签会让那个 Release " +
                        "变成草稿 —— 它不会被自动删除，需要你到发行版页面自己删。\n\n" +
                        "标签删掉后不可恢复。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        val n = name
                        deleteTarget = null
                        onDelete(n, false)
                    }) { Text("只删本地") }
                    TextButton(onClick = {
                        val n = name
                        deleteTarget = null
                        if (hasSafetyPassword) passwordTarget = n else onDelete(n, true)
                    }) { Text("删本地和远端", color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } },
        )
    }

    passwordTarget?.let { name ->
        SafetyPasswordDialog(
            title = "输入安全密码",
            message = "删除远端 origin 上的标签 $name 会让其他人下载不到这个版本，此操作需要安全密码。",
            verify = verifySafetyPassword,
            onVerified = {
                passwordTarget = null
                onDelete(name, true)
            },
            onDismiss = { passwordTarget = null },
        )
    }

}

/** 远程 Tab */
@Composable
private fun RemotesTab(
    state: LocalUiState.Ready,
    onSet: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    remoteRepos: List<com.gitmanager.github.Repo>,
    onBind: (name: String, url: String) -> Unit,
    onFetch: () -> Unit,
    onPull: () -> Unit,
    onPush: (force: Boolean) -> Unit,
    hasSafetyPassword: Boolean,
    verifySafetyPassword: (String) -> Boolean,
) {
    var editing by remember { mutableStateOf<RemoteInfo?>(null) }
    var showAdd by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<String?>(null) }
    var showBind by remember { mutableStateOf(false) }
    var showForcePush by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "远程 ${state.remotes.size}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (remoteRepos.isNotEmpty()) {
                FilledTonalButton(
                    onClick = { showBind = true },
                    enabled = !state.busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) { Text("绑定仓库", style = MaterialTheme.typography.labelMedium) }
                Spacer(Modifier.width(6.dp))
            }
            FilledTonalButton(
                onClick = { showAdd = true },
                enabled = !state.busy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) { Text("手填地址", style = MaterialTheme.typography.labelMedium) }
        }

        // 绑定后的同步操作区：没有远端时这些按钮没有意义，直接不显示
        if (state.remotes.isNotEmpty()) {
            val busy = state.busy
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onFetch,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) { Text("获取", style = MaterialTheme.typography.labelMedium) }
                FilledTonalButton(
                    onClick = onPull,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) { Text("拉取", style = MaterialTheme.typography.labelMedium) }
                FilledTonalButton(
                    onClick = { onPush(false) },
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) { Text("推送", style = MaterialTheme.typography.labelMedium) }
                // 强推和其他三个按钮同尺寸同形状，只把文字改成错误色：
                // 之前用 TextButton（无背景）单独一个，视觉上像"次要链接"，
                // 而这个操作恰恰是最危险的那个，不该看起来更轻
                FilledTonalButton(
                    onClick = { showForcePush = true },
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text(
                        "强推",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Text(
                "获取只更新远端信息，不动工作区；拉取会把远端改动合并到当前分支。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        } else {
            Text(
                "还没有绑定远端仓库。绑定后才能获取、拉取和推送。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        if (state.remotes.isEmpty()) {
            EmptyHint("还没有配置远程仓库。\n添加后可以在这里管理地址。")
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(state.remotes, key = { "rm-" + it.name }) { rm ->
                    ListRow(title = rm.name, subtitle = rm.url) {
                        TextButton(
                            onClick = { editing = rm },
                            enabled = !state.busy,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("编辑", style = MaterialTheme.typography.labelMedium) }
                        TextButton(
                            onClick = { removeTarget = rm.name },
                            enabled = !state.busy,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) {
                            Text("删除", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Divider(color = MaterialTheme.colorScheme.surfaceVariant)
                }

            }
        }
    }


    if (showAdd) {
        var name by remember { mutableStateOf("origin") }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("添加远程") },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("地址") },
                        singleLine = true,
                        placeholder = { Text("https://example.com/repo.git") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val n = name
                        val u = url
                        showAdd = false
                        onSet(n, u)
                    },
                    enabled = name.isNotBlank() && url.isNotBlank(),
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("取消") } },
        )
    }

    // ---- 从 GitHub 仓库列表绑定 ----
    if (showBind) {
        BindRemoteDialog(
            remoteRepos = remoteRepos,
            existingNames = state.remotes.map { it.name }.toSet(),
            onDismiss = { showBind = false },
            onBind = { name, url ->
                showBind = false
                onBind(name, url)
            },
        )
    }

    // ---- 强制推送确认 ----
    // 强推会覆盖远端历史，别人基于旧历史的工作会全部错乱，
    // 所以必须单独确认，且说清楚代价
    // 强制推送通过确认框后，若设了安全密码还要再验一次
    var forcePushPassword by remember { mutableStateOf(false) }

    if (forcePushPassword) {
        SafetyPasswordDialog(
            title = "输入安全密码",
            message = "强制推送会覆盖远端分支历史，此操作需要安全密码。",
            verify = verifySafetyPassword,
            onVerified = {
                forcePushPassword = false
                onPush(true)
            },
            onDismiss = { forcePushPassword = false },
        )
    }

    if (showForcePush) {
        AlertDialog(
            onDismissRequest = { showForcePush = false },
            title = { Text("强制推送？") },
            text = {
                Text(
                    "强制推送会覆盖远端分支的历史。\n" +
                        "如果别人已经基于当前远端历史提交过，他们的工作会变得无法合并。\n\n" +
                        "只有在自己独占的分支上、且确定要丢弃远端改动时才用它。",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showForcePush = false
                    if (hasSafetyPassword) forcePushPassword = true else onPush(true)
                }) { Text("强制推送", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showForcePush = false }) { Text("取消") }
            },
        )
    }

    editing?.let { rm ->
        var url by remember(rm.name) { mutableStateOf(rm.url) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("编辑远程 ${rm.name}") },
            text = {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("地址") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val u = url
                        editing = null
                        onSet(rm.name, u)
                    },
                    enabled = url.isNotBlank(),
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } },
        )
    }

    removeTarget?.let { name ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("删除远程？") },
            text = { Text("将移除远程 $name 的地址配置。本地分支和提交不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    removeTarget = null
                    onRemove(name)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removeTarget = null }) { Text("取消") } },
        )
    }
}

/** .gitignore 预设选择 */
@Composable
private fun IgnoreProfileDialog(
    onDismiss: () -> Unit,
    onPick: (IgnoreProfile) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("生成 .gitignore") },
        text = {
            Column {
                Text(
                    "选择项目类型，会写入对应的忽略规则。已有 .gitignore 时会追加，不覆盖原有内容。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(12.dp))
                IgnoreProfile.entries.forEach { p ->
                    TextButton(
                        onClick = { onPick(p) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(p.label, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * 写入 / 替换 LICENSE 的选择框。
 *
 * 两个必须交代清楚的背景，否则用户会误解这个操作：
 *
 * 1. 这不是"改 GitHub 上的许可证设置"。GitHub 的 license 字段是从仓库里的
 *    LICENSE 文件推断出来的只读属性，没有任何 API 能直接改（PATCH /repos
 *    的参数表里没有 license 字段）。所以这里做的是"写入文件"。
 *
 * 2. 写文件不等于生效。要等提交并推送到默认分支，GitHub 才会重新识别。
 *    这个操作只产生一个工作区改动，用户在提交页确认后才算数。
 *
 * 另外把"已有 LICENSE 会被覆盖"直接写在界面上：许可证不是可叠加的东西，
 * 一个仓库同时挂 MIT 和 GPL 两份全文在法律上自相矛盾。
 */
@Composable
private fun LicensePickerDialog(
    existingFileName: String?,
    defaultYear: String,
    defaultHolder: String,
    onDismiss: () -> Unit,
    onConfirm: (LicenseTemplate, String, String) -> Unit,
) {
    var picked by remember { mutableStateOf(null as LicenseTemplate?) }
    var year by remember { mutableStateOf(defaultYear) }
    var holder by remember { mutableStateOf(defaultHolder) }
    var expanded by remember { mutableStateOf(false) }

    val needsInfo = picked?.let { LicenseText.needsCopyrightInfo(it) } ?: false

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existingFileName != null) "替换 LICENSE" else "写入 LICENSE") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                if (existingFileName != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            "仓库里已有 $existingFileName，会被整份覆盖。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }

                Text(
                    "选择许可证后写入仓库的 LICENSE 文件。写入只是产生一个改动，" +
                        "需要在提交页提交并推送到默认分支后，GitHub 才会重新识别。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))

                // 13 个模板全展开会让对话框很长，用下拉更省空间
                Box {
                    OutlinedButton(
                        onClick = { expanded = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            picked?.displayName ?: "选择许可证",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text("▾")
                    }
                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        modifier = Modifier.heightIn(max = 320.dp),
                    ) {
                        LicenseTemplate.entries.forEach { t ->
                            DropdownMenuItem(
                                text = { Text(t.displayName, style = MaterialTheme.typography.bodyMedium) },
                                onClick = {
                                    picked = t
                                    expanded = false
                                },
                            )
                        }
                    }
                }

                // 只有 MIT / Apache / BSD 这几类需要署名与年份，
                // 不需要的就不显示输入框，避免用户以为填了才有用
                if (needsInfo) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = year,
                        onValueChange = { year = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("年份") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = holder,
                        onValueChange = { holder = it },
                        label = { Text("版权人") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(12.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        "更换许可证涉及版权与既有贡献者的权利，不是纯技术操作。" +
                            "已发布的项目改许可证前请先确认你有权这么做。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = picked != null,
                onClick = { picked?.let { onConfirm(it, year, holder) } },
            ) { Text("写入") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

// ============================================================ 三期界面组件

/**
 * 冲突解决页。
 *
 * 这是三期的核心交互。设计取舍：
 *
 * 手机上手写三方合并几乎不可行（屏幕小、没有并排 diff），所以主路径是
 * "整文件采用某一侧"，这是 `git checkout --ours/--theirs` 的标准做法，
 * 语义准确、不会引入人为错误。需要精细处理时再进编辑器手动改。
 */
@Composable
private fun ConflictsTab(
    state: LocalUiState.Ready,
    onResolve: (String, ConflictSide) -> Unit,
    onLoadContent: (String, (String?) -> Unit) -> Unit,
    onSaveContent: (String, String) -> Unit,
    onCommitMerge: (String?) -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
    onAbort: () -> Unit,
    onOpenDetail: (String, (CommitDetail?) -> Unit) -> Unit,
) {
    var editingPath by remember { mutableStateOf<String?>(null) }
    var abortConfirm by remember { mutableStateOf(false) }
    var mergeMsg by remember { mutableStateOf("") }
    var showMsgDialog by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        OperationBanner(
            operation = state.operation,
            conflictCount = state.conflicts.size,
            busy = state.busy,
            onAbort = { abortConfirm = true },
            onContinue = onContinue,
            onSkip = onSkip,
            onCommitMerge = { showMsgDialog = true },
        )

        if (state.conflicts.isEmpty()) {
            EmptyHint("没有待解决的冲突。")
        } else {
            Text(
                "逐项处理：可以整文件采用某一侧，也可以手动编辑。\n全部解决后再点上方「完成合并」或「继续」。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            LazyColumn(Modifier.weight(1f)) {
                items(state.conflicts, key = { "c-" + it.path }) { c ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Text(
                            c.fileName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (c.dirName.isNotEmpty()) {
                            Text(
                                c.dirName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        // 明确标出哪一侧没有这个文件 —— 否则"采用我方"
                        // 在对方新增文件的场景下等于什么都没做，用户会困惑
                        Text(
                            buildString {
                                append(if (c.hasOurs) "我方有" else "我方无")
                                append(" · ")
                                append(if (c.hasTheirs) "对方有" else "对方无")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilledTonalButton(
                                onClick = { onResolve(c.path, ConflictSide.Ours) },
                                enabled = !state.busy,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp),
                            ) { Text("用我方", style = MaterialTheme.typography.labelSmall) }
                            FilledTonalButton(
                                onClick = { onResolve(c.path, ConflictSide.Theirs) },
                                enabled = !state.busy,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp),
                            ) { Text("用对方", style = MaterialTheme.typography.labelSmall) }
                            OutlinedButton(
                                onClick = { editingPath = c.path },
                                enabled = !state.busy,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp),
                            ) { Text("手动编辑", style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                    Divider(color = MaterialTheme.colorScheme.surfaceVariant)
                }
            }
        }
    }

    editingPath?.let { path ->
        ConflictEditorDialog(
            path = path,
            onDismiss = { editingPath = null },
            onLoad = onLoadContent,
            onSave = { content ->
                editingPath = null
                onSaveContent(path, content)
            },
        )
    }

    if (showMsgDialog) {
        AlertDialog(
            onDismissRequest = { showMsgDialog = false },
            title = { Text("完成合并") },
            text = {
                Column {
                    Text(
                        "所有冲突都已解决，将创建一个合并提交。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = mergeMsg,
                        onValueChange = { mergeMsg = it },
                        label = { Text("合并说明（可留空）") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val m = mergeMsg
                    showMsgDialog = false
                    onCommitMerge(m.ifBlank { null })
                }) { Text("提交") }
            },
            dismissButton = { TextButton(onClick = { showMsgDialog = false }) { Text("取消") } },
        )
    }

    if (abortConfirm) {
        AlertDialog(
            onDismissRequest = { abortConfirm = false },
            title = { Text("中止当前操作？") },
            text = {
                Text(
                    "将放弃这次${state.operation.label}，回到开始前的状态。\n\n" +
                    "已经做的冲突解决改动会全部丢失。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    abortConfirm = false
                    onAbort()
                }) { Text("中止", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { abortConfirm = false }) { Text("继续处理") } },
        )
    }
}

/**
 * 多步操作的状态横幅。
 *
 * 为什么必须有：处在合并/变基中途时，用户在"改动"页看到的是一堆
 * 奇怪的文件状态，如果没有横幅说明，会以为是数据坏了。
 */
@Composable
private fun OperationBanner(
    operation: RepoOperation,
    conflictCount: Int,
    busy: Boolean,
    onAbort: () -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
    onCommitMerge: () -> Unit,
) {
    if (operation == RepoOperation.None) return

    val bg = when (operation) {
        RepoOperation.Merging -> MaterialTheme.colorScheme.secondaryContainer
        RepoOperation.Rebasing -> MaterialTheme.colorScheme.tertiaryContainer
        RepoOperation.CherryPicking -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.errorContainer
    }

    Surface(color = bg, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                buildString {
                    append(operation.label)
                    if (conflictCount > 0) append(" · 剩 $conflictCount 个冲突")
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (operation == RepoOperation.Merging) {
                    if (conflictCount == 0) {
                        FilledTonalButton(
                            onClick = onCommitMerge,
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                            modifier = Modifier.height(30.dp),
                        ) { Text("完成合并", style = MaterialTheme.typography.labelSmall) }
                    }
                }
                if (operation == RepoOperation.Rebasing) {
                    if (conflictCount == 0) {
                        FilledTonalButton(
                            onClick = onContinue,
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                            modifier = Modifier.height(30.dp),
                        ) { Text("继续变基", style = MaterialTheme.typography.labelSmall) }
                    }
                    OutlinedButton(
                        onClick = onSkip,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp),
                    ) { Text("跳过此提交", style = MaterialTheme.typography.labelSmall) }
                }
                OutlinedButton(
                    onClick = onAbort,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                    modifier = Modifier.height(30.dp),
                ) {
                    Text(
                        "中止",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

/**
 * 冲突文件的手动编辑器。
 *
 * 加载时显示 git 写入的冲突标记原文（<<<<<<< ======= >>>>>>>），
 * 用户自己改完保存即标记为已解决。不尝试自动去掉标记 ——
 * 自动处理冲突内容等于替用户做决定，风险太高。
 */
@Composable
private fun ConflictEditorDialog(
    path: String,
    onDismiss: () -> Unit,
    onLoad: (String, (String?) -> Unit) -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember(path) { mutableStateOf<String?>(null) }

    LaunchedEffect(path) {
        onLoad(path) { loaded -> text = loaded }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                path.substringAfterLast('/'),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column {
                Text(
                    "编辑内容，保存后即标记为已解决。冲突标记 <<<<<<< 需要你手动删除。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                val content = text
                if (content == null) {
                    Text("这个冲突需要选择一侧（该文件在当前分支不存在）。",
                        style = MaterialTheme.typography.bodySmall)
                } else {
                    OutlinedTextField(
                        value = content,
                        onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 320.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                }
            }
        },
        confirmButton = {
            val content = text
            TextButton(
                onClick = { content?.let(onSave) },
                enabled = content != null,
            ) { Text("保存并标记已解决") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 子模块 Tab（只读） */
@Composable
private fun SubmodulesTab(state: LocalUiState.Ready) {
    Column(Modifier.fillMaxSize()) {
        if (state.submodules.isEmpty()) {
            EmptyHint("这个仓库没有子模块。")
        } else {
            Text(
                "子模块只是列表展示。添加或更新子模块需要从远程下载代码（网络操作），本版本不含。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            LazyColumn(Modifier.weight(1f)) {
                items(state.submodules, key = { "sm-" + it.path }) { sm ->
                    ListRow(
                        title = sm.path,
                        subtitle = buildString {
                            append(sm.sha.take(7))
                            append(" · ")
                            append(
                                when {
                                    sm.modified -> "内容与记录不一致"
                                    sm.initialized -> "已初始化"
                                    else -> "未初始化（目录为空）"
                                }
                            )
                        },
                    ) { }
                    if (sm.url.isNotEmpty()) {
                        Text(
                            sm.url,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Divider(color = MaterialTheme.colorScheme.surfaceVariant)
                }
            }
        }
    }
}

/** blame 结果页 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BlameSheet(
    path: String,
    lines: List<BlameLine>,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(horizontal = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        path.substringAfterLast('/'),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (path.contains('/')) {
                        Text(
                            path.substringBeforeLast('/'),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "关闭")
                }
            }
            Text(
                "${lines.size} 行 · 每行显示归属提交和作者",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Divider(Modifier.padding(vertical = 8.dp))

            LazyColumn(Modifier.weight(1f)) {
                items(lines, key = { "bl-" + it.lineNo }) { l ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        // 行号
                        Text(
                            l.lineNo.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(38.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                l.content,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                            )
                            Text(
                                l.shortSha + "  " + l.author,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 绑定远端仓库的对话框。
 *
 * 从已登录账号的仓库列表里挑一个，自动填好地址与远程名。
 * 相比手打地址的好处不只是省事：手打 `owner/repo` 时大小写、
 * 连字符打错一个字符，GitHub 会静默重定向到别的仓库或直接 404，
 * 用户很难自己发现。
 */
@Composable
private fun BindRemoteDialog(
    remoteRepos: List<com.gitmanager.github.Repo>,
    existingNames: Set<String>,
    onDismiss: () -> Unit,
    onBind: (name: String, url: String) -> Unit,
) {
    // 远程名默认 origin；已被占用时用 origin2、origin3…
    // 直接让用户手填会撞名，撞名后 setRemote 会静默覆盖原有的
    val defaultName = remember(existingNames) {
        if ("origin" !in existingNames) "origin"
        else generateSequence(2) { it + 1 }
            .map { "origin$it" }
            .first { it !in existingNames }
    }
    var name by remember(defaultName) { mutableStateOf(defaultName) }
    var selected by remember { mutableStateOf<com.gitmanager.github.Repo?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("绑定远端仓库") },
        text = {
            Column(Modifier.heightIn(max = 420.dp)) {
                Text(
                    "绑定后可以获取、拉取、推送。选一个仓库：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))

                LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 260.dp)) {
                    items(remoteRepos, key = { it.id }) { r ->
                        val isSel = selected?.id == r.id
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { selected = r }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = isSel, onClick = { selected = r })
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (r.private) PrivateLock()
                                    Text(
                                        r.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isSel) FontWeight.SemiBold
                                        else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    r.fullName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.filter { c -> !c.isWhitespace() } },
                    label = { Text("远程名") },
                    singleLine = true,
                    isError = name in existingNames,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (name in existingNames) {
                    Text(
                        "「$name」已存在，绑定会覆盖它原来的地址",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    selected?.let { r ->
                        onBind(
                            name.trim(),
                            r.cloneUrl ?: "https://github.com/${r.fullName}",
                        )
                    }
                },
                enabled = selected != null && name.isNotBlank(),
            ) { Text("绑定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
