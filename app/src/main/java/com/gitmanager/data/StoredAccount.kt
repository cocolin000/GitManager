package com.gitmanager.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 一个已登录的账号。
 *
 * token 也存在这里：整个 JSON 由 EncryptedSharedPreferences 加密，
 * 明文不会落盘，和原来单账号时的安全等级一致。
 */
@Serializable
data class StoredAccount(
    @SerialName("login") val login: String,
    @SerialName("token") val token: String,
    @SerialName("avatar") val avatarUrl: String? = null,
    @SerialName("scope") val scope: String? = null,
    /** "device_flow" / "pat"，用于 UI 展示登录方式。*/
    @SerialName("method") val method: String? = null,
    @SerialName("addedAt") val addedAt: Long = 0L,
    /**
     * 刷新令牌（`ghr_`）。
     *
     * 只有 OAuth App 开启 expiring access tokens 时才有值。为 null 表示
     * 这个令牌长期有效（或来自 PAT），不需要也无法刷新。
     *
     * **有默认值不是为了偷懒**：这是增量字段，旧版本存下的 JSON 里没有
     * 这一项，没有默认值会导致升级后反序列化直接失败 —— 表现为用户
     * 一装新版就被登出，且账号列表整个读不出来。
     */
    @SerialName("refreshToken") val refreshToken: String? = null,
    /**
     * access_token 的到期时刻（epoch 毫秒）。0 表示"不过期/未知"。
     *
     * 不存 `expires_in` 而存绝对时刻：`expires_in` 是相对值，
     * 存下来再读出去时基准时间已经变了，等于没有信息。
     */
    @SerialName("tokenExpiresAt") val tokenExpiresAt: Long = 0L,
) {
    /** 登录方式的人类可读名。*/
    fun methodLabel(): String = when (method) {
        "pat" -> "Personal Access Token"
        "device_flow" -> "GitHub 授权登录"
        else -> "未知方式"
    }

    /**
     * token 的脱敏预览。
     *
     * 必须在界面上给出可辨认的片段（前 4 + 后 4），否则用户无法分辨
     * 两个同 login 的 token 哪个是哪个；但不能给全，否则截屏就泄漏了。
     */
    fun tokenHint(): String {
        if (token.isBlank()) return "（空）"
        if (token.length <= 12) return "*".repeat(token.length)
        return token.take(4) + "…" + token.takeLast(4)
    }
}
