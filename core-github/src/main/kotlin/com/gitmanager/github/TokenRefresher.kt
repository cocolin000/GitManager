package com.gitmanager.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 用 refresh_token 换新的 access_token。
 *
 * # 这个类存在的唯一理由
 *
 * OAuth App 开启 expiring access tokens 后，access_token 只有 8 小时寿命。
 * 没有刷新能力的话，用户每 8 小时就被踢回登录页一次。
 *
 * # 三个必须写对的地方（写错都不会立刻报错，只在特定时机炸）
 *
 * ## 1. refresh_token 一次一换，必须落盘
 *
 * 官方原文："Once you use a refresh token, that refresh token and the old
 * access token will no longer work."
 *
 * 刷新成功后**手上只剩新的那一对**。如果没把新 refresh_token 存下来，
 * 下一次刷新必然失败，旧的回不去 —— 用户被强制重登。
 * 这个 bug 只在"第二次刷新"时暴露，极容易漏测。
 *
 * ## 2. 并发必须去重
 *
 * 冷启动时并发多个请求（账号、仓库列表、额度…），若同时 401 就会同时
 * 去刷新：第一个成功并把 ghr 换掉，第二个拿着**已作废**的 ghr 去刷，
 * 拿到 `bad_refresh_token`，把一次本可成功的续期搞成强制重登。
 *
 * 处理方式见 [refresh]：进锁后**重新读存储**，用"存储里的 access_token
 * 是否已不是调用方手上那个"来判断别人是不是刚刷过。
 *
 * ## 3. 不需要 client_secret
 *
 * 官方参数表原文：`client_secret` — "Required **unless the token was
 * generated using the device flow**"。本 App 正是 Device Flow，
 * 所以刷新能安全地放在客户端，不必搭后端中转。
 *
 * # 错误分类直接决定用户体验
 *
 * - 网络错误 / 5xx → [Outcome.Retryable]，**保留** refresh_token
 * - `bad_refresh_token` → [Outcome.MustRelogin]，凭据真的废了
 *
 * 这两类的后果完全不同：断网就把凭据销毁是明确的 bug。
 */
