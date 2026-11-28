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
