package com.gitmanager.data

import android.content.Context
import android.content.SharedPreferences

/**
 * 本地仓库的「最近打开」记录。
 *
 * 只存路径字符串，不存仓库内容 —— git 数据都在磁盘上，
 * 这里只是给用户一个快捷入口。路径失效（用户删了/移动了）
 * 在打开时校验并清理，不在读取时假设有效。
 */
class LocalRepoStore(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("local_repos", Context.MODE_PRIVATE)

    /** 最近打开的仓库路径，最近的在最前 */
    fun recent(): List<String> =
        sp.getString(KEY, "")
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            ?: emptyList()

    /** 记录一次打开。同一路径不重复，最多保留 [MAX] 条 */
    fun remember(path: String) {
        val list = recent().toMutableList()
        list.remove(path)
        list.add(0, path)
        sp.edit().putString(KEY, list.take(MAX).joinToString("\n")).apply()
    }

    /** 移除一条（路径失效时调用） */
    fun forget(path: String) {
        val list = recent().toMutableList()
        list.remove(path)
        sp.edit().putString(KEY, list.joinToString("\n")).apply()
    }

    /** 上一次打开的身份（仓库级配置的兜底） */
    var lastName: String?
        get() = sp.getString(KEY_NAME, null)
        set(v) = sp.edit().putString(KEY_NAME, v).apply()

    var lastEmail: String?
        get() = sp.getString(KEY_EMAIL, null)
        set(v) = sp.edit().putString(KEY_EMAIL, v).apply()

    private companion object {
        const val KEY = "recent_paths"
        const val KEY_NAME = "last_name"
        const val KEY_EMAIL = "last_email"
        const val MAX = 20
    }
}
