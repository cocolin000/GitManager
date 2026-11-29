package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalContext

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gitmanager.github.Release
import com.gitmanager.github.ReleaseAsset
import com.gitmanager.github.label

/**
 * 发布详情页（图4）。
 *
 * 结构自上而下：版本号 → 最新徽章 → 发布人/时间 → 说明正文(Markdown)
 *              → 资产列表（名称 + 体积）→ 下载。
 *
 * 说明正文用 MarkdownView 渲染而不是 Text：作者的 Changelog 里
 * 有有序/无序列表、粗体、链接、代码块，纯文本会把标记符号漏出来。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReleaseDetailScreen(
    repoName: String,
    repoFullName: String,
    release: Release,
    isLatest: Boolean,
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
    /** 删除进行中的状态 */
    deleting: DeleteReleaseState? = null,
    /** 删除这个发行版 */
    onDeleteRelease: () -> Unit = {},
    /** 关闭删除结果提示 */
    onClearDeleteResult: () -> Unit = {},
    /** 删除成功：由上层退回列表 */
    onDeleted: () -> Unit = {},
    /** 编辑发行版的中途状态（含本地草稿） */
    editing: EditReleaseState? = null,
    /** 开始编辑（建草稿）。点「编辑」时调用 */
    onBeginEdit: () -> Unit = {},
    /** 放弃编辑，不提交任何改动 */
    onCancelEdit: () -> Unit = {},
    /** 保存草稿里的全部改动 */
    onSaveEdit: () -> Unit = {},
    /** 关闭保存结果提示 */
    onClearEditResult: () -> Unit = {},
    /** 以下都是改草稿，不发请求 */
    onEditTitle: (String) -> Unit = {},
    onEditBody: (String) -> Unit = {},
    onEditDraftFlag: (Boolean) -> Unit = {},
    onEditPrerelease: (Boolean) -> Unit = {},
    onMarkAssetDeleted: (Long) -> Unit = {},
    onUndoAssetDeleted: (Long) -> Unit = {},
    onEditAssetName: (assetId: Long, newName: String) -> Unit = { _, _ -> },
    onAddAssetFile: (java.io.File, String) -> Unit = { _, _ -> },
    onRemovePendingAsset: (Int) -> Unit = {},
    onStartRenameAsset: (Long) -> Unit = {},
    onCancelRenameAsset: () -> Unit = {},
    /** 检查某个名字是否与其它附件冲突 */
    onCheckNameConflict: (name: String, exceptAssetId: Long?) -> Boolean = { _, _ -> false },
    /** 是否设置了安全密码 */
    hasSafetyPassword: Boolean = false,
    /** 校验安全密码 */
    verifySafetyPassword: (String) -> Boolean = { true },
) {
    var confirmDelete by remember { mutableStateOf(false) }
    /**
     * 编辑对话框是否展开。
     *
     * **只看 editing 一个状态源**，不另设本地开关。
     * 之前这里是 `var showEdit by remember`，和 ViewModel 的 editingRelease
     * 各管一半，点取消只清了 editingRelease 而 showEdit 还是 true：
     * 对话框关不掉，且界面用一个临时空草稿渲染，所有输入进到 ViewModel
     * 都被 `editingRelease ?: return` 吃掉 —— 表现就是"取消没反应，
     * 之后也点不动任何东西"。派生状态不会出现这种不一致。
     *
     * saved != null 表示刚保存成功：此时也该关掉。
     */
    val showEdit = editing != null && editing.saved == null
    // 选附件要读 content:// Uri，需要 Context
    val context = LocalContext.current
    // 删除确认框通过后，若设了安全密码再验一次
    var askPassword by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    // 删除成功后返回列表：这里只负责"发出意图"，
    // 导航由上层统一处理（ViewModel 不碰导航）
    LaunchedEffect(deleting?.deletedId) {
        if (deleting?.deletedId != null) {
            onDeleted()
            onClearDeleteResult()
        }
    }
    LaunchedEffect(deleting?.error) {
        deleting?.error?.let {
            snackbar.showSnackbar(it)
            onClearDeleteResult()
        }
    }
    // 保存成功：关掉表单并提示。失败则留在表单里，让用户能改了重试
    LaunchedEffect(editing?.saved) {
        if (editing?.saved != null) {
            snackbar.showSnackbar("已保存")
            onClearEditResult()
        }
    }
    LaunchedEffect(editing?.error) {
        editing?.error?.let { snackbar.showSnackbar(it) }
    }
    // 子页面必须接管返回键，否则按返回会直接退出整个仓库详情（规范附录 H.3）
    BackHandler(enabled = true) { onBack() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            repoFullName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            release.tagName.ifBlank { release.displayName },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    // 编辑放在删除左边：危险操作放最外侧，避免误触
                    TextButton(
                        onClick = onBeginEdit,
                        enabled = deleting?.running != true,
                    ) {
                        Text("编辑", style = MaterialTheme.typography.labelLarge)
                    }
                    // 这里管理的是"当前这个发行版"，所以提供的是删除。
                    // 用文字+错误色而不是图标：删除不可撤销，
                    // 不该做得像一个随手可点的图标按钮。
                    TextButton(
                        onClick = { confirmDelete = true },
                        enabled = deleting?.running != true,
                    ) {
                        Icon(
                            Icons.Default.Delete, null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            if (deleting?.running == true) "删除中…" else "删除",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
        ) {
            item {
                Text(
                    release.displayName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(8.dp))
                if (isLatest) {
                    Box(
                        Modifier
                            .background(
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                RoundedCornerShape(4.dp),
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            "最新发行版",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }

                // 发布人 + 时间
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            release.author?.login?.take(1)?.uppercase() ?: "?",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        buildString {
                            append(release.author?.login ?: "未知作者")
                            append(" 发布了此")
                            val abs = TimeFormat.absoluteWithTime(release.publishedAt)
                                ?: release.publishedAt?.take(10)
                            if (abs != null) {
                                append(" ")
                                append(abs)
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // 预发布标记：官方把它和正式版并列展示会误导
                if (release.prerelease) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "预发布版本，不建议用于生产",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Spacer(Modifier.height(16.dp))
            }

            // ---- 说明正文 ----
            val body = release.body?.trim().orEmpty()
            if (body.isNotBlank()) {
                item {
                    MarkdownView(
                        markdown = body.take(MAX_RELEASE_BODY_CHARS),
                        onLink = { url -> onOpenUrl(url) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (body.length > MAX_RELEASE_BODY_CHARS) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "说明过长已截断，完整内容请用浏览器查看",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Spacer(Modifier.height(16.dp))
                }
            } else {
                item {
                    Text(
                        "这个版本没有填写发布说明",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Spacer(Modifier.height(16.dp))
                }
            }

            // ---- 资产 ----
            item {
                Text(
                    "资产",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }

            if (release.assets.isEmpty()) {
                item {
                    Text(
                        "这个版本没有上传附件",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(release.assets, key = { it.id }) { asset ->
                    AssetItem(asset, onOpenUrl)
                }
            }

            // ---- 源码包 ----
            item {
                Spacer(Modifier.height(16.dp))
                Text(
                    "源码",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            items(
                com.gitmanager.github.SourceArchive.forRepo(
                    repoFullName,
                    // tag 优先：源码包要和这个 release 对得上
                    if (release.tagName.isNotBlank()) "tags/${release.tagName}"
                    else "heads/main",
                )
            ) { src ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpenUrl(src.url) }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        src.label,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
    // 用局部非空变量渲染：这样即使 editing 意外变 null 也只是不显示，
    // 绝不会拿一个新建的空草稿去渲染一个"看起来能操作"的表单
    val editState = editing
    if (showEdit && editState != null) {
        val st = editState
        val draft = st.draft
        val saving = st.saving

        AlertDialog(
            onDismissRequest = { if (!saving) onCancelEdit() },
            title = { Text("编辑发行版") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // tag 只读：PATCH 接口不接受 tag_name
                    OutlinedTextField(
                        value = release.tagName,
                        onValueChange = {},
                        label = { Text("标签") },
                        readOnly = true,
                        enabled = false,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        supportingText = {
                            Text(
                                "标签不可修改。要换标签只能删掉这个发行版重建（会丢附件）",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                    OutlinedTextField(
                        value = draft.title,
                        onValueChange = onEditTitle,
                        label = { Text("标题（可选）") },
                        singleLine = true,
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = draft.body,
                        onValueChange = onEditBody,
                        label = { Text("更新说明（可选）") },
                        minLines = 4,
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                        // 这里必须说明白：用户在框里按回车看到的是新的一行，
                        // 但 Markdown 会把单个换行当"软换行"渲染成空格。
                        // 保存时会自动补成硬换行（见 ReleaseBodyText），
                        // 所以不必让用户自己加两个空格。
                        supportingText = {
                            Text(
                                "支持 Markdown。回车换行会自动保留；空一行表示分段",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(draft.draft, onEditDraftFlag, enabled = !saving)
                        Text("存为草稿", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.width(12.dp))
                        Checkbox(draft.prerelease, onEditPrerelease, enabled = !saving)
                        Text("预发布", style = MaterialTheme.typography.bodySmall)
                    }

                    Spacer(Modifier.height(2.dp))
                    Divider()
                    Spacer(Modifier.height(2.dp))

                    // ---------------- 附件（全部走草稿） ----------------
                    Text("附件", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "增删改名都在点「保存」后才生效，取消则不作任何改动",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (draft.assets.isEmpty()) {
                        Text(
                            "还没有附件",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    draft.assets.forEachIndexed { index, item ->
                        when (item) {
                            is DraftAsset.Existing -> {
                                val removed = item.deleted
                                if (st.renamingAssetId == item.asset.id) {
                                    var newName by remember(item.asset.id) {
                                        mutableStateOf(item.displayName)
                                    }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        OutlinedTextField(
                                            value = newName,
                                            onValueChange = { newName = it },
                                            label = { Text("新文件名") },
                                            singleLine = true,
                                            isError = onCheckNameConflict(
                                                newName, item.asset.id
                                            ),
                                            supportingText = {
                                                if (onCheckNameConflict(newName, item.asset.id)) {
                                                    Text("已有同名附件")
                                                }
                                            },
                                            enabled = !saving,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(
                                            onClick = {
                                                onEditAssetName(item.asset.id, newName)
                                                onCancelRenameAsset()
                                            },
                                            enabled = !saving && newName.isNotBlank() &&
                                                !onCheckNameConflict(newName, item.asset.id),
                                        ) { Text("确定") }
                                        TextButton(onClick = onCancelRenameAsset) { Text("取消") }
                                    }
                                } else {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                item.displayName,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                textDecoration = if (removed) {
                                                    androidx.compose.ui.text.style
                                                        .TextDecoration.LineThrough
                                                } else {
                                                    androidx.compose.ui.text.style
                                                        .TextDecoration.None
                                                },
                                            )
                                            Row {
                                                Text(
                                                    item.asset.sizeText,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme
                                                        .onSurfaceVariant,
                                                )
                                                if (item.renamedTo != null && !removed) {
                                                    Text(
                                                        " · 待改名",
                                                        style = MaterialTheme.typography
                                                            .labelSmall,
                                                        color = MaterialTheme.colorScheme.primary,
                                                    )
                                                }
                                                if (removed) {
                                                    Text(
                                                        " · 待删除",
                                                        style = MaterialTheme.typography
                                                            .labelSmall,
                                                        color = MaterialTheme.colorScheme.error,
                                                    )
                                                }
                                            }
                                        }
                                        if (removed) {
                                            TextButton(
                                                onClick = { onUndoAssetDeleted(item.asset.id) },
                                                enabled = !saving,
                                            ) {
                                                Text(
                                                    "撤销",
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            }
                                        } else {
                                            TextButton(
                                                onClick = { onStartRenameAsset(item.asset.id) },
                                                enabled = !saving,
                                            ) {
                                                Text(
                                                    "改名",
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            }
                                            TextButton(
                                                onClick = { onMarkAssetDeleted(item.asset.id) },
                                                enabled = !saving,
                                            ) {
                                                Text(
                                                    "删除",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            is DraftAsset.New -> {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            item.name,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            humanSize(item.file.length()) + " · 待上传",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            onRemovePendingAsset(
                                                draft.assets.filterIsInstance<DraftAsset.New>()
                                                    .indexOf(item)
                                            )
                                        },
                                        enabled = !saving,
                                    ) {
                                        Text(
                                            "移除",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val picker = rememberLauncherForActivityResult(
                        ActivityResultContracts.OpenMultipleDocuments()
                    ) { uris ->
                        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
                        val dir = java.io.File(context.cacheDir, "release-assets")
                            .apply { mkdirs() }
                        uris.forEach { uri ->
                            runCatching { context.displayName(uri) }.getOrNull()?.let { name ->
                                val target = java.io.File(dir, name)
                                runCatching {
                                    context.contentResolver.openInputStream(uri)?.use { input ->
                                        target.outputStream().use { out -> input.copyTo(out) }
                                    } ?: return@runCatching
                                    onAddAssetFile(target, name)
                                }
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { picker.launch(arrayOf("*/*")) },
                        enabled = !saving,
                    ) { Text("添加附件") }

                    if (st.progress != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(st.progress, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    st.error?.let { err ->
                        Text(
                            err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onSaveEdit,
                    enabled = !saving && draft.isDirty,
                ) {
                    Text(if (saving) "保存中…" else "保存")
                }
            },
            dismissButton = {
                TextButton(onClick = onCancelEdit, enabled = !saving) { Text("取消") }
            },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除这个发行版？") },
            text = {
                Column {
                    Text(
                        release.displayName,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "会删掉这个版本的说明和全部附件，其他人将无法在 Release 页面" +
                            "看到或下载它。\n\n" +
                            "注意：只删发行版本身，对应的标签（${release.tagName}）" +
                            "和提交历史都会保留。要连标签一起删，请到标签页操作。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        if (hasSafetyPassword) askPassword = true else onDeleteRelease()
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }

    if (askPassword) {
        SafetyPasswordDialog(
            title = "输入安全密码",
            message = "删除发行版 ${release.displayName} 会移除它的说明和全部附件，此操作需要安全密码。",
            verify = verifySafetyPassword,
            onVerified = {
                askPassword = false
                onDeleteRelease()
            },
            onDismiss = { askPassword = false },
        )
    }

}

@Composable
private fun AssetItem(asset: ReleaseAsset, onOpenUrl: (String) -> Unit) {
    val url = asset.downloadUrl
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (url != null) Modifier.clickable { onOpenUrl(url) } else Modifier)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .background(
                    MaterialTheme.colorScheme.primaryContainer,
                    RoundedCornerShape(4.dp),
                )
                .padding(horizontal = 5.dp, vertical = 2.dp),
        ) {
            Text(
                asset.kind.label(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontWeight = FontWeight.Medium,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                asset.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                asset.sizeText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 说明正文上限：超长说明会让首屏渲染明显卡顿。*/
private const val MAX_RELEASE_BODY_CHARS = 30_000
