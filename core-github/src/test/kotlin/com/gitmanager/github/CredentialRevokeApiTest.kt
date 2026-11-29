package com.gitmanager.github

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 吊销接口的请求构造。
 *
 * 这个端点有两个"错了就整个功能报废"的硬约束，都必须验：
 *
 * 1. **不能带 Authorization 头**。带了 GitHub 一律回 403，
 *    而 GithubApiClient 的每个请求都会自动加这个头 —— 复用必挂。
 *
 * 2. **请求体字段是 credentials（复数）且必须是数组**。
 *    网上大量示例写成 {"credential": "..."}，实测返回 422。
 *
 * 这两点都无法从返回码反推（202 也可能是脏数据），所以直接断言请求本身。
 */
class CredentialRevokeApiTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(): CredentialRevokeApi {
        val base = server.url("/").toString().trimEnd('/')
        return CredentialRevokeApi(
            config = GithubConfig(
                webBaseUrl = base, apiBaseUrl = base, uploadsBaseUrl = base, clientId = "x",
            ),
            httpClient = OkHttpClient(),
        )
    }

    @Test
    fun `绝不携带 Authorization 头`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202))
        api().revoke("ghp_test123")

        val req = server.takeRequest()
        // 这是本类存在的最重要理由：带了这个头就是 403，功能直接不可用
        assertNull(
            "该端点只接受未认证请求，带 Authorization 会 403",
            req.getHeader("Authorization"),
        )
    }

    @Test
    fun `请求体是 credentials 数组`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202))
        api().revoke("ghp_test123")

        val body = server.takeRequest().body.readUtf8()
        assertTrue("字段名必须是复数 credentials，写成 credential 会 422", body.contains("\"credentials\""))
        assertTrue("必须是数组，不是裸字符串", body.contains("[\"ghp_test123\"]"))
    }

    @Test
    fun `批量吊销一次发出全部 token`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202))
        api().revokeAll(listOf("ghp_a", "github_pat_b"))

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("ghp_a"))
        assertTrue(body.contains("github_pat_b"))
    }

    @Test
    fun `202 视为受理`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202))
        assertEquals(
            CredentialRevokeApi.Result.Accepted,
            api().revoke("ghp_test123"),
        )
    }

    @Test
    fun `422 区分成拒绝而不是网络错误`() = runBlocking {
        // 422 的官方含义包含"该端点被刷爆"（限流），
        // 所以不能当作 token 格式错误
        server.enqueue(MockResponse().setResponseCode(422))
        val r = api().revoke("ghp_test123")
        assertTrue(r is CredentialRevokeApi.Result.Rejected)
        assertEquals(422, (r as CredentialRevokeApi.Result.Rejected).code)
    }

    @Test
    fun `空 token 不发请求`() = runBlocking {
        // 直接返回成功：没有要吊销的东西，语义上不必报错
        assertEquals(
            CredentialRevokeApi.Result.Accepted,
            api().revoke("   "),
        )
        assertEquals("不该发出任何请求", 0, server.requestCount)
    }

    @Test
    fun `token 中的引号被正确转义`() = runBlocking {
        // 畸形 token 不能破坏 JSON 结构（否则请求体非法，整批失败）
        server.enqueue(MockResponse().setResponseCode(202))
        api().revoke("""ghp_we"ird""")

        val body = server.takeRequest().body.readUtf8()
        assertTrue("引号必须转义", body.contains("""ghp_we\"ird"""))
    }

    @Test
    fun `网络异常归为 Unreachable`() = runBlocking {
        server.shutdown()
        val r = api().revoke("ghp_test123")
        assertTrue(
            "网络问题要与服务端拒绝区分开：前者可重试",
            r is CredentialRevokeApi.Result.Unreachable,
        )
    }
}
