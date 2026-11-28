package com.gitmanager.theme

import androidx.compose.ui.graphics.Color

/**
 * 可选的主题色。
 *
 * 为什么用固定枚举而不是自由取色器：
 *  - `schemeFor` 是由种子色派生整套配色的，任意取色可能派生出
 *    对比度不达标的组合（尤其黄绿系在浅色底上）。固定选项能逐个用
 *    测试守住对比度（见 AccentContrastTest）。
 *  - 手机上自由取色需要色轮/吸管，操作成本远高于收益。
 *
 * 每个选项的色值都是精挑的：在浅色和深色下都能让 `onPrimary`
 * 的自动黑/白选择落到可读区间。
 */
enum class AccentOption(
    val key: String,
    val label: String,
    val hex: Long,
) {
    /** 默认：深蓝灰 */
    Blue("blue", "蓝色", 0xFF2F6FB0),
    Teal("teal", "青绿", 0xFF0F7B6C),
    Green("green", "绿色", 0xFF2E7D32),
    Purple("purple", "紫色", 0xFF6B4BA1),
    Indigo("indigo", "靛蓝", 0xFF3F51B5),
    Pink("pink", "玫红", 0xFFB0397E),
    Orange("orange", "橙色", 0xFFB25E12),
    Red("red", "红色", 0xFFB3261E),
    Brown("brown", "棕色", 0xFF795548),
    Slate("slate", "石墨", 0xFF4A5568),
    ;

    val color: Color get() = Color(hex)

    companion object {
        val Default = Blue

        /** 从持久化的 key 还原；未知/损坏的值一律回落到默认，绝不抛异常 */
        fun fromKey(key: String?): AccentOption =
            entries.firstOrNull { it.key == key } ?: Default
    }
}
