package com.gitmanager.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage

/**
 * 「我的」页。
 *
 * 当前只做信息展示与入口占位；账号管理/日志/设置三个入口的页面
 * 尚未实现，点击先给出明确反馈而不是静默无响应（规范 §7.6）。
 */
@Composable
fun MineScreen(
    account: AccountInfo,
    onAccountManage: () -> Unit,
    onCrashLogs: () -> Unit,
    onRuntimeLogs: () -> Unit,
    onSettings: () -> Unit,
    /** 崩溃条数，用于在入口上直接提示"有没有崩过"，省去用户点进去才发现。*/
    crashSubtitle: String? = null,
) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(24.dp))

        // ---- 账号头像 + 名称，同一排 ----
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AccountAvatar(
                name = account.login,
                avatarUrl = account.avatarUrl,
                size = 56.dp,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    account.login,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                account.subtitle?.let {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))

        // ---- 三个入口 ----
        // 用同一张卡片包住三项：同一层级的设置项必须是同一容器，
        // 分开成三张卡会让主次不分（规范 §3.1 不要为局部需求发明新样式）
        Card(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                MineEntry(
                    icon = Icons.Default.AccountCircle,
                    title = "账号管理",
                    onClick = onAccountManage,
                )
                EntryDivider()
                // 日志按用途分成两个独立入口（规范 D.1.1）：
                // 崩溃日志回答"为什么闪退"，运行日志回答"刚才发生了什么"。
                // 混成一个"日志"入口会让用户不知道该去哪找。
                MineEntry(
                    icon = Icons.Default.Info,
                    title = "崩溃日志",
                    subtitle = crashSubtitle,
                    onClick = onCrashLogs,
                )
                EntryDivider()
                MineEntry(
                    icon = Icons.Default.List,
                    title = "运行日志",
                    onClick = onRuntimeLogs,
                )
                EntryDivider()
                MineEntry(
                    icon = Icons.Default.Settings,
                    title = "设置",
                    onClick = onSettings,
                )
            }
        }
    }
}

/** 账号展示所需的最小信息，避免把整个 Repo/User 模型透传进 UI 层。*/
data class AccountInfo(
    val login: String,
    val avatarUrl: String? = null,
    val subtitle: String? = null,
)

@Composable
private fun EntryDivider() {
    Divider(
        modifier = Modifier.padding(start = 52.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}

@Composable
private fun MineEntry(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    subtitle: String? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            // 规范 §4.5：整行高度 56dp，满足 48dp 最小触控区
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            Icons.Default.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * 圆形头像。
 *
 * 三级降级：网络图 → 首字母 → 占位图标。
 * 头像拉取失败绝对不能显示空白或崩溃——它只是装饰信息。
 */
@Composable
fun AccountAvatar(
    name: String,
    avatarUrl: String?,
    size: androidx.compose.ui.unit.Dp = 40.dp,
) {
    val shape = CircleShape
    if (avatarUrl.isNullOrBlank()) {
        InitialAvatar(name, size, shape)
        return
    }

    SubcomposeAsyncImage(
        model = avatarUrl,
        contentDescription = "$name 的头像",
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(size).clip(shape),
        loading = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
            )
        },
        error = {
            InitialAvatar(name, size, shape)
        },
    )
}

@Composable
private fun InitialAvatar(
    name: String,
    size: androidx.compose.ui.unit.Dp,
    shape: androidx.compose.ui.graphics.Shape,
) {
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        val initial = name.trim().firstOrNull()?.uppercase() ?: "?"
        Text(
            initial,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            fontSize = (size.value * 0.42f).sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
