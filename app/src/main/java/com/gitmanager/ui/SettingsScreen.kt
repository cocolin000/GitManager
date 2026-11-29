package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gitmanager.data.DangerGuard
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
    /** 启动时自动检查更新 */
    autoCheckUpdate: Boolean,
    onAutoCheckUpdateChange: (Boolean) -> Unit,
    /** 高危操作验证强度 */
    dangerGuard: DangerGuard,
    onDangerGuardChange: (DangerGuard) -> Unit,
    /** API 额度查询状态 */
    rateLimit: RateLimitUi,
    /** 点「刷新额度」 */
    onRefreshRateLimit: () -> Unit,
    /** 当前账号的登录名（未登录时为空） */
    accountLogin: String? = null,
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
        // 必须可滚动：设置项已经有 6 组卡片，小屏（甚至 6 寸机横屏）
        // 一屏放不下。原来这里是普通 Column，超出的部分被直接裁掉
        // 且无法滚动 —— 表现就是"下面的选项根本点不到"。
        // 用 verticalScroll 而不是 LazyColumn：这里项数固定且很少（十来个），
        // 懒加载没有收益，反而要为每组加 key 才能稳定复用。
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            Card(
                shape = RoundedCornerShape(16.dp),
                // 纵向 8dp 与其余卡片一致：上下两张卡片各留 8，合计 16dp 的视觉间隙。
                // 原来是 padding(16.dp)（四边），与其他卡片叠加后间距不均，
                // 卡片少时看不出来，卡片一多就明显"有的粘、有的散"
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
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
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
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

            // ---------------- API 额度 ----------------
            // 放在安全密码下面、关于上面：它属于"运行时状态"，
            // 和外观、安全这类偏好是并列的第三类内容。
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("API 额度", style = MaterialTheme.typography.bodyLarge)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "点击刷新查看当前剩余次数",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (rateLimit is RateLimitUi.Loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            TextButton(onClick = onRefreshRateLimit) { Text("刷新") }
                        }
                    }

                    when (rateLimit) {
                        is RateLimitUi.Idle -> Unit
                        is RateLimitUi.Loading -> Unit
                        is RateLimitUi.Failed -> {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                rateLimit.message,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        is RateLimitUi.Ready -> {
                            Spacer(Modifier.height(10.dp))
                            RateLimitRow(
                                "核心",
                                rateLimit.coreRemaining,
                                rateLimit.coreLimit,
                                rateLimit.resetHint(System.currentTimeMillis()),
                            )
                            Spacer(Modifier.height(8.dp))
                            // 搜索有独立额度池（30/min）。不单列的话，
                            // 用户搜出 403 时看到"核心还剩几千次"会完全懵
                            RateLimitRow(
                                "搜索",
                                rateLimit.searchRemaining,
                                rateLimit.searchLimit,
                                null,
                            )
                        }
                    }
                }
            }

            // ---------------- 危险操作验证 ----------------
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text("危险操作验证", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        // 没设密码时三档都不生效，必须说清楚，
                        // 否则用户会以为选了"所有高危操作"就受保护了
                        if (hasSafetyPassword) {
                            "选择哪些操作需要输入安全密码"
                        } else {
                            "未设置安全密码，以下选择暂不生效"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasSafetyPassword) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                    Spacer(Modifier.height(6.dp))
                    DangerGuard.entries.forEach { guard ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(enabled = hasSafetyPassword) {
                                    onDangerGuardChange(guard)
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = dangerGuard == guard,
                                onClick = if (hasSafetyPassword) {
                                    { onDangerGuardChange(guard) }
                                } else null,
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    guard.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (hasSafetyPassword) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                Text(
                                    guard.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // 「令牌」分组：直接跳 GitHub 网页。
            //
            // 为什么不在 App 内做二级页：GitHub 没有开放列出个人令牌的接口
            // （/user/personal-access-tokens 实测 404，fine-grained 列表端点
            // 官方标注 Only GitHub Apps can use this endpoint），
            // App 内只能列出本机保存的那一个，反而会让用户困惑
            // "我网页上有好几个，这里怎么只有一个"。既然如此，直接送去网页。
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { onOpenUrl(PAT_SETTINGS_URL) }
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
                        Text("查看令牌", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (accountLogin != null) {
                                "$accountLogin · 在 GitHub 网页查看与管理"
                            } else {
                                "在 GitHub 网页查看与管理"
                            },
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

            // 「关于」分组。开源地址放在这里而不是「我的」页：
            // 它属于"关于这个应用"的信息，和设置是同一层级的事。
            Card(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                // 自动检查开关放在"立即检查"上面：
                // 先说明会不会自动发生，再给出手动入口
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("启动时自动检查", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "每天最多检查一次，发现新版本会提示",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    // 同"操作后自动刷新"：整行不加 clickable，避免翻两次
                    Switch(
                        checked = autoCheckUpdate,
                        onCheckedChange = onAutoCheckUpdateChange,
                    )
                }

                Divider()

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
 * 令牌管理页。
 *
 * `type=beta` 指向细粒度令牌列表；去掉它就是经典令牌。
 * 用 beta 是因为新用户应默认建细粒度（权限更小），
 * 而经典令牌在同一个页面顶部有切换入口。
 */
const val PAT_SETTINGS_URL = "https://github.com/settings/tokens?type=beta"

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

/**
 * 一行额度：名称 + "已用/总量" + 进度条。
 *
 * 进度条按**已用比例**填：额度归零时应该是"满格红条"，
 * 用"剩余比例"画的话归零时是空条，看起来像"没问题"，
 * 正好把最需要警觉的状态画得像最安全的状态。
 */
@Composable
private fun RateLimitRow(
    label: String,
    remaining: Int,
    limit: Int,
    hint: String?,
) {
    val usedRatio = if (limit > 0) {
        ((limit - remaining).toFloat() / limit).coerceIn(0f, 1f)
    } else 0f
    val danger = limit > 0 && remaining <= limit / 20

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.width(40.dp),
            )
            Text(
                "$remaining / $limit",
                style = MaterialTheme.typography.bodySmall,
                color = if (danger) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = usedRatio,
            modifier = Modifier.fillMaxWidth().height(4.dp),
            color = if (danger) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
        if (hint != null) {
            Spacer(Modifier.height(3.dp))
            Text(
                hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
