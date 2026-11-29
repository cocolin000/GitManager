package com.gitmanager.github

/**
 * GitHub 的两个入口。
 *
 * 这是很多实现会写错的地方：
 *  - Device Flow 的 device/code 与 access_token 在 **github.com** 上
 *  - REST API（仓库、Issue 等）在 **api.github.com** 上
 *
 * 两者可达性可能不同（国内尤其明显：api.github.com 常常能通，github.com 不一定），
 * 所以必须拆成两个可独立配置的字段，镜像/代理才能分别覆盖。
 */
data class GithubConfig(
    val webBaseUrl: String = "https://github.com",
    val apiBaseUrl: String = "https://api.github.com",
    /** release 资产上传域名；GitHub 与 api 不同域 */
    val uploadsBaseUrl: String = "https://uploads.github.com",
    val clientId: String,
    /**
     * OAuth scope。
     *
     * `repo` 覆盖公开/私有仓库的读写，但**不包含删除仓库**：
     * GitHub 把删仓库单独列为 `delete_repo`（原文 "Grants access to delete
     * adminable repositories"），它是独立且更高危的授权项，`repo` 不会隐式带上。
     *
     * 之前这里只有 `repo read:user`，导致删除仓库必然 403 —— 且报错发生在
     * 用户点「永久删除」之后，看起来像是 app 的 bug，实际是授权范围不够。
     */
    val scope: String = "repo read:user delete_repo",
    /**
     * 是否用 DoH 解析域名。
     *
     * 开启原因：github.com 的 A 记录在国内常被投毒，系统 DNS 返回假 IP 后
     * 表现为「连接超时」。浏览器的网络栈有自愈能力，OkHttp 没有。
     * 打开后默认开启，正常网络下也只会多一次 HTTPS 查询（并缓存 5 分钟）。
     */
    val useDoh: Boolean = true,
) {
    val webBase: String get() = webBaseUrl.trimEnd('/')
    val apiBase: String get() = apiBaseUrl.trimEnd('/')

    /**
     * 资产上传域名。
     *
     * GitHub 的 release 资产上传不在 api.github.com，而在 uploads.github.com，
     * 用 api 域名会 404。它和 apiBase 一样可被镜像覆盖，
     * 所以单独一个字段而不是硬编码。
     */
    val uploadsBase: String get() = uploadsBaseUrl.trimEnd('/')

    fun validate() {
        if (clientId.isBlank()) {
            throw AuthError.Config(
                "未配置 GitHub client_id。请在 gradle.properties 中设置 GITHUB_CLIENT_ID。"
            )
        }
        if (!clientId.matches(Regex("[A-Za-z0-9_-]+"))) {
            throw AuthError.Config("client_id 格式不正确：$clientId")
        }
    }
}

enum class GithubMirror(val label: String, val webBaseUrl: String, val apiBaseUrl: String) {
    Direct("直连", "https://github.com", "https://api.github.com"),
    ;

    companion object {
        fun fromName(name: String?): GithubMirror =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: Direct
    }
}
