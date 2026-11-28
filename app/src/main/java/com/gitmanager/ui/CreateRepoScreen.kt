package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gitmanager.github.GitignoreTemplate
import com.gitmanager.github.LicenseTemplate

/**
 * 创建仓库向导。
 *
 * 交互按"两步 + 独立选择器"组织：
 *  - 第 1 步只问名称和描述（一屏能看完，不用滚动）
 *  - 第 2 步放开关类选项
 *  - 许可证/.gitignore 各自进独立的全屏选择器，不在第 2 步里展开长列表
 *
 * 这样做的原因：手机上把十几个许可证平铺在配置页里，用户要滚很久
 * 才能看到"创建"按钮，而且很容易误触。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateRepoScreen(
    state: CreateRepoState,
    ownerLogin: String?,
    onClose: () -> Unit,
    onBasicsChange: (String, String) -> Unit,
    onNext: () -> Unit,
    onBackStep: () -> Unit,
    onConfigChange: (
        private: Boolean?,
        addReadme: Boolean?,
        gitignore: GitignoreTemplate?,
        license: LicenseTemplate?,
        clearLicense: Boolean,
    ) -> Unit,
    onSubmit: () -> Unit,
    onRetryAfterLogin: () -> Unit,
) {
    // 覆盖层选择器：许可证 / .gitignore 各自一个
    var showLicense by remember { mutableStateOf(false) }
    var showGitignore by remember { mutableStateOf(false) }

    // 返回键逐层回退：选择器 → 第2步 → 第1步 → 关闭
    BackHandler(enabled = true) {
        when {
            showLicense -> showLicense = false
            showGitignore -> showGitignore = false
            state is CreateRepoState.Config -> onBackStep()
            state is CreateRepoState.Creating -> Unit // 提交中不让退
            else -> onClose()
        }
    }

    when (val s = state) {
        CreateRepoState.Idle -> Unit

        is CreateRepoState.Basics -> BasicsStep(
            state = s,
            ownerLogin = ownerLogin,
            onChange = onBasicsChange,
            onNext = onNext,
            onClose = onClose,
        )

        is CreateRepoState.Config -> ConfigStep(
            state = s,
            onBack = onBackStep,
            onSubmit = onSubmit,
            onTogglePrivate = { onConfigChange(it, null, null, null, false) },
            onToggleReadme = { onConfigChange(null, it, null, null, false) },
            onPickGitignore = { showGitignore = true },
            onPickLicense = { showLicense = true },
            onClearLicense = { onConfigChange(null, null, null, null, true) },
        )

        is CreateRepoState.Creating -> CreatingOverlay(s.config)

        is CreateRepoState.Done -> DoneDialog(s, onClose)

        is CreateRepoState.Failed -> FailedDialog(
            state = s,
            onDismiss = onSubmit,
            onNeedsLogin = onRetryAfterLogin,
        )
    }

    if (showLicense) {
        LicensePicker(
            selected = (state as? CreateRepoState.Config)?.license,
            onPick = { lic ->
                showLicense = false
                onConfigChange(null, null, null, lic, false)
            },
            onDismiss = { showLicense = false },
        )
    }

    if (showGitignore) {
        GitignorePicker(
            selected = (state as? CreateRepoState.Config)?.gitignore ?: GitignoreTemplate.None,
            onPick = { gi ->
                showGitignore = false
                onConfigChange(null, null, gi, null, false)
            },
            onDismiss = { showGitignore = false },
        )
    }
}

// ======================================================== 第 1 步：常规

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BasicsStep(
    state: CreateRepoState.Basics,
    ownerLogin: String?,
    onChange: (String, String) -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "关闭")
                    }
                },
                title = {
                    Column {
                        Text(
                            "新建存储库",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("常规", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    }
                },
                actions = {
                    TextButton(onClick = onNext) { Text("下一步", fontWeight = FontWeight.Medium) }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState()),
        ) {
            // 所有者：当前登录账号，不可改（单账号场景没有切换对象）
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("所有者", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Icon(
                    Icons.Default.Lock,
                    contentDescription = null,
                    Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    ownerLogin ?: "当前账号",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.width(6.dp))
                // 蓝色圆点呼应截图里的"当前选中"指示
                Box(
                    Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary, CircleShape)
                )
            }
            Divider()

            Spacer(Modifier.height(20.dp))

            // 仓库名称
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("仓库名称", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = state.name,
                    onValueChange = { raw ->
                        // 直接过滤掉非法字符，而不是让用户打完再报错：
                        // 名称规则只允许 ASCII 字母数字和 . _ -，
                        // 在输入层拦掉能省掉"打完发现不行再回头改"的一轮
                        val cleaned = raw.filter { it.isAsciiRepoNameChar() }.take(100)
                        onChange(cleaned, state.description)
                    },
                    placeholder = { Text("输入仓库名称") },
                    singleLine = true,
                    isError = state.error != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    state.error ?: "只能使用字母、数字以及 . _ -",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (state.error != null) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "${state.name.length}/100 个字符",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(20.dp))
            Divider()
            Spacer(Modifier.height(20.dp))

            // 描述
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("描述(可选)", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = state.description,
                    onValueChange = { if (it.length <= 350) onChange(state.name, it) },
                    placeholder = { Text("输入说明") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "${state.description.length}/350 个字符",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 仓库名称允许的字符：ASCII 字母、ASCII 数字、. _ -
 *
 * 与 CreateRepoRequest.validate() 用的是同一套规则。
 * 这里做输入过滤、那边做提交校验，两层都要有：
 * 输入过滤保证界面里没有非法字符，提交校验保证 API 调用前拦住
 * （比如通过代码路径绕过界面时）。
 */
