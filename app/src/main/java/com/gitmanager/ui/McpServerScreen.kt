package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.gitmanager.data.SettingsStore
import com.gitmanager.mcp.McpAddresses
import com.gitmanager.mcp.McpClientConfig
import com.gitmanager.mcp.McpState
import com.gitmanager.mcp.Tool
import com.gitmanager.mcp.ToolGroups
import kotlinx.coroutines.launch

/**
 * 「MCP 服务」二级页。
 *
 * # 页面在做什么
 *
 *  - 总开关：真的启停 App 内的 HTTP 服务（不是只存偏好）
 *  - 地址 / 令牌 / 端口：给 MCP 客户端配置用
 *  - 工具按分组列出（GitHub 只读 + 本地仓库只读/写），每个单独开关
 *    （停用的工具不会出现在 tools/list 里）
 *
 * # 关于"停用工具"的语义
 *
 * 停用 = 这个工具**对客户端不可见**（tools/list 里没有它），
 * 调用它也会得到「不存在的工具」。不是"调用了返回空"。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpServerScreen(
    state: McpState,
    enabled: Boolean,
    port: Int,
    token: String,
    /** 是否要求客户端带访问令牌（可关，关掉后端口不设防） */
    requireToken: Boolean,
    onToggleRequireToken: (Boolean) -> Unit,
    disabledTools: Set<String>,
    tools: List<Tool>,
    hasNotificationPermission: Boolean,
    hasOverlayPermission: Boolean,
    onToggleServer: (Boolean) -> Unit,
    onPortChange: (Int) -> Unit,
    onResetToken: () -> Unit,
    onToolToggle: (String, Boolean) -> Unit,
    onOpenPermissions: () -> Unit,
    /** 是否已允许写操作（仅本次会话有效） */
    writeEnabled: Boolean,
    /** 是否设置过安全密码 —— 有密码时开启写操作要先验 */
    hasSafetyPassword: Boolean,
    /** 校验安全密码；未设置密码时实现应返回 true */
    verifySafetyPassword: (String) -> Boolean,
    onToggleWrite: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(enabled = true, onBack = onBack)

    val clipboard = LocalClipboardManager.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var editPort by remember { mutableStateOf(false) }
    var confirmResetToken by remember { mutableStateOf(false) }
    // 用户点了"打开写操作"，正在等密码验证
    var pendingWriteUnlock by remember { mutableStateOf(false) }

    fun copy(text: String, label: String) {
        clipboard.setText(AnnotatedString(text))
        scope.launch { snackbar.showSnackbar("已复制$label") }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("MCP 服务", fontWeight = FontWeight.SemiBold) },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            // ---------------- 总开关 + 运行状态 ----------------
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("MCP 服务", style = MaterialTheme.typography.bodyLarge)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                mcpStateText(state, enabled),
                                style = MaterialTheme.typography.labelSmall,
                                color = when (state) {
                                    is McpState.Running -> MaterialTheme.colorScheme.primary
                                    is McpState.Failed -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        if (state is McpState.Starting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Switch(
                                checked = enabled,
                                onCheckedChange = onToggleServer,
                            )
                        }
                    }

                    if (state is McpState.Failed) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            state.message,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            // ---------------- 地址 + 客户端配置 ----------------
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text("服务地址", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (state is McpState.Running) {
                            "客户端里填下面任意一个地址（第一个只在本机可用）"
                        } else {
                            "服务未启动时这些地址不可访问"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    val urls = remember(state, port) {
                        (state as? McpState.Running)?.urls ?: McpAddresses.urls(port)
                    }
                    urls.forEachIndexed { i, url ->
                        if (i > 0) Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                url,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { copy(url, "地址") }) { Text("复制") }
                        }
                    }

                    // ---- 客户端配置：代码直接摊开在页面上，配一个复制按钮 ----
                    //
                    // 以前是每个地址配一个"复制客户端配置"，两地址两按钮，
                    // 点哪个都行但用户得先想"我要复制哪个"。现在代码就摆在
                    // 两个地址下面，看清楚了再点唯一那个按钮。
                    Spacer(Modifier.height(12.dp))
                    Text("客户端配置", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "整段复制，粘进客户端配置里的 mcpServers 即可。" +
                            "地址用的是上面第一个；要从电脑连就把 url 换成第二个。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))

                    val configText = remember(urls, token, requireToken) {
                        McpClientConfig.json(
                            url = urls.first(),
                            // 令牌关掉时配置里就不该出现 Authorization 头
                            token = if (requireToken) token else null,
                        )
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(10.dp),
                            ),
                    ) {
                        Text(
                            configText,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            softWrap = false,
                            modifier = Modifier
                                .padding(12.dp)
                                .horizontalScroll(rememberScrollState()),
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { copy(configText, "客户端配置") }) {
                            Text("复制客户端配置")
                        }
                    }
                }
            }

            // ---------------- 令牌 ----------------
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("访问令牌", style = MaterialTheme.typography.bodyLarge)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                if (requireToken) "要求客户端带 Authorization: Bearer <令牌>"
                                else "已关闭：不需要令牌",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (requireToken) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = requireToken, onCheckedChange = onToggleRequireToken)
                    }

                    if (requireToken) {
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                token,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { copy(token, "令牌") }) { Text("复制") }
                        }
                        Spacer(Modifier.height(2.dp))
                        Row {
                            TextButton(onClick = { confirmResetToken = true }) {
                                Text("重置令牌", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "本机任意 App 都能连这个端口，请不要外传。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "关闭后不校验令牌：同机的其他 App、以及同一 Wi-Fi 下的设备，" +
                                "只要能连到 $port 端口就能调用这里的工具（读 GitHub、操作本地仓库）。" +
                                "只在客户端不支持自定义请求头等确实需要的情况下关闭。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            // ---------------- 端口 ----------------
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("端口", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "当前 $port（改动会重启服务）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { editPort = true }) { Text("修改") }
                }
            }

            // ---------------- 保活权限提示 ----------------
            if (enabled && (!hasNotificationPermission || !hasOverlayPermission)) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Text(
                            "后台保活缺权限",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(4.dp))
                        val missing = buildList {
                            if (!hasNotificationPermission) add("通知")
                            if (!hasOverlayPermission) add("悬浮窗")
                        }.joinToString("、")
                        Text(
                            "缺少：$missing。没有这些，App 退到后台后会被系统较快地回收，MCP 服务随之中断。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = onOpenPermissions) { Text("去「权限获取」") }
                        }
                    }
                }
            }

            // ---------------- 写操作闸门 ----------------
            //
            // 这一层是"是否允许 AI 改动我的仓库"的总闸。
            // 有安全密码时必须先验 —— 能开启写操作，就等于能建 issue、改仓库可见性，
            // 重要程度和「危险操作验证」是同一级。
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("允许写操作", style = MaterialTheme.typography.bodyLarge)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                if (writeEnabled) "已允许（仅本次）" else "关闭：AI 只能看，不能改仓库",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (writeEnabled) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = writeEnabled,
                            onCheckedChange = { want ->
                                when {
                                    // 关闭不需要验证：收回权限总是安全的
                                    !want -> onToggleWrite(false)
                                    // 没设安全密码 = 没有东西可验，直接开
                                    !hasSafetyPassword -> {
                                        onToggleWrite(true)
                                        scope.launch { snackbar.showSnackbar("已允许写操作（仅本次）") }
                                    }
                                    else -> pendingWriteUnlock = true
                                }
                            },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "开启后 AI 可以：建远端仓库、clone、改文件、暂存提交、切分支、push、发版传附件。\n" +
                            "仅本次有效：关掉服务或重启 App 后自动失效。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // ---------------- 工具分组 ----------------
            if (tools.isNotEmpty()) {
                Text(
                    "工具（可单独停用；停用后客户端看不到该工具）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }

            val byName = remember(tools) { tools.associateBy { it.name } }
            // 写工具在闸门关闭时整组不显示（它此刻也确实没注册进服务）
            val groups = if (writeEnabled) {
                ToolGroups.READ_SPECS + ToolGroups.WRITE_SPECS
            } else {
                ToolGroups.READ_SPECS
            }
            groups.forEach { spec ->
                val groupTools = spec.toolNames.mapNotNull { byName[it] }
                if (groupTools.isEmpty()) return@forEach

                Card(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(
                            spec.title,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                        groupTools.forEach { tool ->
                            ToolRow(
                                tool = tool,
                                enabled = tool.name !in disabledTools,
                                onToggle = { onToolToggle(tool.name, it) },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
        }
    }

    // ---------------- 写操作密码验证 ----------------
    if (pendingWriteUnlock) {
        SafetyPasswordDialog(
            title = "验证安全密码",
            message = "「允许写操作」会放开这些会改动仓库的操作：" +
                "建远端仓库、clone、改文件、暂存提交、切分支、push、发版传附件。" +
                "开启后仅本次会话有效。",
            verify = verifySafetyPassword,
            onVerified = {
                pendingWriteUnlock = false
                onToggleWrite(true)
                scope.launch { snackbar.showSnackbar("已允许写操作（仅本次）") }
            },
            onDismiss = { pendingWriteUnlock = false },
        )
    }

    // ---------------- 改端口弹窗 ----------------
    if (editPort) {
        PortDialog(
            current = port,
            onDismiss = { editPort = false },
            onConfirm = { newPort ->
                editPort = false
                onPortChange(newPort)
                scope.launch { snackbar.showSnackbar("端口已改为 $newPort，服务已重启") }
            },
        )
    }

    // ---------------- 重置令牌确认 ----------------
    if (confirmResetToken) {
        AlertDialog(
            onDismissRequest = { confirmResetToken = false },
            title = { Text("重置令牌") },
            text = {
                Text("重置后旧令牌立刻失效，已配置好的客户端需要重新填写新令牌。")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmResetToken = false
                    onResetToken()
                    scope.launch { snackbar.showSnackbar("令牌已重置") }
                }) { Text("重置", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetToken = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ToolRow(tool: Tool, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                tool.name,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                ToolGroups.oneLine(tool.description),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = enabled, onCheckedChange = onToggle)
    }
}

internal fun mcpStateText(state: McpState, enabled: Boolean): String = when (state) {
    is McpState.Running -> "运行中 · 端口 ${state.port}"
    is McpState.Starting -> "正在启动…"
    is McpState.Failed -> "启动失败"
    is McpState.Stopped -> if (enabled) "已开启，但服务未运行" else "未开启"
}

@Composable
private fun PortDialog(current: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var text by remember(current) { mutableStateOf(current.toString()) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("修改端口") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it.filter { ch -> ch.isDigit() }.take(5)
                        error = null
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = error != null,
                    label = { Text("端口（1024–65535）") },
                )
                if (error != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val p = text.toIntOrNull()
                when {
                    p == null ->
                        error = "请输入数字"
                    p < SettingsStore.MIN_MCP_PORT || p > SettingsStore.MAX_MCP_PORT ->
                        error = "端口范围是 ${SettingsStore.MIN_MCP_PORT}–${SettingsStore.MAX_MCP_PORT}"
                    else -> onConfirm(p)
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
