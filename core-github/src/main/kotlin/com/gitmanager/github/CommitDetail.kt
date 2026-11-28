package com.gitmanager.github

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 单个提交的完整信息（含改动的文件）。
 *
 * 与列表用的 Commit 分开：列表接口返回的 commits 不含 files 字段，
 * 要拿具体改动必须再请求一次 /commits/{sha}。
 */
@Serializable
data class CommitDetailResponse(
    val sha: String = "",
    val commit: Commit.CommitDetail? = null,
    val author: Commit.CommitAuthor? = null,
    @SerialName("stats") val stats: CommitStats? = null,
    val files: List<CommitFile> = emptyList(),
) {
    val summary: String
        get() = commit?.message?.lineSequence()?.firstOrNull()?.take(200) ?: "(no message)"

    /** 完整提交信息（不止首行），详情页展示用。*/
    val fullMessage: String
        get() = commit?.message?.take(4000) ?: "(no message)"

    val authorName: String
        get() = author?.login?.takeIf { it.isNotBlank() }
            ?: commit?.author?.name?.takeIf { it.isNotBlank() }
            ?: "unknown"
}

@Serializable
data class CommitStats(
    val additions: Int = 0,
    val deletions: Int = 0,
    val total: Int = 0,
)

/**
 * 一个被改动的文件。
 *
 * patch 是 unified diff 文本，可能为 null：
 * 二进制文件、或改动过大时 GitHub 不返回 patch。
 */
@Serializable
data class CommitFile(
    val filename: String = "",
    val status: String = "",
    val additions: Int = 0,
    val deletions: Int = 0,
    val changes: Int = 0,
    val patch: String? = null,
) {
    /** 改动状态的中文说明。*/
    val statusLabel: String
        get() = when (status) {
            "added" -> "新增"
            "removed" -> "删除"
            "modified" -> "修改"
            "renamed" -> "重命名"
            else -> status
        }

    /** patch 中每一行的类型，用于着色。*/
    val patchLines: List<PatchLine>
        get() = patch?.lineSequence()?.map { line ->
            when {
                line.startsWith("@@") -> PatchLine(PatchLineKind.Hunk, line)
                line.startsWith("+++") || line.startsWith("---") -> PatchLine(PatchLineKind.Header, line)
                line.startsWith("+") -> PatchLine(PatchLineKind.Add, line)
                line.startsWith("-") -> PatchLine(PatchLineKind.Remove, line)
                else -> PatchLine(PatchLineKind.Context, line)
            }
        }?.toList() ?: emptyList()
}

enum class PatchLineKind { Hunk, Header, Add, Remove, Context }

data class PatchLine(val kind: PatchLineKind, val text: String)
