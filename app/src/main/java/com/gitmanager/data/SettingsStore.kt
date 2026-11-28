package com.gitmanager.data

import android.content.Context
import android.content.SharedPreferences
import com.gitmanager.theme.AccentOption

/**
 * 应用级设置（外观等）。
 *
 * 与 LocalRepoStore 分开存：那份存的是"仓库相关"的会话数据，
 * 这份是"整个 App"的偏好。混在一起会导致清理仓库记录时
 * 把用户的外观设置一起清掉。
 *
 * 读写都同步返回而不是 Flow：设置项很少、变化频率极低，
 * 为它引入数据流只会让调用方多一层 collect。
 */
class SettingsStore(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

    /** 主题色。未知值回落到默认，不抛异常。 */
    var accent: AccentOption
        get() = AccentOption.fromKey(sp.getString(KEY_ACCENT, null))
        set(v) = sp.edit().putString(KEY_ACCENT, v.key).apply()

    private companion object {
        const val KEY_ACCENT = "accent"
    }
}
