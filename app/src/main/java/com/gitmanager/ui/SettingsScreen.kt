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
                }
            }
        }
    }
}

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