private fun Char.isAsciiRepoNameChar(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' ||
        this == '.' || this == '_' || this == '-'

// ======================================================== 第 2 步：配置

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigStep(
    state: CreateRepoState.Config,
    onBack: () -> Unit,
    onSubmit: () -> Unit,
    onTogglePrivate: (Boolean) -> Unit,
    onToggleReadme: (Boolean) -> Unit,
    onPickGitignore: () -> Unit,
    onPickLicense: () -> Unit,
    onClearLicense: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "上一步")
                    }
                },
                title = {
                    Column {
                        Text(
                            "新建存储库",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("配置", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    }
                },
                actions = {
                    TextButton(onClick = onSubmit) {
                        Text("创建", fontWeight = FontWeight.Medium)
                    }
                },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            // 可见性说明
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "可见性: ${if (state.private) "专用" else "公共"}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            Modifier.size(6.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape)
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (state.private) {
                            "选择可查看和提交此仓库的人员。"
                        } else {
                            "Internet 上的任何人都可查看此仓库。请选择可进行提交的人员。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                ToggleRow(
                    title = "专用仓库",
                    subtitle = null,
                    checked = state.private,
                    onCheckedChange = onTogglePrivate,
                )
            }

            item { Divider(Modifier.padding(vertical = 4.dp)) }

            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(6.dp)
                            .background(MaterialTheme.colorScheme.tertiary, CircleShape)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("从模板开始", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    // 模板功能需要读取用户已有仓库当模板，本期不做
                    Text(
                        "暂不支持",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                        .size(width = 6.dp, height = 6.dp)
                )
                Spacer(Modifier.height(10.dp))
            }

            item {
                ToggleRow(
                    title = "添加自述文件",
                    subtitle = "可用于更长的描述。",
                    checked = state.addReadme,
                    onCheckedChange = onToggleReadme,
                )
            }

            item {
                SelectRow(
                    title = "添加 .gitignore",
                    subtitle = "告诉 Git 哪些文件不需要跟踪。",
                    value = state.gitignore.takeIf { it != GitignoreTemplate.None }?.displayName,
                    onClick = onPickGitignore,
                )
            }

            item {
                SelectRow(
                    title = "添加许可证",
                    subtitle = "说明其他人如何使用你的代码。",
                    value = state.license?.displayName,
                    onClick = onPickLicense,
                    onClear = if (state.license != null) onClearLicense else null,
                )
            }

            if (state.error != null) {
                item {
                    Text(
                        state.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let {
                Spacer(Modifier.height(2.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SelectRow(
    title: String,
    subtitle: String,
    value: String?,
    onClick: () -> Unit,
    onClear: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(2.dp))
            Text(
                if (value != null) value else subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (value != null) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        if (onClear != null) {
            TextButton(onClick = onClear) { Text("移除", style = MaterialTheme.typography.labelMedium) }
        } else {
            Text(
                if (value != null) "更换" else "选择",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

// ======================================================== 许可证选择器

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LicensePicker(
    selected: LicenseTemplate?,
    onPick: (LicenseTemplate) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }

    val filtered = remember(query) {
        if (query.isBlank()) LicenseTemplate.entries
        else LicenseTemplate.entries.filter {
            it.displayName.contains(query, ignoreCase = true) ||
                it.key.contains(query, ignoreCase = true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "关闭")
                    }
                },
                title = { Text("选择许可证", fontWeight = FontWeight.Bold) },
                actions = {
                    // 只有已选中时"保存"才可用；未选中时它无事可做
                    TextButton(
                        onClick = { selected?.let(onPick) },
                        enabled = selected != null,
                    ) { Text("保存") }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索许可证") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            )

            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "没有匹配的许可证",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(filtered, key = { it.key }) { lic ->
                        val isSel = selected == lic
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(lic) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    lic.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isSel) FontWeight.SemiBold
                                    else FontWeight.Normal,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    lic.key,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (isSel) {
                                Box(
                                    Modifier.size(8.dp)
                                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                                )
                            }
                        }
                        Divider(Modifier.padding(horizontal = 16.dp))
                    }
                }
            }
        }
    }
}

// ===================================================== .gitignore 选择器

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GitignorePicker(
    selected: GitignoreTemplate,
    onPick: (GitignoreTemplate) -> Unit,
    onDismiss: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "关闭")
                    }
                },
                title = { Text("选择 .gitignore 模板", fontWeight = FontWeight.Bold) },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            items(GitignoreTemplate.entries, key = { it.key.ifBlank { "none" } }) { gi ->
                val isSel = selected == gi
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(gi) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        gi.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.weight(1f),
                    )
                    if (isSel) {
                        Box(
                            Modifier.size(8.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape)
                        )
                    }
                }
                Divider(Modifier.padding(horizontal = 16.dp))
            }
        }
    }
}

