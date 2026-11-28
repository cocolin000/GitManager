package com.gitmanager.github

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class RepoDetailApiTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer(); server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(token: String? = "gho_t"): RepoDetailApi {
        val base = server.url("/").toString().trimEnd('/')
        return RepoDetailApi(
            config = GithubConfig(webBaseUrl = base, apiBaseUrl = base, clientId = "x"),
            tokenProvider = { token },
            httpClient = OkHttpClient(),
        )
    }

    @Test
    fun branches_parses_list() = runBlocking {
        server.enqueue(MockResponse().setBody(
            """[{"name":"main","protected":true,"commit":{"sha":"abc123"}},
               {"name":"dev","commit":{"sha":"def456"}}]"""
        ))
        val b = api().branches("me", "proj")
        assertEquals(2, b.size)
        assertEquals("main", b[0].name)
        assertTrue(b[0].protected)
        assertEquals("abc123", b[0].commit?.sha)
        assertTrue(server.takeRequest().path!!.contains("/repos/me/proj/branches"))
    }

    @Test
    fun branches_empty_is_not_error() = runBlocking {
        server.enqueue(MockResponse().setBody("[]"))
        assertEquals(0, api().branches("me", "empty").size)
    }

    @Test
    fun commits_parses_and_extracts_summary() = runBlocking {
        server.enqueue(MockResponse().setBody(
            """[{"sha":"h1","html_url":"https://github.com/me/p/commit/h1",
                 "commit":{"message":"fix: 修复登录超时\n\n详细说明...",
                           "author":{"name":"张三","date":"2024-01-01T00:00:00Z"}},
                 "author":{"login":"zhangsan"}}]"""
        ))
        val c = api().commits("me", "p")
        assertEquals(1, c.size)
        assertEquals("fix: 修复登录超时", c[0].summary)
        assertEquals("zhangsan", c[0].authorName)
        assertEquals("https://github.com/me/p/commit/h1", c[0].htmlUrl)
    }

    @Test
    fun commit_without_github_account_falls_back_to_git_author() = runBlocking {
        server.enqueue(MockResponse().setBody(
            """[{"sha":"h1","commit":{"message":"init",
                 "author":{"name":"未绑定账号","date":"2024-01-01T00:00:00Z"}}}]"""
        ))
        assertEquals("未绑定账号", api().commits("me","p")[0].authorName)
    }

    @Test
    fun commit_with_empty_message_is_safe() = runBlocking {
        server.enqueue(MockResponse().setBody("""[{"sha":"h1"}]"""))
        assertEquals("(no message)", api().commits("me","p")[0].summary)
    }

    @Test
    fun commits_with_branch_encodes_sha_param() = runBlocking {
        server.enqueue(MockResponse().setBody("[]"))
        api().commits("me", "p", branch = "feature/my branch")
        val p = server.takeRequest().path!!
        assertTrue("分支名要 URL 编码：$p", p.contains("sha=feature%2Fmy+branch"))
    }

    @Test
    fun readme_returns_raw_text() = runBlocking {
        server.enqueue(MockResponse().setBody("# Hello\n\n这是 README"))
        val r = api().readme("me", "p")
        assertEquals("# Hello\n\n这是 README", r)
        assertEquals(
            "要 raw 格式，否则拿到 base64 JSON",
            "application/vnd.github.raw+json",
            server.takeRequest().getHeader("Accept")
        )
    }

    @Test
    fun readme_404_means_no_readme_not_an_error() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        // 关键：仓库没有 README 是常态，必须返回 null 而非抛异常
        assertNull(api().readme("me", "p"))
    }

    @Test
    fun readme_401_still_raises_auth_error() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            api().readme("me", "p"); fail()
        } catch (e: AuthError.BadCredentials) {}
    }

    @Test
    fun branches_401_raises_badcredentials() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            api().branches("me","p"); fail()
        } catch (e: AuthError.BadCredentials) {}
    }

    @Test
    fun branches_403_rate_limited_message() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403)
            .setBody("""{"message":"API rate limit exceeded"}"""))
        try {
            api().branches("me","p"); fail()
        } catch (e: AuthError.RateLimited) {}
    }

    @Test
    fun no_token_fails_without_request() = runBlocking {
        try {
            api(token = null).branches("me","p"); fail()
        } catch (e: AuthError.BadCredentials) {}
        assertEquals(0, server.requestCount)
    }

    @Test
    fun malformed_json_gives_parse_error() = runBlocking {
        server.enqueue(MockResponse().setBody("<html>oops</html>"))
        try {
            api().branches("me","p"); fail()
        } catch (e: AuthError.Other) {
            assertTrue(e.message.contains("解析失败"))
        }
    }
}
