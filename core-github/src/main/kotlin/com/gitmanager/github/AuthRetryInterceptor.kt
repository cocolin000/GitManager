package com.gitmanager.github

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * 遇到 401 时自动用 refresh_token 换新令牌，然后**原样重发一次**请求。
 *
 * # 为什么做成 Interceptor 而不是改每个 API 方法
 *
 * 401 的抛出点有 5 处（GithubApi 的 request/postJson/patchJson/delete、
 * RepoDetailApi、IssueApi），客户端构造点又有 7 处。逐点改造的话，
 * 只要漏掉一处，那个接口就会在令牌过期后直接报"请重新登录" ——
 * 而漏掉的地方往往是低频接口，测试时根本发现不了。
 *
 * 放在 Interceptor 层则是**一处改造覆盖全部**：谁用这个 OkHttpClient，
 * 谁就自动具备续期能力。
 *
 * # 为什么用 runBlocking
 *
 * [Interceptor] 是同步接口，而刷新是 suspend。[TokenRefresher] 内部用
 * Mutex 做并发去重，必须能挂起等待。
 *
 * 这里 runBlocking 是安全的：
 *  - OkHttp 在**自己的后台线程池**里调用 Interceptor，不是主线程
 *  - 运行期没有外部 job 需要调度，不存在主线程被占用导致的经典死锁
 *  - 刷新请求本身受 OkHttp 超时约束，不会无限阻塞
 *
 * # 关键行为
 *
 * - **只重试一次**：重试时打标记，避免刷新后仍 401 导致无限循环
 * - 刷新失败时**原样返回那个 401**，不在这里抛异常：
 *   上层既有的 `401 -> BadCredentials("Token 已失效，请重新登录")`
 *   逻辑完全不变，用户看到的错误也与之前一致
 * - 请求体必须可重放：`isOneShot()` 的请求不重试，否则会发出空 body
 */
class AuthRetryInterceptor(
    private val refresher: TokenRefresher,
    private val readCredentials: () -> TokenRefresher.Credentials,
    /**
     * 把刷新结果落盘。返回 false 表示账号已切换、不该写入。
     * 由 App 层用 TokenStore 实现。
     */
    private val saveCredentials: (TokenRefresher.Outcome.Renewed) -> Boolean,
    private val log: (String) -> Unit = {},
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)

        if (response.code != 401) return response

        // 已经重试过还是 401：说明换来的令牌也不好使，别再循环
        if (request.header(HEADER_RETRIED) != null) {
            log("重试后仍 401，放弃刷新")
            return response
        }

        // 一次性请求体（流式上传等）无法重放，重试会发出空 body
        val body = request.body
        if (body != null && body.isOneShot()) {
            log("请求体不可重放，跳过刷新重试")
            return response
        }

        // 本次请求实际用的令牌：刷新器拿它和存储比对，
        // 判断是不是已经有别的协程刷新过了
        val usedToken = request.header("Authorization")
            ?.removePrefix("Bearer ")
            ?.trim()
            .orEmpty()

        if (usedToken.isEmpty()) {
            // 没带凭据的请求（例如查公开仓库的更新）与登录态无关
            return response
        }

        val outcome = try {
            runBlocking { refresher.refresh(usedToken, readCredentials) }
        } catch (e: Exception) {
            log("刷新令牌异常：${e.message}")
            return response
        }

        val newToken = when (outcome) {
            is TokenRefresher.Outcome.Renewed -> {
                if (!saveCredentials(outcome)) {
                    // 账号在这期间被切走了：结果不能写，
                    // 但本次请求仍可用新令牌完成，不影响正确性
                    log("账号已切换，丢弃本次刷新结果")
                }
                outcome.accessToken
            }

            is TokenRefresher.Outcome.AlreadyRenewed -> {
                log("并发请求已由其他协程完成刷新")
                outcome.accessToken
            }

            // 下面两类都**原样返回原 401**：上层照常转成"请重新登录"。
            // 不关闭 response 再重发，否则要多一次网络往返。
            is TokenRefresher.Outcome.MustRelogin -> {
                log("刷新令牌失效：${outcome.reason}")
                return response
            }

            is TokenRefresher.Outcome.Retryable -> {
                log("刷新暂时失败：${outcome.reason}")
                return response
            }
        }

        // 要发新请求了，必须先关掉旧响应，否则连接一直挂着，
        // 并发场景下会把连接池耗光
        response.close()

        return chain.proceed(
            request.newBuilder()
                .header("Authorization", "Bearer $newToken")
                .header(HEADER_RETRIED, "1")
                .build()
        )
    }

    companion object {
        /**
         * 重试标记头。
         *
         * 用显式标记而不是 OkHttp 的 `priorResponse` 判断：后者在
         * Interceptor 里的语义不够直观（同步/异步路径不同），
         * 一个自定义头最不容易出错。它只是内部标记，不会被服务端使用。
         */
        const val HEADER_RETRIED = "X-GM-Auth-Retried"
    }
}
