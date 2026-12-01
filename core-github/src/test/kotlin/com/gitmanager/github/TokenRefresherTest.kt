package com.gitmanager.github

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * TokenRefresher 的行为测试。
 *
 * 重点覆盖三个"写错不会立刻报错、只在特定时机炸"的地方：
 *  1. refresh_token 一次一换，必须把新的带出来
 *  2. 并发只刷一次（否则旧 ghr 撞 bad_refresh_token，把登录态搞废）
 *  3. 错误分类 —— 网络问题绝不能销毁凭据
 */
class TokenRefresherTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun config() = GithubConfig(
        webBaseUrl = server.url("/").toString().trimEnd('/'),
        apiBaseUrl = server.url("/").toString().trimEnd('/'),
        clientId = "test_client",
    )

    private fun refresher(nowMs: Long = 1_000_000L) = TokenRefresher(
        config = config(),
        httpClient = OkHttpClient(),
        now = { nowMs },
    )

    private fun creds(
        access: String? = "gho_old",
        refresh: String? = "ghr_old",
    ) = TokenRefresher.Credentials(access, refresh)

    // ---------- 成功路径 ----------

    @Test
    fun `刷新成功返回新的 token 与 refresh_token`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                {"access_token":"gho_new","token_type":"bearer",
                 "scope":"repo","expires_in":28800,
                 "refresh_token":"ghr_new","refresh_token_expires_in":15897600}
                """.trimIndent()
            ).setHeader("Content-Type", "application/json")
        )

        val r = refresher(nowMs = 1_000_000L)
        val outcome = r.refresh("gho_old") { creds() }

        assertTrue("应刷新成功，实际 $outcome", outcome is TokenRefresher.Outcome.Renewed)
        val renewed = outcome as TokenRefresher.Outcome.Renewed
        assertEquals("gho_new", renewed.accessToken)
        // 这一条是关键：新的 refresh_token 必须带出来，否则下次刷新必挂
        assertEquals("ghr_new", renewed.refreshToken)
        // expiresAt 必须是绝对时刻而非 expires_in 原值
        assertEquals(1_000_000L + 28_800_000L, renewed.expiresAt)

        // 请求体必须带正确的 grant_type 与 refresh_token，
        // 且**不能**带 client_secret（Device Flow 不需要，客户端也不该有）
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("grant_type=refresh_token"))
        assertTrue(body.contains("refresh_token=ghr_old"))
        assertTrue(body.contains("client_id=test_client"))
        assertTrue("绝不能发送 client_secret", !body.contains("client_secret"))
    }

    @Test
    fun `响应未给新 refresh_token 时保留旧的`() = runBlocking {
        // 极少数情况下 GitHub 可能不下发新 ghr；
        // 此时若清掉会永久失去刷新能力
        server.enqueue(
            MockResponse().setBody("""{"access_token":"gho_new","expires_in":28800}""")
                .setHeader("Content-Type", "application/json")
        )

        val outcome = refresher().refresh("gho_old") { creds() }
        val renewed = outcome as TokenRefresher.Outcome.Renewed
        assertEquals("gho_new", renewed.accessToken)
        assertEquals("ghr_old", renewed.refreshToken)
    }

    @Test
    fun `expires_in 缺失时 expiresAt 为 0 表示未知`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"access_token":"gho_new"}""")
                .setHeader("Content-Type", "application/json")
        )
        val renewed = refresher().refresh("gho_old") { creds() }
            as TokenRefresher.Outcome.Renewed
        assertEquals(0L, renewed.expiresAt)
    }

    // ---------- 并发去重 ----------

    @Test
    fun `并发多个 401 只发一次刷新请求`() = runBlocking {
        // 第一次刷新慢一点，让并发窗口真实存在
        server.enqueue(
            MockResponse().setBody(
                """{"access_token":"gho_new","expires_in":28800,"refresh_token":"ghr_new"}"""
            ).setHeader("Content-Type", "application/json")
                .setBodyDelay(150, java.util.concurrent.TimeUnit.MILLISECONDS)
        )

        val r = refresher()
        // 模拟"存储"：刷新成功后才更新
        var storedAccess = "gho_old"
        var storedRefresh: String? = "ghr_old"

        val outcomes = (1..5).map {
            async {
                r.refresh("gho_old") {
                    TokenRefresher.Credentials(storedAccess, storedRefresh)
                }.also { o ->
                    if (o is TokenRefresher.Outcome.Renewed) {
                        synchronized(this@TokenRefresherTest) {
                            storedAccess = o.accessToken
                            storedRefresh = o.refreshToken
                        }
                    }
                }
            }
        }.awaitAll()

        // 只允许发生一次真实刷新：server 收到的请求数必须是 1。
        // 若为 5，则后 4 个会拿已作废的 ghr 去刷 → bad_refresh_token
        assertEquals("并发刷新必须去重", 1, server.requestCount)

        val renewed = outcomes.count { it is TokenRefresher.Outcome.Renewed }
        val already = outcomes.count { it is TokenRefresher.Outcome.AlreadyRenewed }
        assertEquals(1, renewed)
        assertEquals(4, already)

        // 所有协程最终拿到的都必须是新令牌
        outcomes.forEach {
            val t = when (it) {
                is TokenRefresher.Outcome.Renewed -> it.accessToken
                is TokenRefresher.Outcome.AlreadyRenewed -> it.accessToken
                else -> null
            }
            assertEquals("gho_new", t)
        }
    }

    @Test
    fun `落盘有延迟时并发仍只刷新一次`() = runBlocking {
        // 复现真实窗口：刷新成功后调用方还没落盘，另一个协程就进了锁。
        // 少了 lastSwap 映射的话，这里会拿作废的 ghr 再刷一次，
        // 拿到 bad_refresh_token，把登录态直接搞废
        server.enqueue(
            MockResponse().setBody(
                """{"access_token":"gho_new","expires_in":28800,"refresh_token":"ghr_new"}"""
            ).setHeader("Content-Type", "application/json")
        )
        server.enqueue(
            MockResponse().setBody("""{"error":"bad_refresh_token"}""")
                .setHeader("Content-Type", "application/json")
        )

        val r = refresher()
        // 刻意让"存储"永远停留在旧值，模拟落盘延迟
        val stale = { TokenRefresher.Credentials("gho_old", "ghr_old") }

        val first = r.refresh("gho_old", stale)
        assertTrue(first is TokenRefresher.Outcome.Renewed)

        // 第二个协程：存储里仍是 gho_old（还没落盘）
        val second = r.refresh("gho_old", stale)

        assertEquals("不该发出第二次刷新请求", 1, server.requestCount)
        assertTrue(
            "应识别为已刷新并复用新令牌，实际 $second",
            second is TokenRefresher.Outcome.AlreadyRenewed
        )
        assertEquals(
            "gho_new",
            (second as TokenRefresher.Outcome.AlreadyRenewed).accessToken
        )
    }

    @Test
    fun `存储令牌已被别人换过时直接复用不再请求`() = runBlocking {
        var storedAccess = "gho_already_new"
        val r = refresher()

        val outcome = r.refresh("gho_old") {
            TokenRefresher.Credentials(storedAccess, "ghr_old")
        }

        assertTrue(outcome is TokenRefresher.Outcome.AlreadyRenewed)
        assertEquals("gho_already_new", (outcome as TokenRefresher.Outcome.AlreadyRenewed).accessToken)
        assertEquals("不该发出任何请求", 0, server.requestCount)
    }

    // ---------- 失败分类 ----------

    @Test
    fun `bad_refresh_token 判为必须重新登录`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"error":"bad_refresh_token","error_description":"The refresh token passed is incorrect or expired."}"""
            ).setHeader("Content-Type", "application/json")
        )

        val outcome = refresher().refresh("gho_old") { creds() }
        assertTrue(
            "刷新令牌作废必须归为 MustRelogin，实际 $outcome",
            outcome is TokenRefresher.Outcome.MustRelogin
        )
    }

    @Test
    fun `invalid_grant 同样判为必须重新登录`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"error":"invalid_grant"}""")
                .setHeader("Content-Type", "application/json")
        )
        val outcome = refresher().refresh("gho_old") { creds() }
        assertTrue(outcome is TokenRefresher.Outcome.MustRelogin)
    }

    @Test
    fun `服务端 5xx 判为可重试而非凭据失效`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(502).setBody("bad gateway"))
        val outcome = refresher().refresh("gho_old") { creds() }
        assertTrue(
            "5xx 是服务端故障，不能逼用户重登，实际 $outcome",
            outcome is TokenRefresher.Outcome.Retryable
        )
    }

    @Test
    fun `429 判为可重试`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429))
        val outcome = refresher().refresh("gho_old") { creds() }
        assertTrue(outcome is TokenRefresher.Outcome.Retryable)
    }

    @Test
    fun `连接不上服务器判为可重试且不销毁凭据`() = runBlocking {
        // 关掉 server 模拟断网
        server.shutdown()

        val outcome = refresher().refresh("gho_old") { creds() }
        assertTrue(
            "网络错误必须可重试 —— 断网就销毁 refresh_token 是明确的 bug，实际 $outcome",
            outcome is TokenRefresher.Outcome.Retryable
        )
    }

    @Test
    fun `没有 refresh_token 时要求重新登录`() = runBlocking {
        val outcome = refresher().refresh("gho_old") { creds(refresh = null) }
        assertTrue(outcome is TokenRefresher.Outcome.MustRelogin)
        assertEquals("不该发请求", 0, server.requestCount)
    }

    @Test
    fun `空白 refresh_token 视同没有`() = runBlocking {
        val outcome = refresher().refresh("gho_old") { creds(refresh = "   ") }
        assertTrue(outcome is TokenRefresher.Outcome.MustRelogin)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `响应体没有 access_token 判为可重试`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"scope":"repo"}""")
                .setHeader("Content-Type", "application/json")
        )
        val outcome = refresher().refresh("gho_old") { creds() }
        assertTrue(outcome is TokenRefresher.Outcome.Retryable)
    }

    @Test
    fun `无法解析的响应判为可重试`() = runBlocking {
        server.enqueue(MockResponse().setBody("<html>oops</html>"))
        val outcome = refresher().refresh("gho_old") { creds() }
        assertTrue(outcome is TokenRefresher.Outcome.Retryable)
    }

    @Test
    fun `错误消息不包含响应原文以防泄漏`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""{"access_token":"gho_SECRET_LEAK"}""")
        )
        val outcome = refresher().refresh("gho_old") { creds() }
        val msg = when (outcome) {
            is TokenRefresher.Outcome.MustRelogin -> outcome.reason
            is TokenRefresher.Outcome.Retryable -> outcome.reason
            else -> ""
        }
        assertTrue("错误消息不能带出响应体：$msg", !msg.contains("SECRET_LEAK"))
    }

    // ---------- 请求目标 ----------

    @Test
    fun `刷新请求打到 github_com 而非 api 域名`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"access_token":"gho_new","expires_in":1}""")
                .setHeader("Content-Type", "application/json")
        )
        refresher().refresh("gho_old") { creds() }

        val req = server.takeRequest()
        // 换令牌在 webBase 的 /login/oauth/access_token，
        // 走错域名会表现成"刷新总是超时"
        assertEquals("/login/oauth/access_token", req.path)
        assertEquals("POST", req.method)
    }
}
