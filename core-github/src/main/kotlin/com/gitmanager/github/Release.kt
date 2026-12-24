package com.gitmanager.github

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * GitHub Release。
 *
 * 为什么需要它：仓库的「源码包 / apk」都在这里。
 * GitHub 对每个 release 自动生成 Source code (zip/tar.gz)，
 * 作者还会手动上传构建产物（apk、exe、jar 等）作为 assets。
 */
@Serializable
data class Release(
    val id: Long,
    @SerialName("tag_name") val tagName: String = "",
    val name: String? = null,
    /**
     * 发布说明（Markdown 原文）。
     *
     * 发布详情页的主体就是它 —— 作者在这里写「修了什么、加了什么」。
     * 可能是空串（作者只打了 tag 没写说明），也可能上千行，
     * 所以渲染前要截断，不能整段塞进 Compose Text。
     */
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    /** 发版人。GitHub 上常常是 github-actions[bot]。*/
    val author: ReleaseAuthor? = null,
    val assets: List<ReleaseAsset> = emptyList(),
) {
    /** 列表展示用标题：没写 name 的 release 退化为 tag。*/
    val displayName: String
        get() = name?.takeIf { it.isNotBlank() } ?: tagName

    /**
     * 列表页只露出说明的前几行。
     *
     * GitHub 移动端在列表里也是截断显示的（图2），点「查看发布详情」才展开。
     * 按字符截断而不是按渲染高度：这里拿不到布局结果，估行数不可靠。
     */
    fun bodyPreview(maxChars: Int = 220): String {
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) return ""
        if (text.length <= maxChars) return text
        // 尽量在换行处断开，避免把一行文字切一半
        val cut = text.take(maxChars)
        val lastBreak = cut.lastIndexOf('\n')
        return if (lastBreak > maxChars / 2) cut.substring(0, lastBreak) else cut
    }

    /**
     * 所有附件的下载次数之和（列表页每行都要显示）。
     *
     * `by lazy` 而不是普通 getter：列表页每一行都会读它，普通 getter 会在
     * **每次重组**时把 assets 上的 sum 重算一遍（附件多的版本就是几十次加法 ×
     * 每一帧）。lazy 只算一次；data class 的 copy 会重新初始化，不会读到旧值。
     *
     * 数据来源是**已经加载好的** assets（`/releases` 列表接口本身就带
     * download_count）—— 为了这个数字去逐个 release 拉详情是没必要的请求。
     */
    val totalDownloads: Int by lazy { assets.sumOf { it.downloadCount } }

    /** 只有一个 zip 时直接显示它，避免多一层点击。*/
    val primaryZipAsset: ReleaseAsset?
        get() = assets.firstOrNull {
            it.name.endsWith(".zip", ignoreCase = true) || it.name.endsWith(".apk", ignoreCase = true)
        }
}

@Serializable
data class ReleaseAuthor(
    val login: String = "",
    @SerialName("avatar_url") val avatarUrl: String? = null,
)

@Serializable
data class ReleaseAsset(
    val id: Long,
    val name: String = "",
    val size: Long = 0,
    @SerialName("download_count") val downloadCount: Int = 0,
    @SerialName("browser_download_url") val downloadUrl: String? = null,
    @SerialName("content_type") val contentType: String? = null,
) {
    /** 人类可读体积。字节数直接展示对用户没有意义。*/
    val sizeText: String
        get() = when {
            size <= 0 -> "—"
            size < 1024 -> "$size B"
            size < 1024 * 1024 -> "${size / 1024} KB"
            size < 1024L * 1024 * 1024 -> String.format("%.1f MB", size / 1024.0 / 1024.0)
            else -> String.format("%.1f GB", size / 1024.0 / 1024.0 / 1024.0)
        }

    /**
     * 资源类型，用于选图标与提示能否直接安装。
     * 只按扩展名判断：content_type 在 GitHub 上并不可靠
     * （apk 常被标成 application/octet-stream）。
     */
    val kind: AssetKind
        get() {
            val n = name.lowercase()
            return when {
                n.endsWith(".apk") -> AssetKind.Apk
                n.endsWith(".zip") -> AssetKind.Zip
                n.endsWith(".tar.gz") || n.endsWith(".tgz") -> AssetKind.TarGz
                n.endsWith(".aab") -> AssetKind.Aab
                n.endsWith(".exe") || n.endsWith(".msi") -> AssetKind.Windows
                n.endsWith(".dmg") || n.endsWith(".pkg") -> AssetKind.Mac
                n.endsWith(".deb") || n.endsWith(".rpm") || n.endsWith(".appimage") -> AssetKind.Linux
                n.endsWith(".jar") -> AssetKind.Jar
                n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".json") -> AssetKind.Text
                else -> AssetKind.Other
            }
        }
}

enum class AssetKind { Apk, Zip, TarGz, Aab, Windows, Mac, Linux, Jar, Text, Other }

/**
 * 资产类型的短标签。
 *
 * 放在 core 层是因为发行版列表与详情页都要用，
 * 两处各写一份必然出现「一边 APK 一边 apk」的不一致。
 */
fun AssetKind.label(): String = when (this) {
    AssetKind.Apk -> "APK"
    AssetKind.Zip -> "ZIP"
    AssetKind.TarGz -> "TGZ"
    AssetKind.Aab -> "AAB"
    AssetKind.Windows -> "WIN"
    AssetKind.Mac -> "MAC"
    AssetKind.Linux -> "LNX"
    AssetKind.Jar -> "JAR"
    AssetKind.Text -> "TXT"
    AssetKind.Other -> "FILE"
}

/**
 * GitHub 自动生成的源码包。
 *
 * 这两个包不在 assets 里（它们是虚拟的，由 GitHub 按需打包），
 * 但用户最常要的就是它们，所以单独建模。
 */
data class SourceArchive(val label: String, val url: String, val fileName: String) {
    companion object {
        fun forRepo(fullName: String, ref: String): List<SourceArchive> {
            val base = "https://github.com/$fullName/archive/refs/$ref"
            // ref 是 tag 或 branch，路径不同：tags/xxx.zip vs heads/branch.zip
            return listOf(
                SourceArchive("源码包 (.zip)", "$base.zip", "source.zip"),
                SourceArchive("源码包 (.tar.gz)", "$base.tar.gz", "source.tar.gz"),
            )
        }
    }
}