// ======================================================== 提交中 / 结果

@Composable
private fun CreatingOverlay(config: CreateRepoState.Config) {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)),
        contentAlignment = Alignment.Center,
    ) {
        Surface(shape = MaterialTheme.shapes.medium) {
            Column(
                Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                Spacer(Modifier.height(12.dp))
                Text("正在创建 ${config.basics.name}…", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun DoneDialog(state: CreateRepoState.Done, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("仓库已创建") },
        text = {
            Column {
                Text(state.repo.fullName, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "已出现在列表中。若想在本机克隆，可在本地仓库页添加此地址：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                state.repo.cloneUrl?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("好") } },
    )
}

@Composable
private fun FailedDialog(
    state: CreateRepoState.Failed,
    onDismiss: () -> Unit,
    onNeedsLogin: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("创建失败") },
        text = {
            Column {
                Text(state.message)
                Spacer(Modifier.height(8.dp))
                Text(
                    if (state.needsRelogin) {
                        "这个问题需要重新登录授权。已填内容会保留。"
                    } else {
                        "可以修改后重试，已填内容不会丢失。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = if (state.needsRelogin) onNeedsLogin else onDismiss) {
                Text(if (state.needsRelogin) "重新登录" else "重试")
            }
        },
        dismissButton = {
            TextButton(onClick = { /* 留在配置页，交由外层返回键关闭 */ }) { Text("返回修改") }
        },
    )
}
