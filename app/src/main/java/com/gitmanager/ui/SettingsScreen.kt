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
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gitmanager.theme.AccentOption
import com.gitmanager.theme.Contrast

/**
 * 设置页。
 *
 * 目前只有「外观」一项，但结构按"分组列表"来搭：
 * 后续加「网络」「存储」等分组时直接往列表里加，不用重排版式。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onAppearance: () -> Unit,
    accent: AccentOption,
    autoRefreshRemote: Boolean,
    onAutoRefreshRemoteChange: (Boolean) -> Unit,
    hasSafetyPassword: Boolean,
    onSafetyPassword: () -> Unit,
    onOpenUrl: (String) -> Unit,
    /** 当前安装的版本名，如 "0.13.0"，直接展示给用户 */
    currentVersion: String,
    /** 检查更新的当前状态 */
    updateState: UpdateUiState,
    /** 点「检查更新」*/
    onCheckUpdate: () -> Unit,
    /** 用户看完结果后关闭 */
    onDismissUpdateResult: () -> Unit,
) {
    BackHandler(enabled = true, onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("设置", fontWeight = FontWeight.SemiBold) },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().clickable(onClick = onAppearance)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 用当前主题色圆点代替"调色板"图标：
                    // material-icons-core 里没有 Palette，为它引入
                    // extended（几十 MB）不划算；何况圆点本身就表达了"外观"
                    Box(
                        Modifier.size(20.dp).background(accent.color, CircleShape)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("外观", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "主题色：${accent.label}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.Default.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("操作后自动刷新", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "远端仓库改名、改可见性、删除后自动重新拉取列表，不用手动点刷新",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    // Switch 自己带最小触控区，整行不再加 clickable：
                    // 否则点文字和点开关会各触发一次，状态翻两下等于没变
                    Switch(
                        checked = autoRefreshRemote,
                        onCheckedChange = onAutoRefreshRemoteChange,
                    )
                }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().clickable(onClick = onSafetyPassword)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("安全密码", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (hasSafetyPassword) {
                                "已设置 · 删除仓库、强制推送等高危操作需输入"
                            } else {
                                "未设置 · 高危操作当前无需额外验证"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasSafetyPassword) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Icon(
                        Icons.Default.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 「关于」分组。开源地址放在这里而不是「我的」页：
            // 它属于"关于这个应用"的信息，和设置是同一层级的事。
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = updateState !is UpdateUiState.Checking) {
                            onCheckUpdate()
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("检查版本更新", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            // 检查中要给出即时反馈，否则用户会连点
                            if (updateState is UpdateUiState.Checking) {
                                "正在检查…"
                            } else {
                                "当前版本 $currentVersion"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (updateState is UpdateUiState.Checking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }

                Divider()

                Row(
                    Modifier.fillMaxWidth().clickable { onOpenUrl(OPEN_SOURCE_URL) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("开源地址", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            OPEN_SOURCE_URL,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.Default.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * 项目仓库的 owner / name。
 *
 * 检查更新要知道去哪儿查 release，开源地址是同一个仓库 ——
 * 拆成两个字符串很容易改一处忘一处（改了地址但更新还查旧仓库），
 * 所以地址从这两个值拼出来，只有唯一来源。
 */
const val UPDATE_REPO_OWNER = "cocolin000"
const val UPDATE_REPO_NAME = "GitManager"

/** 项目开源地址。用户反馈问题时常常要报这个地址。*/
const val OPEN_SOURCE_URL = "https://github.com/$UPDATE_REPO_OWNER/$UPDATE_REPO_NAME"

/**
 * 外观设置页。
 *
 * 主题色用圆形色块网格而不是列表：颜色是视觉属性，
 * 让用户看颜色比读文字标签快得多。
 *
 * 选中态用三重表达（外圈 + 勾 + 加粗文字），只靠颜色区分
 * 对色弱用户不可靠。勾的颜色按背景亮度自动选黑/白
 * （Contrast.inkFor），避免亮色块上白勾看不见。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceScreen(
    accent: AccentOption,
    onAccentChange: (AccentOption) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(enabled = true, onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("外观", fontWeight = FontWeight.SemiBold) },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        "主题色",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "会立即应用到整个界面，包括卡片、按钮和强调文字。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            items(AccentOption.entries.toList(), key = { it.key }) { option ->
                val selected = option == accent
                Row(
                    Modifier.fillMaxWidth().clickable { onAccentChange(option) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 外圈：选中时用主色描边，是"选中"的第一重表达
                    Box(
                        Modifier.size(40.dp)
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant,
                                CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(32.dp).background(option.color, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (selected) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = "已选",
                                    modifier = Modifier.size(18.dp),
                                    // 勾色按色块亮度自动选，亮色块上用黑勾
                                    tint = Contrast.inkFor(option.color),
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(16.dp))

                    Text(
                        option.label,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.weight(1f),
                    )

                    if (selected) {
                        Text(
                            "当前",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Divider(Modifier.padding(start = 72.dp))
            }

            item {
                Spacer(Modifier.height(12.dp))
                Text(
                    "主题色只影响强调色。成功/警告/错误等语义色保持不变，" +
                        "否则同一个绿色有时表示成功、有时只是装饰，会误导用户。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
