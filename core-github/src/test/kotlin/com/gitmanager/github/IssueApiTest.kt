package com.gitmanager.github

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Issue 接口的请求构造与响应解析。
 *
 * 这里最要紧的一条：GitHub 的 `/issues` **同时返回 PR**。
 * 不测这个，列表里混进 PR 是必然的，而它在界面上看起来"只是多了一条
 * 奇怪的记录"，很难联想到是接口语义问题。
 */
class IssueApiTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(): IssueApi {
        val base = server.url("/").toString().trimEnd('/')
        return IssueApi(
            config = GithubConfig(
                webBaseUrl = base,
                apiBaseUrl = base,
                uploadsBaseUrl = base,
                clientId = "x",
            ),
            tokenProvider = { "gho_test" },
            httpClient = OkHttpClient(),
        )
    }

    private val issueJson = """
        [{"id":1,"number":7,"title":"崩溃","body":"正文","state":"open",
          "comments":2,"user":{"login":"alice"},
          "labels":[{"name":"bug","color":"f00"}]},
         {"id":2,"number":8,"title":"一个PR","state":"open","comments":0,
          "pull_request":{"url":"https://x"}}]
    """.trimIndent()

    @Test
    fun `列表过滤掉 pull request`() = runBlocking {
        server.enqueue(MockResponse().setBody(issueJson).setResponseCode(200))
        val list = api().list("o", "r")
        assertEquals("PR 必须被过滤掉", 1, list.size)
        assertEquals(7, list[0].number)
        assertEquals("崩溃", list[0].title)
        assertEquals(2, list[0].commentCount)
        assertEquals("alice", list[0].user?.login)
    }

    @Test
    fun `需要时可以保留 PR`() = runBlocking {
        server.enqueue(MockResponse().setBody(issueJson).setResponseCode(200))
        val list = api().list("o", "r", includePullRequests = true)
        assertEquals(2, list.size)
        assertTrue(list[1].isPullRequest)
    }

    @Test
    fun `列表请求带上 state 与分页参数`() = runBlocking {
        server.enqueue(MockResponse().setBody("[]").setResponseCode(200))
        api().list("o", "r", state = "closed", page = 2, perPage = 50)
        val path = server.takeRequest().path.orEmpty()
        assertTrue(path, path.contains("state=closed"))
        assertTrue(path, path.contains("page=2"))
        assertTrue(path, path.contains("per_page=50"))
    }

    @Test
    fun `详情返回 body`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":1,"number":7,"title":"t","body":"正文内容","state":"closed"}"""
            )
        )
        val issue = api().get("o", "r", 7)
        assertEquals("正文内容", issue.body)
        assertFalse(issue.isOpen)
    }

    @Test
    fun `新建 issue 用 POST 并正确转义正文`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201)
                .setBody("""{"id":1,"number":1,"title":"标题","body":"引号\"换行\n","state":"open"}""")
        )
        api().create("o", "r", title = "标题", body = "引号\"换行\n")
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        val sent = req.body.readUtf8()
        // 转义必须正确，否则服务端收到非法 JSON。
        // sent 形如 {"title":"标题","body":"引号\"换行\n"}
        // 引号在 JSON 里必须写成 \" ，换行必须写成 \n
        assertTrue(sent, sent.contains("引号\\\"换行"))
        assertTrue("换行必须被转义成 \\n", sent.contains("\\n"))
    }

    @Test
    fun `标题为空时本地就拦住`() = runBlocking {
        try {
            api().create("o", "r", title = "   ")
            fail("空标题应当被拒绝")
        } catch (e: AuthError) {
            assertTrue(e.message!!.contains("标题"))
        }
        // 关键：没有发出请求
        assertNull(server.takeRequest(100, java.util.concurrent.TimeUnit.MILLISECONDS))
    }

    @Test
    fun `修改状态用 PATCH 且只带 state`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"id":1,"number":7,"title":"t","state":"closed"}""")
        )
        api().setState("o", "r", 7, open = false)
        val req = server.takeRequest()
        assertEquals("PATCH", req.method)
        val sent = req.body.readUtf8()
        assertTrue(sent, sent.contains("\"state\":\"closed\""))
        assertFalse("不该把 title/body 一起发出去", sent.contains("\"title\""))
    }

    @Test
    fun `修改时 body 传空串表示清空正文`() = runBlocking {
        // 这是一个真实需求：用户想把正文删空。
        // 如果实现里用 isNullOrBlank 判断，就会把"清空"和"不改"混为一谈。
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"id":1,"number":7,"title":"t","body":"","state":"open"}""")
        )
        api().update("o", "r", 7, body = "")
        val sent = server.takeRequest().body.readUtf8()
        assertTrue(sent, sent.contains("\"body\":\"\""))
    }

    @Test
    fun `删除成功不解析响应体`() = runBlocking {
        // 204 没有 body，如果用 JSON 解析会抛异常
        server.enqueue(MockResponse().setResponseCode(204))
        api().delete("o", "r", 7)
        val req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals("/repos/o/r/issues/7", req.path)
    }

    @Test
    fun `删除别人的 issue 给出权限提示而不是笼统失败`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"Forbidden"}"""))
        try {
            api().delete("o", "r", 7)
            fail("应当抛异常")
        } catch (e: AuthError.InsufficientScope) {
            assertTrue(e.message!!.contains("权限"))
        }
    }

    @Test
    fun `404 提示已被删除而不是泛泛的失败`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))
        try {
            api().get("o", "r", 7)
            fail("应当抛异常")
        } catch (e: AuthError) {
            assertTrue(e.message!!.contains("已被删除"))
        }
    }

    @Test
    fun `评论列表按接口返回解析`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """[{"id":1,"body":"第一条","created_at":"2026-01-01T00:00:00Z",
                     "updated_at":"2026-01-02T00:00:00Z","user":{"login":"bob"}}]"""
            )
        )
        val list = api().comments("o", "r", 7)
        assertEquals(1, list.size)
        assertEquals("第一条", list[0].body)
        assertTrue("时间不同应判定为已编辑", list[0].isEdited)
    }

    @Test
    fun `未登录时直接报未登录而不是发请求`() = runBlocking {
        val base = server.url("/").toString().trimEnd('/')
        val anon = IssueApi(
            config = GithubConfig(webBaseUrl = base, apiBaseUrl = base, uploadsBaseUrl = base, clientId = "x"),
            tokenProvider = { null },
            httpClient = OkHttpClient(),
        )
        try {
            anon.list("o", "r")
            fail("应当抛异常")
        } catch (e: AuthError.BadCredentials) {
            assertTrue(e.message!!.contains("未登录"))
        }
        assertNull(server.takeRequest(100, java.util.concurrent.TimeUnit.MILLISECONDS))
    }
}
