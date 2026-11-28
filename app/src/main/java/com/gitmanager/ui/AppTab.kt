package com.gitmanager.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * 底栏三个 Tab。
 *
 * 用图标资源而不是自绘：material-icons-core 里已有语义贴切的图标，
 * 自绘会让图标风格与全局不一致（规范 §5.2 图标语义一致性）。
 */
enum class AppTab(val label: String, val icon: ImageVector) {
    Remote("远端仓库", Icons.Default.List),
    Local("本地仓库", Icons.Default.Place),
    Mine("我的", Icons.Default.Person),
}
