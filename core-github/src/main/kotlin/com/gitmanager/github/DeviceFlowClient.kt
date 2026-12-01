package com.gitmanager.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.coroutineContext

/**
 * GitHub OAuth Device Flow 客户端。
 *
 * 设计要点（都是容易踩的坑）：
 * 1. authorization_pending 是正常状态，不是错误 —— 必须继续轮询
 * 2. slow_down 必须真的放大间隔，否则会被 GitHub 限流
 * 3. 用户取消必须立即停止（协程取消要透传，不能被 catch 吞掉）
 * 4. 网络错误要区分暂时性与致命
 */
class DeviceFlowClient(
    private val config: GithubConfig,
    private val httpClient: OkHttpClient = defaultClient(),
    private val json: Json = defaultJson(),
    private val now: () -> Long = System::currentTimeMillis,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {

    /** 第一步：申请 user_code，展示给用户。*/
    suspend fun requestDeviceCode(): DeviceCodeResponse = withContext(Dispatchers.IO) {
        config.validate()

        val body = FormBody.Builder()
            .add("client_id", config.clientId)
            .add("scope", config.scope)
            .build()

        val request = Request.Builder()
            .url("${config.webBase}/login/device/code")
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .post(body)
            .build()

        val text = execute(request)
        runCatching { json.decodeFromString(DeviceCodeResponse.serializer(), text) }
            .getOrElse {
                val err = runCatching {
                    json.decodeFromString(AccessTokenResponse.serializer(), text)
                }.getOrNull()
                // 绝不能把原始响应体直接抛出：成功的 OAuth 响应里
                // access_token 就在正文前段，泄露即等于公开密钥（§1.1.1）
                throw AuthError.Other(
                    "申请设备码失败：" + (err?.let {
                        "${it.error}: ${it.errorDescription}"
                    } ?: Redact.errorSummary(text))
                )
            }
    }

    /** 第二步：轮询直到拿到 token。返回 (token, scope)。*/
    suspend fun awaitTokenWithScope(
        response: DeviceCodeResponse,
        onPending: (elapsedSec: Int) -> Unit = {},
    ): Pair<String, String?> = withContext(Dispatchers.IO) {
        awaitTokenInternal<Pair<String, String?>>(response, onPending) { it.token to it.scope }
    }

    /** 只关心 token 的便捷重载。*/
    suspend fun awaitToken(
        response: DeviceCodeResponse,
        onPending: (elapsedSec: Int) -> Unit = {},
    ): String = withContext(Dispatchers.IO) {
        awaitTokenInternal<String>(response, onPending) { it.token }
    }

    /**
     * 等令牌，并把刷新信息一起带回来。
     *
     * 登录链路应该用这个而不是 [awaitToken]：只拿 token 字符串会丢掉
     * `refresh_token`，令牌 8 小时到期后就无法续期，用户被强制重登。
     */
    suspend fun awaitTokenFull(
        response: DeviceCodeResponse,
        onPending: (elapsedSec: Int) -> Unit = {},
    ): PollOutcome.Success = withContext(Dispatchers.IO) {
        awaitTokenInternal<PollOutcome.Success>(response, onPending) { it }
    }

    private suspend fun <R> awaitTokenInternal(
        response: DeviceCodeResponse,
        onPending: (elapsedSec: Int) -> Unit,
        map: (PollOutcome.Success) -> R,
    ): R = withContext(Dispatchers.IO) {
        val startAt = now()
        val deadline = startAt + response.expiresInSec * 1000L
        var intervalMs = response.interval.coerceAtLeast(MIN_INTERVAL_SEC) * 1000L
        var slowDownCount = 0
        var consecutiveTransient = 0

        sleeper(intervalMs)

        while (true) {
            coroutineContext.ensureActive()
            if (now() >= deadline) throw AuthError.Expired

            val outcome = try {
                pollOnce(response.deviceCode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthError.Network) {
                // 5xx / 超时 / DNS 失败都是暂时性的：交给下面的连续失败计数处理，
                // 不能直接抛出去，否则一次服务端抖动就会让整个登录失败。
                PollOutcome.Transient(e.message ?: "network")
            } catch (e: AuthError) {
                // BadCredentials / RateLimited / InsufficientScope / Config 属于致命错误
                throw e
            } catch (e: Exception) {
                PollOutcome.Transient(e.message ?: e::class.java.simpleName)
            }

            when (outcome) {
                is PollOutcome.Success -> return@withContext map(outcome)

                PollOutcome.Pending -> {
                    consecutiveTransient = 0
                    onPending(((now() - startAt) / 1000).toInt())
                }

                PollOutcome.Denied -> throw AuthError.Denied
                PollOutcome.Expired -> throw AuthError.Expired
                PollOutcome.AlreadyUsed -> throw AuthError.Other("授权已被使用，请重新登录")

                is PollOutcome.SlowDown -> {
                    consecutiveTransient = 0
                    slowDownCount++
                    val base = outcome.newIntervalSec ?: response.interval
                    intervalMs = base.coerceAtLeast(MIN_INTERVAL_SEC) * 1000L + slowDownCount * 1000L
                }

                is PollOutcome.ConfigError -> throw AuthError.Config(outcome.message)

                is PollOutcome.Transient -> {
                    consecutiveTransient++
                    if (consecutiveTransient >= MAX_TRANSIENT_RETRIES) {
                        throw AuthError.Network(
                            "连续 $MAX_TRANSIENT_RETRIES 次网络失败：${outcome.message}"
                        )
                    }
                }
            }

            val remaining = deadline - now()
            if (remaining <= 0) throw AuthError.Expired
            sleeper(minOf(intervalMs, remaining))
        }
        @Suppress("UNREACHABLE_CODE")
        throw AuthError.Other("unreachable")
    }

    internal suspend fun pollOnce(deviceCode: String): PollOutcome {
        val body = FormBody.Builder()
            .add("client_id", config.clientId)
            .add("device_code", deviceCode)
            .add("grant_type", GRANT_TYPE)
            .build()

        val request = Request.Builder()
            .url("${config.webBase}/login/oauth/access_token")
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .post(body)
            .build()

        val text = execute(request)
        val resp = runCatching {
            json.decodeFromString(AccessTokenResponse.serializer(), text)
        }.getOrElse {
            return PollOutcome.Transient("响应无法解析：${Redact.errorSummary(text)}")
        }

        resp.accessToken?.let {
            // 把刷新信息一并带出去：开启 expiring tokens 的 App 会在这里
            // 拿到 ghr_，后续 401 才能自动续期。没开启时这两个字段是 null，
            // 下游据此判断"这个令牌不需要刷新"。
            return PollOutcome.Success(
                token = it,
                scope = resp.scope,
                refreshToken = resp.refreshToken,
                expiresInSec = resp.expiresInSec,
            )
        }

        return when (resp.error) {
            "authorization_pending" -> PollOutcome.Pending
            "slow_down" -> PollOutcome.SlowDown(resp.interval)
            "expired_token" -> PollOutcome.Expired
            "access_denied" -> PollOutcome.Denied
            "incorrect_client_credentials" -> PollOutcome.ConfigError("client_id 无效")
            "device_flow_disabled" ->
                PollOutcome.ConfigError("该 OAuth App 未启用 Device Flow，请在 App 设置中开启")
            "unsupported_grant_type" -> PollOutcome.ConfigError("grant_type 不被支持")
            "incorrect_device_code" -> PollOutcome.Expired
            else -> PollOutcome.Transient("未知错误：${resp.error ?: Redact.errorSummary(text)}")
        }
    }

    private fun execute(request: Request): String {
        val response = try {
            httpClient.newCall(request).execute()
        } catch (e: UnknownHostException) {
            throw AuthError.Network("无法解析域名，请检查网络或镜像设置", e)
        } catch (e: SocketTimeoutException) {
            throw AuthError.Network("连接超时，请检查网络或镜像设置", e)
        } catch (e: SSLException) {
            throw AuthError.Network("TLS 握手失败（可能是代理/镜像证书问题）", e)
        } catch (e: IOException) {
            throw AuthError.Network("网络错误：${e.message}", e)
        }

        response.use { r ->
            val text = r.body?.string().orEmpty()
            if (r.isSuccessful) return text

            when (r.code) {
                401 -> throw AuthError.BadCredentials()
                403 -> {
                    val remaining = r.header("X-RateLimit-Remaining")
                    if (remaining == "0") throw AuthError.RateLimited()
                    else throw AuthError.InsufficientScope()
                }
                429 -> throw AuthError.RateLimited()
                in 500..599 -> throw AuthError.Network("GitHub 服务端错误 ${r.code}，可稍后重试")
                else -> throw AuthError.Other("HTTP ${r.code}：${Redact.errorSummary(text)}")
            }
        }
    }

    companion object {
        const val USER_AGENT = "GitManager/0.1"
        const val GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
        const val MIN_INTERVAL_SEC = 5
        const val MAX_TRANSIENT_RETRIES = 3

        fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            explicitNulls = false
        }

        /**
         * 默认客户端。
         *
         * dns() 换成 DoH：解决 github.com 被投毒导致的"连接超时"。
         * 不加这个的话，在国内网络下授权登录会永远卡在超时——
         * 而浏览器/WebView 却能打开同一个域名，用户会以为是 App 的 bug。
         */
        fun defaultClient(useDoh: Boolean = true): OkHttpClient =
            OkHttpClient.Builder()
                .apply { if (useDoh) dns(DohDns.INSTANCE) }
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
    }
}
