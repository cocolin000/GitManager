package com.gitmanager.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.gitmanager.data.DangerGuard

/**
 * 「危险操作验证」二级页。
 *
 * # 为什么要单独一页，且进来先验密码
 *
 * 这一页决定的是**防护本身要不要生效**。能改这一项，就等于能把
 * 所有高危操作的密码校验整个关掉 —— 它比"删除某个仓库"更根本。
 * 如果它和普通设置一样随手可点，那么安全密码保护的是一扇
 * 旁边就摆着钥匙的门。
 *
 * 所以进入前要求先输入安全密码（未设置密码时不拦，因为没有东西
 * 可以验，见 [requiresPassword]）。
 *
 * # 为什么验证放在「进入时」而不是「保存时」
 *
 * - 进入时验证：验证一次即可自由浏览与调整，改档位不再重复输入，
 *   符合"一次授权、一次操作"的直觉
 * - 保存时验证：用户点一下就要输一次密码，连点两下会被烦到，
 *   最后的结果是他把密码设成 1234
 *
 * 注意本页**只读展示**要等验证通过后才渲染，不做"先显示再遮挡"——
 * 那样截屏、无障碍朗读都可能提前泄漏当前档位，虽然信息价值低，
 * 但没有理由留下这个瑕疵。
 *
 * @param hasPassword 是否设置过安全密码。false 时直接展示内容
 * @param verify 校验密码；未设置密码时实现应返回 true
 * @param onSelect 选定档位
 * @param onBack 返回设置页
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DangerGuardScreen(
    current: DangerGuard,
    hasPassword: Boolean,
    verify: (String) -> Boolean,
    onSelect: (DangerGuard) -> Unit,
    onBack: () -> Unit,
) {
    // 判定走 DangerGuard.requiresPasswordToEnter 而不是直接写 !hasPassword：
    // 这是安全判断，集中在一处并有测试覆盖，避免 UI 里出现分叉的第二份逻辑
    val needVerify = DangerGuard.requiresPasswordToEnter(hasPassword)
    var unlocked by remember(hasPassword) { mutableStateOf(!needVerify) }

    BackHandler(enabled = true, onBack = onBack)

    // 验证弹窗放在 Scaffold 外层：它要在内容渲染之前就生效
    if (!unlocked) {
        SafetyPasswordDialog(
            title = "验证安全密码",
            message = "「危险操作验证」决定哪些操作需要密码。修改前请先验证，防止他人改动后绕过防护。",
            verify = verify,
            onVerified = { unlocked = true },
            onDismiss = onBack,
        )
        // 验证前不渲染任何档位内容，避免被截屏/朗读提前看到
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("危险操作验证", fontWeight = FontWeight.SemiBold) },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    "选择哪些操作需要输入安全密码",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (hasPassword) {
                        "改动会立即生效。这一项决定防护本身是否启用，因此每次进入都需要验证。"
                    } else {
                        "尚未设置安全密码，以下选择暂不生效。请先在设置中设置安全密码。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasPassword) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }

            Spacer(Modifier.height(4.dp))

            // selectableGroup：让读屏把这几项当成一组单选，
            // 而不是三个互不相关的按钮
            Column(Modifier.selectableGroup()) {
                DangerGuard.entries.forEach { guard ->
                    val selected = guard == current
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(guard) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selected,
                            // onClick 置 null：整行已可点，
                            // 否则点和按钮会各触发一次
                            onClick = null,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                guard.label,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (selected) {
                                    FontWeight.SemiBold
                                } else {
                                    FontWeight.Normal
                                },
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                guard.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (!hasPassword) {
                Spacer(Modifier.height(12.dp))
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            "现在改了也不会生效",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "没有安全密码就没有可校验的东西，三档都等于「不验证」。",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}
