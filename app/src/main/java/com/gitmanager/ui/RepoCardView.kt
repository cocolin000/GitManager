package com.gitmanager.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 仓库卡片（远端 / 本地共用）。
 *
 * 抽成一个组件而不是各写一份：两边信息结构本就相同
 * （标题 + 副标题 + 一行元数据），分成两套样式会出现
 * "同一个东西在两个页面长得不一样"的割裂感。
 *
 * 差异只在数据来源：远端给 stars/forks/branch 且可标私有；
 * 本地给路径且没有这些统计。用 [leading] / [stats] 插槽表达差异，
 * 而不是给组件塞一个 `isLocal` 布尔去内部分叉 —— 那样每加一种
 * 仓库来源就要改一次组件。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RepoCard(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    /** 左侧小图标（私有锁 / 本地目录标记） */
    leadingIcon: (@Composable () -> Unit)? = null,
    /** 标题右侧的强调文字（语言名 / 分支名） */
    trailingText: String? = null,
    /** 副标题是否用"失效"的灰暗样式 */
    dimmed: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    /** 底部元数据行（★ 3  ⑂ 1 …）。为空则不占位。 */
    stats: (@Composable RowScope.() -> Unit)? = null,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                leadingIcon?.invoke()
                Text(
                    title,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                trailingText?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            subtitle?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            stats?.let {
                Spacer(Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    content = it,
                )
            }
        }
    }
}

/** 卡片底部的统计小字 */
@Composable
fun RowScope.StatText(symbol: String, count: Int) {
    Text(
        "$symbol $count",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 卡片底部的普通小字（分支名、路径等） */
@Composable
fun RowScope.MetaText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 私有仓库的锁标记 */
@Composable
fun PrivateLock() {
    Icon(
        imageVector = Icons.Default.Lock,
        contentDescription = "私有仓库",
        modifier = Modifier.size(14.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.width(5.dp))
}

/** 本地仓库的目录标记 */
@Composable
fun LocalPlaceIcon(tint: Color) {
    Icon(
        imageVector = Icons.Default.Place,
        contentDescription = null,
        modifier = Modifier.size(15.dp),
        tint = tint,
    )
    Spacer(Modifier.width(6.dp))
}

/** 底部菜单里的一行操作 */
@Composable
fun SheetAction(
    label: String,
    subtitle: String? = null,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (danger) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface,
            )
            subtitle?.let {
                Spacer(Modifier.height(2.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

