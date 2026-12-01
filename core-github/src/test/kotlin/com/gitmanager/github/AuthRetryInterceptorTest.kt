package com.gitmanager.github

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * AuthRetryInterceptor 的端到端行为测试。
 *
 * 这些场景在真机上极难复现（要等 8 小时令牌过期），
 * 所以必须在 MockWebServer 上把每条路径都跑一遍。
 */
class AuthRetryInterceptorTest {

    private lateinit var server: MockWebServer
    private lateinit var apiServer: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        apiServer = MockWebServer()
        apiServer.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        runCatching { apiServer.shutdown() }
    }

    /** apiServer = 业务接口；server = 换令牌接口 */
    private fun config() = GithubConfig(
        webBaseUrl = server.url("/").toString().trimEnd('/'),
        apiBaseUrl = apiServer.url("/").toString().trimEnd('/'),
        clientId = "test_client",
    )

    private fun refresher() = TokenRefresher(
        config = config(),
        httpClient = OkHttpClient(),
    )

    private fun client(
        readCreds: () -> TokenRefresher.Credentials,
        save: (TokenRefresher.Outcome.Renewed) -> Boolean = { true },
        r: TokenRefresher = refresher(),
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(AuthRetryInterceptor(r, readCreds, save))
        .build()

    private fun get(c: OkHttpClient, path: String = "/user", token: String = "gho_old") =
        Request.Builder()
            .url(apiServer.url(path))
            .header("Authorization", "Bearer $token")
            .get()
            .build()

    // ---------- 主路径 ----------

    @Test
    fun `401 后自动刷新并用新令牌重试成功`() {
        apiServer.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setBody(
                """{"access_token":"gho_new","expires_in":28800,"refresh_token":"ghr_new"}"""
            ).setHeader("Content-Type", "application/json")
        )
        apiServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"login":"me"}"""))

        var saved: TokenRefresher.Outcome.Renewed? = null
        val c = client(
            readCreds = { TokenRefresher.Credentials("gho_old", "ghr_old") },
            save = { saved = it; true },
        )

        val resp = c.newCall(get(c)).execute()
        assertEquals(200, resp.code)
        resp.close()

        // 必须把新令牌落盘：不落盘则下次刷新用旧 ghr，直接废掉登录态
        assertNotNull(saved)
        assertEquals("gho_new", saved!!.accessToken)
        assertEquals("ghr_new", saved!!.refreshToken)

        // 第二次请求必须带新令牌
        apiServer.takeRequest()  // 第一次 401
        val second = apiServer.takeRequest()
        assertEquals("Bearer gho_new", second.getHeader("Authorization"))
    }

    @Test
    fun `非 401 响应完全不触发刷新`() {
        apiServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val c = client({ TokenRefresher.Credentials("gho_old", "ghr_old") })

        c.newCall(get(c)).execute().close()

        assertEquals("不该请求换令牌接口", 0, server.requestCount)
        assertEquals(1, apiServer.requestCount)
    }

    // ---------- 只重试一次 ----------

    @Test
    fun `重试后仍 401 不再刷新避免死循环`() {
        apiServer.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setBody("""{"access_token":"gho_new","refresh_token":"ghr_new"}""")
                .setHeader("Content-Type", "application/json")
        )
        // 换了新令牌依然 401（例如账号真的被吊销）
        apiServer.enqueue(MockResponse().setResponseCode(401))

        val c = client({ TokenRefresher.Credentials("gho_old", "ghr_old") })

        val resp = c.newCall(get(c)).execute()
        assertEquals(401, resp.code)
        resp.close()

        // 关键：只允许刷一次。若无限重试会把认证接口打满并栈溢出
        assertEquals("只允许刷新一次", 1, server.requestCount)
        assertEquals(2, apiServer.requestCount)
    }

    @Test
    fun `请求没带 Authorization 时不刷新`() {
        apiServer.enqueue(MockResponse().setResponseCode(401))

        val c = client({ TokenRefresher.Credentials("gho_old", "ghr_old") })
        val req = Request.Builder().url(apiServer.url("/public")).get().build()

        val resp = c.newCall(req).execute()
        assertEquals(401, resp.code)
        resp.close()
        assertEquals(0, server.requestCount)
    }

    // ---------- 刷新失败的分支 ----------

    @Test
    fun `刷新令牌失效时原样返回 401 让上层报重新登录`() {
        apiServer.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setBody("""{"error":"bad_refresh_token"}""")
                .setHeader("Content-Type", "application/json")
        )

        var saveCalled = false
        val c = client(
            readCreds = { TokenRefresher.Credentials("gho_old", "ghr_old") },
            save = { saveCalled = true; true },
        )

        val resp = c.newCall(get(c)).execute()
        // 必须是 401：上层据此转成 BadCredentials("Token 已失效，请重新登录")
        assertEquals(401, resp.code)
        resp.close()

        assertFalse("刷新失败不该写入", saveCalled)
        // 不该额外重发业务请求（原 401 已经拿在手里）
        assertEquals(1, apiServer.requestCount)
    }

    @Test
    fun `网络故障导致刷新失败时保留 401 不误判登录态`() {
        apiServer.enqueue(MockResponse().setResponseCode(401))
        server.shutdown()  // 模拟断网

        val c = client({ TokenRefresher.Credentials("gho_old", "ghr_old") })
        val resp = c.newCall(get(c)).execute()
        assertEquals(401, resp.code)
        resp.close()
    }

    // ---------- 账号切换 ----------

    @Test
    fun `刷新期间账号已切换则放弃写入但请求仍成功`() {
        apiServer.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            MockResponse().setBody("""{"access_token":"gho_new","refresh_token":"ghr_new"}""")
                .setHeader("Content-Type", "application/json")
        )
        apiServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        var saveAttempted = false
        val c = client(
            readCreds = { TokenRefresher.Credentials("gho_old", "ghr_old") },
            // 模拟 TokenStore 发现 login 变了，拒绝写入
            save = { saveAttempted = true; false },
        )

        val resp = c.newCall(get(c)).execute()
        // 写不进去不影响这次请求本身
        assertEquals(200, resp.code)
        resp.close()
        assertTrue("应当尝试过保存（由 TokenStore 决定是否接受）", saveAttempted)
    }

    // ---------- 并发 ----------

    @Test
    fun `并发多个 401 只刷新一次`() {
        // 4 个业务请求全部 401
        repeat(4) { apiServer.enqueue(MockResponse().setResponseCode(401)) }
        repeat(4) { apiServer.enqueue(MockResponse().setResponseCode(200).setBody("{}")) }

        server.enqueue(
            MockResponse().setBody(
                """{"access_token":"gho_new","refresh_token":"ghr_new","expires_in":28800}"""
            ).setHeader("Content-Type", "application/json")
                .setBodyDelay(120, java.util.concurrent.TimeUnit.MILLISECONDS)
        )

        val saveCount = AtomicInteger()
        // 共享一个 refresher：锁在它身上，这是去重的前提
        val r = refresher()
        val storedAccess = java.util.concurrent.atomic.AtomicReference("gho_old")
        val storedRefresh = java.util.concurrent.atomic.AtomicReference<String?>("ghr_old")

        val c = client(
            readCreds = {
                TokenRefresher.Credentials(storedAccess.get(), storedRefresh.get())
            },
            save = {
                storedAccess.set(it.accessToken)
                storedRefresh.set(it.refreshToken)
                saveCount.incrementAndGet()
                true
            },
            r = r,
        )

        val threads = (1..4).map {
            Thread {
                runCatching { c.newCall(get(c, "/user?i=$it")).execute().close() }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        assertEquals("并发只能刷新一次", 1, server.requestCount)
        assertEquals("只能落盘一次", 1, saveCount.get())
    }

    // ---------- 一次性请求体 ----------

    @Test
    fun `不可重放的请求体不重试`() {
        apiServer.enqueue(MockResponse().setResponseCode(401))

        val c = client({ TokenRefresher.Credentials("gho_old", "ghr_old") })
        val oneShot = object : okhttp3.RequestBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun writeTo(sink: okio.BufferedSink) {
                sink.writeUtf8("{}")
            }
            override fun isOneShot() = true
        }

        val req = Request.Builder()
            .url(apiServer.url("/upload"))
            .header("Authorization", "Bearer gho_old")
            .post(oneShot)
            .build()

        val resp = c.newCall(req).execute()
        assertEquals(401, resp.code)
        resp.close()
        // 重放会发出空 body（流已消费），宁可失败也不能提交脏数据
        assertEquals("不该刷新", 0, server.requestCount)
    }
}
