package com.gitmanager.github

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * `/rate_limit` 的解析。
 *
 * 这里有个特别坑的地方：`RateLimitInfo` 的所有字段都有默认值，
 * 所以**字段名写错不会报错**，只会静默返回 0/0/0。
 * 界面上就表现为"额度显示 0 / 0"，看起来像额度用完了。
 * 所以必须用真实响应结构验证。
 */
class RateLimitDetailTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(): GithubApiClient {
        val base = server.url("/").toString().trimEnd('/')
        return GithubApiClient(
            config = GithubConfig(
                webBaseUrl = base, apiBaseUrl = base, uploadsBaseUrl = base, clientId = "x",
            ),
            tokenProvider = { "gho_test" },
            httpClient = OkHttpClient(),
        )
    }

    @Test
    fun `完整解析 core 与 search`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "resources": {
                    "core": {"limit":5000,"remaining":4823,"reset":1700003600,"used":177},
                    "search": {"limit":30,"remaining":27,"reset":1700000600,"used":3},
                    "graphql": {"limit":5000,"remaining":5000,"reset":1700003600,"used":0}
                  },
                  "rate": {"limit":5000,"remaining":4823,"reset":1700003600,"used":177}
                }
                """.trimIndent()
            )
        )
        val d = api().rateLimitDetail()
        assertEquals("core remaining 解析错了会静默变 0", 4823, d.core.remaining)
        assertEquals(5000, d.core.limit)
        assertEquals("reset 缺了就没法显示'还有多久'", 1700003600L, d.core.reset)
        // 搜索额度是独立池，必须单独取到，不能拿 core 顶上
        assertEquals(27, d.search.remaining)
        assertEquals(30, d.search.limit)
    }

    @Test
    fun `缺 search 字段时不崩溃`() = runBlocking {
        // 某些镜像/代理可能只回 core，这不能导致整个页崩掉
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"resources":{"core":{"limit":60,"remaining":12,"reset":1700000600}}}"""
            )
        )
        val d = api().rateLimitDetail()
        assertEquals(12, d.core.remaining)
        assertEquals(0, d.search.limit)
    }

    @Test
    fun `未登录的 60 次额度也能正确显示`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"resources":{"core":{"limit":60,"remaining":0,"reset":1700000600}}}"""
            )
        )
        val d = api().rateLimitDetail()
        assertEquals(60, d.core.limit)
        assertEquals(0, d.core.remaining)
    }
}
