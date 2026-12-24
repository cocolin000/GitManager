package com.gitmanager.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.gitmanager.data.AppPermissions

/**
 * 「权限获取」页：集中列出 App 需要但**必须用户手动开**的三项权限。
 *
 * # 为什么单独一页
 *
 * 这三项权限都不是"点了就弹窗同意"的 —— 存储是跳系统设置页，
 * 悬浮窗也是跳系统设置页，通知在 Android 13 以下连弹窗都没有。
 * 它们散落在各处（本地仓库页自己会引导存储权限），用户很难知道自己
 * 还缺什么。集中一页能一眼看全，并直接跳过去。
 *
 * # 状态怎么刷新
 *
 * 用户是「跳出去→打开开关→按返回」回来的，页面会重新 resume。
 * 所以用 Lifecycle 的 ON_RESUME 事件重新读一遍状态，
 * 不要求用户再点"刷新"。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsScreen(onBack: () -> Unit) {
    BackHandler(enabled = true, onBack = onBack)

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasStorage by remember { mutableStateOf(AppPermissions.hasStorage(context)) }
    var hasNotification by remember { mutableStateOf(AppPermissions.hasNotification(context)) }
    var hasOverlay by remember { mutableStateOf(AppPermissions.hasOverlay(context)) }

    fun refresh() {
        hasStorage = AppPermissions.hasStorage(context)
        hasNotification = AppPermissions.hasNotification(context)
        hasOverlay = AppPermissions.hasOverlay(context)
    }

    // 从系统设置页返回时自动更新（否则用户结过授权还要手动点刷新）
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Android 13+ 通知权限可以走运行时弹窗
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refresh() }

    // Android 10 以下的存储权限同样可以弹窗
    val storageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("权限获取", fontWeight = FontWeight.SemiBold) },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                "以下权限都需要你自己去系统设置里打开（App 无法弹出确认框）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )

            PermissionCard(
                title = "存储（所有文件访问）",
                description = "本地仓库要用真实文件路径来跑 git，否则无法克隆仓库。",
                granted = hasStorage,
                actionLabel = "去授权",
                onGrant = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        // 这个权限无法弹窗，只能跳系统页
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:${context.packageName}"),
                                )
                            )
                        }.onFailure {
                            // 部分 ROM 没有这个页面，退回应用详情页
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:${context.packageName}"),
                                    )
                                )
                            }
                        }
                    } else {
                        storageLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                    }
                },
            )

            PermissionCard(
                title = "通知",
                description = "MCP 服务运行时需要一条常驻通知（前台服务）。没有它，App 退到后台很快会被系统回收。",
                granted = hasNotification,
                actionLabel = "去授权",
                onGrant = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        // 13 以下没有运行时权限，直接去通知设置页
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                }
                            )
                        }
                    }
                },
            )

            PermissionCard(
                title = "悬浮窗（显示在其他应用上层）",
                description = "MCP 服务运行时的小窗「GM」。有可见窗口的进程不容易被系统清掉。",
                granted = hasOverlay,
                actionLabel = "去授权",
                onGrant = {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}"),
                            )
                        )
                    }
                },
            )

            Spacer(Modifier.height(12.dp))
            Text(
                "提示：若系统设置页里已经是开启状态，回到本页会自动更新；" +
                    "个别机型切回来不刷新时，退出本页再进一次即可。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun PermissionCard(
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    onGrant: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        description,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                // 状态用文字而不是勾叉图标：material-icons-core 里没有
                // 合适的"未授权"图标，而文字更直白
                Text(
                    if (granted) "已授权" else "未授权",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (granted) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
            if (!granted) {
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = onGrant) { Text(actionLabel) }
                }
            }
        }
    }
}
