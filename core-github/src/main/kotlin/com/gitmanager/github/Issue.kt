package com.gitmanager.github

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 一个 Issue。
 *
 * 只保留列表和详情页真正要用的字段。GitHub 的 issue 响应有 100+ 字段
 * （里程碑、锁定状态、各种 reaction 计数……），全映射进来纯属负担：
 * 反序列化要多解析、模型要跟着 API 变更维护，而我们一个都不显示。
 * Json 配置了 ignoreUnknownKeys，多出来的字段直接忽略。
 */
@Serializable
data class Issue(
    val id: Long,
    val number: Int,
    val title: String = "",
    /**
     * 正文。
     *
     * 列表接口**不返回** body（GitHub 为了减小响应体积），所以列表里这是 null。
     * 详情页才会带上。UI 必须能处理 null，不能假设有值。
     */
    val body: String? = null,
    /** "open" / "closed"。用字符串而不是 boolean：GitHub 还会返回其他状态。*/
    val state: String = "open",
    /**
     * 这条记录是 issue 还是 PR。
     *
     * GitHub 的 `/issues` 接口**同时返回 pull request**！
     * 不按这个字段过滤，列表里就会混进 PR —— 这是这个接口最经典的坑。
     */
    @SerialName("pull_request") val pullRequest: PullRequestMarker? = null,
    @SerialName("comments") val commentCount: Int = 0,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val user: IssueUser? = null,
    /** 标签名列表。只取名字，不建完整模型。*/
    val labels: List<IssueLabel> = emptyList(),
    /** 是否被锁定（锁定的 issue 只有协作者能评论）。*/
    val locked: Boolean = false,
    @SerialName("comments_url") val commentsUrl: String? = null,
) {
    val isOpen: Boolean get() = state.equals("open", ignoreCase = true)

    /** 是不是 PR。列表要过滤掉。*/
    val isPullRequest: Boolean get() = pullRequest != null

    /** 列表里只露出一行标题预览。*/
    val oneLineTitle: String
        get() = title.replace(Regex("\\s+"), " ").trim()
}

/** PR 标记。字段内容不重要，只看它是否为 null。*/
@Serializable
data class PullRequestMarker(
    val url: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
)

@Serializable
data class IssueUser(
    val login: String = "",
    @SerialName("avatar_url") val avatarUrl: String? = null,
)

@Serializable
data class IssueLabel(
    val name: String = "",
    val color: String? = null,
)

/**
 * 一条评论。
 *
 * issue 的"讨论"就是评论列表，详情页按时间正序展示。
 */
@Serializable
data class IssueComment(
    val id: Long,
    val body: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val user: IssueUser? = null,
) {
    /** 被编辑过：GitHub 只在编辑后才有 updated_at != created_at。*/
    val isEdited: Boolean
        get() {
            val c = createdAt ?: return false
            val u = updatedAt ?: return false
            return c != u
        }
}

/**
 * 新建 / 修改 issue 的请求体。
 *
 * 单独建模而不是手拼 JSON：body 是用户自由文本，含引号、换行、反引号、
 * emoji，手拼几乎必错。交给序列化器处理转义。
 */
@Serializable
data class IssueRequest(
    val title: String? = null,
    val body: String? = null,
    /** "open" / "closed"。 表示不改状态。*/
    val state: String? = null,
)
