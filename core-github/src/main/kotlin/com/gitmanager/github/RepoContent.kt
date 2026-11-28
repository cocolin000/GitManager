package com.gitmanager.github

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 仓库里的一个文件或目录。
 *
 * 对应 GET /repos/{owner}/{repo}/contents/{path}。
 *
 * 这个接口有两种返回形态：目录返回**数组**，文件返回**单个对象**。
 * 所以不能用一个 Serializer 通吃 —— 调用方必须按用途分开请求
 * （见 RepoDetailApi.contentList / contentFile）。
 */
@Serializable
data class RepoContent(
    /** 文件名或目录名，不含路径 */
    val name: String = "",
    /** 仓库内完整路径，如 app/src/main */
    val path: String = "",
    val sha: String = "",
    val size: Long = 0,
    /** "file" / "dir" / "symlink" / "submodule" */
    val type: String = "",
    @SerialName("download_url") val downloadUrl: String? = null,
    /** 仅文件、且小于 1MB 时才有（GitHub 限制）*/
    val content: String? = null,
    val encoding: String? = null,
) {
    val isDir: Boolean get() = type == "dir"

    /**
     * 目录排前面、同类按名字排序。
     *
     * GitHub 网页端就是这个顺序（目录优先，字母序）。按 API 原序展示会
     * 让人找文件很痛苦 —— API 返回的是 git tree 顺序，不是字母序。
     */
    val sortKey: Pair<Int, String> get() = (if (isDir) 0 else 1) to name.lowercase()

    /** 人类可读体积，目录不显示大小。*/
    val sizeText: String?
        get() = when {
            isDir -> null
            size <= 0 -> null
            size < 1024 -> "$size B"
            size < 1024 * 1024 -> "${size / 1024} KB"
            else -> String.format("%.1f MB", size / 1024.0 / 1024.0)
        }
}

/**
 * 面包屑的一节。
 *
 * 路径浏览要能点回任意上级，所以把 "app/src/main" 拆成
 * [根, app, src, main]，每节带自己的完整路径。
 */
data class Crumb(val label: String, val path: String)

fun crumbTrail(path: String): List<Crumb> {
    val trail = mutableListOf(Crumb("根目录", ""))
    if (path.isBlank()) return trail
    val parts = path.trim('/').split('/').filter { it.isNotBlank() }
    var acc = ""
    parts.forEach { p ->
        acc = if (acc.isEmpty()) p else "$acc/$p"
        trail += Crumb(p, acc)
    }
    return trail
}