class TokenRefresher(
    private val config: GithubConfig,
    private val httpClient: OkHttpClient = DeviceFlowClient.defaultClient(),
    private val json: Json = DeviceFlowClient.defaultJson(),
    private val now: () -> Long = System::currentTimeMillis,
) {

    /** 存储里的当前凭据快照。用于判断"是否已被别人刷新"。*/
    data class Credentials(
        val accessToken: String?,
        val refreshToken: String?,
        /** 到期时刻（epoch 毫秒）；0 表示未知/不过期。*/
        val expiresAt: Long = 0L,
    )

    /**
     * 刷新结果。
     *
     * 分开而不统一抛异常：调用方要按类型决定**要不要重试**和
     * **要不要清本地凭据**，这两件事后果完全不同。
     */
    sealed interface Outcome {
        /** 刷新成功。三个值都必须立刻存下来。*/
        data class Renewed(
            val accessToken: String,
            /** 新的 refresh_token。**旧的已作废**，必须覆盖。*/
            val refreshToken: String?,
            val expiresAt: Long,
        ) : Outcome

        /**
         * 别的协程刚刷过，用 [accessToken] 重发请求即可。
         *
         * 单列一类而不是复用 [Renewed]：调用方不需要再写盘，
         * 而且日志里能区分"真的刷新了"和"白等了一次"。
         */
        data class AlreadyRenewed(val accessToken: String) : Outcome

        /** 刷新令牌本身失效，只能重新授权。*/
        data class MustRelogin(val reason: String) : Outcome

        /** 网络/服务端问题，凭据没坏，稍后可重试。*/
        data class Retryable(val reason: String) : Outcome
    }

    /**
     * 刷新互斥锁。
     *
     * 只有所有调用方共享**同一个** [TokenRefresher] 实例才有效，
     * 因此 App 侧必须做成单例。
     */
    private val mutex = Mutex()

    /**
     * 最近一次刷新的映射：被换掉的旧 access_token → 换来的新 access_token。
     *
     * # 为什么必须有这个缓存
     *
     * 只靠"比对存储里的令牌"是不够的。落盘发生在锁**外**（由调用方在
     * 拿到结果后写入），于是存在这个窗口：
     *
     *   A 进锁 → 读到旧令牌 → 发请求 → 成功 → 释放锁
     *   B 进锁 → 读到**仍是旧令牌**（A 还没落盘）→ 又刷一次
     *
     * 第二次是用已作废的 ghr 去换，得到 `bad_refresh_token`，
     * 把一次本可成功的续期变成"必须重新登录"。
     *
     * 缓存住映射后，B 进锁就能立刻发现"这个旧令牌已经换过了"，
     * 直接用新令牌，不再发请求。锁内读写，天然线程安全。
     */
    private var lastSwap: Pair<String, String>? = null

    /**
     * 用存储中的 refresh_token 换一对新令牌。
     *
     * @param usedToken 调用方这次请求所用的 access_token。进锁后与存储
     *   中的当前值比对：不一致说明别人刚刷过，返回
     *   [Outcome.AlreadyRenewed]，**不再拿旧 ghr 去撞 bad_refresh_token**。
     * @param readCurrent 读取存储中当前凭据。会在锁内被调用，因此
     *   实现方必须读最新值（不能缓存）。
     */
    suspend fun refresh(
        usedToken: String,
        readCurrent: () -> Credentials,
    ): Outcome = mutex.withLock {
        val current = readCurrent()

        // 别人已经换过了：直接用新令牌重发，不要再刷一次。
        // 这一步是并发安全的核心 —— 少了它，第二个请求会拿作废的 ghr 去刷，
        // 拿到 bad_refresh_token，反而把好好的登录态弄成"必须重登"。
        val stored = current.accessToken
        if (!stored.isNullOrBlank() && stored != usedToken) {
            return@withLock Outcome.AlreadyRenewed(stored)
        }

        // 存储里还是旧令牌，但可能只是"别人刷完了还没落盘"。
        // 查一次映射表，命中就直接复用，避免第二次刷新把 ghr 撞废
        lastSwap?.let { (from, to) ->
            if (from == usedToken && to.isNotBlank()) {
                return@withLock Outcome.AlreadyRenewed(to)
            }
        }

        val refreshToken = current.refreshToken?.takeIf { it.isNotBlank() }
            ?: return@withLock Outcome.MustRelogin("没有可用的刷新令牌，请重新登录")

        val body = FormBody.Builder()
            .add("client_id", config.clientId)
            .add("grant_type", GRANT_TYPE_REFRESH)
            .add("refresh_token", refreshToken)
            // 刻意不加 client_secret：Device Flow 的令牌刷新不需要它，
            // 客户端也不该持有 secret
            .build()

        val request = Request.Builder()
            // 换令牌在 github.com，不是 api.github.com —— 这两个域名可达性
            // 可能不同，走错域名会表现为"刷新总是超时"
            .url("${config.webBase}/login/oauth/access_token")
            .header("Accept", "application/json")
            .header("User-Agent", DeviceFlowClient.USER_AGENT)
            .post(body)
            .build()

        val text: String
        val code: Int
        try {
            httpClient.newCall(request).execute().use { r ->
                code = r.code
                text = r.body?.string().orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnknownHostException) {
            return@withLock Outcome.Retryable("无法解析域名，请检查网络")
        } catch (e: SocketTimeoutException) {
            return@withLock Outcome.Retryable("刷新令牌超时，请检查网络")
        } catch (e: SSLException) {
            return@withLock Outcome.Retryable("TLS 握手失败（代理/镜像证书问题）")
        } catch (e: IOException) {
            return@withLock Outcome.Retryable("网络错误：${e.message}")
        }

        // 服务端问题不代表凭据坏了，不能逼用户重登
        if (code in 500..599) return@withLock Outcome.Retryable("GitHub 服务端错误 $code")
        if (code == 429) return@withLock Outcome.Retryable("请求过于频繁，请稍后再试")
        if (code != 200 && code != 201) {
            // 其余非 2xx 按"状态未知"处理，保守地不清凭据：
            // 让用户重试一次比莫名其妙掉线好。
            // 不把 text 拼进消息 —— OAuth 响应体可能带令牌片段
            return@withLock Outcome.Retryable("刷新失败（HTTP $code）")
        }

        val resp = runCatching {
            json.decodeFromString(AccessTokenResponse.serializer(), text)
        }.getOrElse {
            return@withLock Outcome.Retryable("刷新响应无法解析")
        }

        // GitHub 出错时也可能返回 200 + error 字段（OAuth 历史行为），
        // 所以必须查 error，不能只看状态码
        when (resp.error) {
            null -> Unit

            // 官方错误码：refresh_token 无效或已过期
            "bad_refresh_token", "invalid_grant" ->
                return@withLock Outcome.MustRelogin("刷新令牌已失效，请重新登录")

            "incorrect_client_credentials" ->
                return@withLock Outcome.MustRelogin("client_id 无效，无法刷新令牌")

            else -> return@withLock Outcome.Retryable(
                "刷新失败：${resp.errorDescription ?: resp.error}"
            )
        }

        val newToken = resp.accessToken?.takeIf { it.isNotBlank() }
            ?: return@withLock Outcome.Retryable("刷新响应里没有 access_token")

        // 记下这次换掉的旧令牌，供并发协程识别
        lastSwap = usedToken to newToken

        return@withLock Outcome.Renewed(
            accessToken = newToken,
            // 响应里没给新 ghr 时保留旧的：极少数情况下 GitHub 可能不下发，
            // 此时清掉反而会永久失去刷新能力
            refreshToken = resp.refreshToken ?: refreshToken,
            expiresAt = resp.expiresInSec
                ?.takeIf { it > 0 }
                ?.let { now() + it * 1000L }
                ?: 0L,
        )
    }

    companion object {
        const val GRANT_TYPE_REFRESH = "refresh_token"
    }
}
