package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gitmanager.data.StoredAccount
import kotlinx.coroutines.launch

/**
 * 账号管理页。
 *
 * 三个动作的交互设计：
 *
 * - **切换**：点整行即切换。不需要二次确认 —— 切换是可逆的，
 *   而且用户点这一行时意图很明确。
 *
 * - **删除**：必须二次确认。删除会把 token 从本机抹掉，
 *   且无法通过 App 恢复（要重新走一遍授权），属于不可逆操作。
 *   特别是删"当前账号"会直接退出登录，用户容易误触。
 *
 * - **新增**：跳到登录页。这里不能内联一个登录表单 ——
 *   登录有设备码轮询、PAT 校验两套流程，内联等于把 LoginScreen 抄一遍。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountsScreen(
    accounts: List<StoredAccount>,
    currentLogin: String?,
    onBack: () -> Unit,
    onSwitch: (String) -> Unit,
    onRemove: (String) -> Unit,
    onAdd: () -> Unit,
    /** 吊销时是否一并作废服务器上的令牌 */
    revokeOnLogout: Boolean = true,
    onRevokeOnLogoutChange: (Boolean) -> Unit = {},
) {
    BackHandler(enabled = true) { onBack() }

    var confirmRemove by remember { mutableStateOf<StoredAccount?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("账号管理") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = onAdd) {
                        Icon(Icons.Default.Add, contentDescription = "添加账号")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (accounts.isEmpty()) {
                // 理论上进不来（没账号就是未登录态），但要能自洽
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "还没有保存任何账号",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(Modifier.weight(1f)) {
                    item {
                        SectionLabel("已登录账号（${accounts.size}）")
                    }
                    items(accounts, key = { it.login }) { acc ->
                        AccountRow(
                            account = acc,
                            isCurrent = acc.login == currentLogin,
                            onClick = {
                                if (acc.login != currentLogin) onSwitch(acc.login)
                            },
                            onDelete = { confirmRemove = acc },
                        )
                    }
                    item {
                        Spacer(Modifier.height(8.dp))
                        SectionLabel("说明")
                        Text(
                            "切换账号后，仓库列表会重新加载为所选账号的数据。" +
                                "删除账号只影响本机保存的凭据，不会注销 GitHub 上的授权。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }

                // 底部常驻的新增入口：列表很长时不用滚回顶部找 + 号
                Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(onClick = onAdd)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(
                        "添加账号",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }

    confirmRemove?.let { target ->
        val isCurrent = target.login == currentLogin
        ConfirmDeleteDialog(
            title = "删除 ${target.login}？",
            message = if (isCurrent) {
                "这是当前账号。删除后将退出登录" +
                    if (accounts.size > 1) "，并自动切换到下一个账号。" else "。"
            } else {
                "本机保存的登录凭据会被清除，下次使用需要重新授权。"
            },
            onConfirm = {
                confirmRemove = null
                onRemove(target.login)
            },
            onDismiss = { confirmRemove = null },
            // 这个选择必须出现在这里：用户就是在这一屏点删除的，
            // 放到别处等于没有
            extraContent = {
                Spacer(Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Checkbox(
                        checked = revokeOnLogout,
                        onCheckedChange = onRevokeOnLogoutChange,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            "同时吊销服务器上的令牌",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "吊销后该令牌立即失效、无法恢复。" +
                                "若它还被其他工具共用，那些工具也会失效。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
        )
    }
}
@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
    )
}

/**
 * 一行账号。
 *
 * 当前账号用「✓ + 文字"当前"」双重标示：只靠颜色对色盲用户不友好
 * （WCAG 1.4.1：不能只用颜色传达信息）。
 */
@Composable
private fun AccountRow(
    account: StoredAccount,
    isCurrent: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            // 整行 68dp：两行文字 + 内边距，且远超 48dp 最小触控区
            .heightIn(min = 68.dp)
            .clickable(enabled = !isCurrent, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountAvatar(name = account.login, avatarUrl = account.avatarUrl, size = 40.dp)

        Spacer(Modifier.width(14.dp))

        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    account.login,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isCurrent) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(
                        "当前",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                "${account.methodLabel()} · ${account.tokenHint()}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(onClick = onDelete) {
            Icon(
                Icons.Default.Delete,
                contentDescription = "删除 ${account.login}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
    Divider(
        modifier = Modifier.padding(start = 70.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}
