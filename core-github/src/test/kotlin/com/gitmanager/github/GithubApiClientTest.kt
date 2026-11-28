package com.gitmanager.github

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class GithubApiClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(token: String? = "gho_test"): GithubApiClient {
        val base = server.url("/").toString().trimEnd('/')
        return GithubApiClient(
            config = GithubConfig(webBaseUrl = base, apiBaseUrl = base, clientId = "x"),
            tokenProvider = { token },
            httpClient = OkHttpClient(),
        )
    }

    @Test
    fun getCurrentUser_sends_bearer_and_parses() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"login":"octocat","id":1,"name":"The Cat","public_repos":8}"""
            )
        )

        val u = api().getCurrentUser()

        assertEquals("octocat", u.login)
        assertEquals(8, u.publicRepos)

        val req = server.takeRequest()
        assertEquals("Bearer gho_test", req.getHeader("Authorization"))
        assertEquals("application/vnd.github+json", req.getHeader("Accept"))
        assertEquals("2022-11-28", req.getHeader("X-GitHub-Api-Version"))
    }

    @Test
    fun no_token_fails_without_network() = runBlocking {
        try {
            api(token = null).getCurrentUser()
            fail()
        } catch (e: AuthError.BadCredentials) {
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun listMyRepos_parses_list_and_builds_query() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """[{"id":1,"name":"r1","full_name":"me/r1","private":true,
                    "stargazers_count":3,"default_branch":"main",
                    "owner":{"login":"me"}},
                   {"id":2,"name":"r2","full_name":"me/r2","private":false}]"""
            )
        )

        val repos = api().listMyRepos(page = 2, perPage = 50)

        assertEquals(2, repos.size)
        assertTrue(repos[0].private)
        assertEquals("main", repos[0].defaultBranch)
        assertEquals("me", repos[0].owner?.login)

        val path = server.takeRequest().path.orEmpty()
        assertTrue("应带分页参数：$path", path.contains("page=2"))
        assertTrue("应带 per_page：$path", path.contains("per_page=50"))
        assertTrue("应带 affiliation：$path", path.contains("affiliation="))
    }

    @Test
    fun http401_maps_to_BadCredentials_with_relogin_hint() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            api().getCurrentUser()
            fail()
        } catch (e: AuthError.BadCredentials) {
            assertTrue("401 应提示重新登录，实际：${e.message}",
                e.message.contains("重新登录"))
        }
    }

    @Test
    fun http403_zero_remaining_is_RateLimited_not_scope_error() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .addHeader("X-RateLimit-Remaining", "0")
                .addHeader("X-RateLimit-Reset", "1795762496")
                .setBody("""{"message":"API rate limit exceeded"}""")
        )
        try {
            api().getCurrentUser()
            fail()
        } catch (e: AuthError.RateLimited) {
            assertTrue("限流提示应含重置时间，实际：${e.message}",
                e.message.contains("重置"))
        }
    }

    @Test
    fun http403_with_remaining_is_InsufficientScope() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .addHeader("X-RateLimit-Remaining", "4999")
                .setBody("""{"message":"Resource not accessible"}""")
        )
        try {
            api().getCurrentUser()
            fail()
        } catch (e: AuthError.InsufficientScope) {
        }
    }

    @Test
    fun http404_maps_to_clear_message() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        try {
            api().getCurrentUser()
            fail()
        } catch (e: AuthError.Other) {
            assertTrue(e.message.contains("不存在"))
        }
    }

    @Test
    fun http500_maps_to_Network_error() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        try {
            api().getCurrentUser()
            fail()
        } catch (e: AuthError.Network) {
        }
    }

    @Test
    fun malformed_json_gives_parse_error_not_crash() = runBlocking {
        server.enqueue(MockResponse().setBody("<html>not json</html>"))
        try {
            api().getCurrentUser()
            fail()
        } catch (e: AuthError.Other) {
            assertTrue("应提示解析失败，实际：${e.message}",
                e.message.contains("解析失败"))
        }
    }

    @Test
    fun rateLimit_parses_nested_core() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"resources":{"core":{"limit":5000,"remaining":4321,"reset":1},
                   "search":{"limit":30,"remaining":30,"reset":1}},"rate":{}}"""
            )
        )
        val info = api().rateLimit()
        assertEquals(4321, info.remaining)
        assertEquals(5000, info.limit)
    }

    @Test
    fun searchRepos_scopes_to_current_user_and_encodes_query() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"total_count":1,"items":[]}"""))
        api().searchRepos("my repo")
        val path = server.takeRequest().path.orEmpty()
        assertTrue("查询要限定当前用户：$path", path.contains("user%3A%40me"))
        assertTrue("空格要编码：$path", path.contains("my+repo"))
    }
}
