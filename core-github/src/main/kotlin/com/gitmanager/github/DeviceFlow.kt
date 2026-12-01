package com.gitmanager.github

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * GitHub Device Flow 相关模型。
 *
 * 注意：Device Flow 全程只需要 client_id，不需要 client_secret。
 * 参考 GitHub 官方文档：access_token 交换时 "The client_secret is not needed for the device flow."
 */

@Serializable
data class DeviceCodeResponse(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_uri") val verificationUri: String,
    @SerialName("expires_in") val expiresInSec: Int,
    val interval: Int = 5,
    @SerialName("verification_uri_complete") val verificationUriComplete: String? = null,
)

@Serializable
data class AccessTokenResponse(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("token_type") val tokenType: String? = null,
    val scope: String? = null,
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
    @SerialName("error_uri") val errorUri: String? = null,
    val interval: Int? = null,
    /**
     * 刷新令牌（`ghr_` 前缀）。
     *
     * 只有 OAuth App 开启了 expiring access tokens 时才会返回；未开启时
     * 这个字段为 null，意味着 access_token 长期有效、不需要刷新。
     *
     * **一次一换**：每次用它换到新令牌后，这个 refresh_token 立刻作废，
     * 必须保存响应里新的那个。用旧的再刷会得到 `bad_refresh_token`，
     * 而那时两个令牌都无法恢复 —— 只能让用户重新授权。
     */
    @SerialName("refresh_token") val refreshToken: String? = null,
    /** access_token 的有效期（秒）。开启 expiring 时为 28800（8 小时）。*/
    @SerialName("expires_in") val expiresInSec: Int? = null,
    /** refresh_token 的有效期（秒），官方固定 15897600（180 天）。*/
    @SerialName("refresh_token_expires_in") val refreshTokenExpiresInSec: Int? = null,
)

/** 轮询期间的一次结果。这是 Device Flow 最容易写错的地方：authorization_pending 不是错误。 */
sealed interface PollOutcome {
    data class Success(
        val token: String,
        val scope: String?,
        /** 刷新令牌；未开启 expiring tokens 时为 null。*/
        val refreshToken: String? = null,
        /** access_token 有效期（秒）；0 或 null 表示不过期。*/
        val expiresInSec: Int? = null,
    ) : PollOutcome

    /** 用户还没授权，继续轮询。*/
    data object Pending : PollOutcome

    /** 用户点了取消，不要重试。*/
    data object Denied : PollOutcome

    /** 用户代码过期，需要重新发起。*/
    data object Expired : PollOutcome

    /** GitHub 要求放慢轮询速度（必须遵守，否则会被限流）。*/
    data class SlowDown(val newIntervalSec: Int?) : PollOutcome

    /** 已用另一个流程拿到 token —— 设备流本身无此场景，但 GitHub 会返回。*/
    data object AlreadyUsed : PollOutcome

    /** 配置错误（client_id 无效等），重试无意义。*/
    data class ConfigError(val message: String) : PollOutcome

    /** 网络/服务端问题，可重试。*/
    data class Transient(val message: String) : PollOutcome
}

/** 登录失败的分类。UI 要按这些分类给不同文案，不能一律"登录失败"。 */
sealed class AuthError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** client_id 没配置或无效（开发者错误）。*/
    class Config(override val message: String) : AuthError(message)

    /** 网络不通 / 镜像不可达。应提示"检查网络或镜像设置"。*/
    class Network(override val message: String, cause: Throwable? = null) : AuthError(message, cause)

    /** 用户取消。*/
    data object Denied : AuthError("授权被取消")

    /** 用户代码过期。*/
    data object Expired : AuthError("授权码已过期，请重新登录")

    /** token 本身无效（PAT 场景）。*/
    class BadCredentials(override val message: String = "凭据无效") : AuthError(message)

    /** token 有效但权限不足。*/
    class InsufficientScope(override val message: String = "权限不足，需要 repo 权限") : AuthError(message)

    /** 服务端限流。*/
    class RateLimited(override val message: String = "请求过于频繁，请稍后再试") : AuthError(message)

    /** 其他。*/
    class Other(override val message: String, cause: Throwable? = null) : AuthError(message, cause)
}
