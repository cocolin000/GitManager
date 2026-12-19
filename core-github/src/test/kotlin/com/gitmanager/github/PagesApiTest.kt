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
 * PagesApi 的行为测试。
 *
 * 重点盯三件"错了不会立刻报错、只会在用户那里表现为莫名其妙"的事：
 *  1. GET /pages 的 404 是"未部署"的正常状态，不是错误
 *  2. 免费账号 + 私有仓库 → 403 的英文 billing 文案必须翻译成人话
 *  3. 发布目录只能是 / 或 /docs（其他值 GitHub 只会回一句 Validation Failed）
 */
class PagesApiTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(): PagesApi {
        val base = server.url("/").toString().trimEnd('/')
        return PagesApi(
            config = GithubConfig(webBaseUrl = base, apiBaseUrl = base, clientId = "x"),
            tokenProvider = { "gho_t" },
            httpClient = OkHttpClient(),
        )
    }

    // ---------- GET：404 是正常状态 ----------

    @Test
    fun `从未启用 Pages 时返回 null 而不是抛异常`() = runBlocking {
        // 这是整个功能最容易写错的地方：把 404 当错误，
        // 会让每个还没部署的仓库一进来就显示"加载失败"
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))

        val site = api().get("o", "r")
        assertNull("404 应当映射为 null（未部署）", site)
    }

    @Test
    fun `已启用时能解析出站点信息`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """
                {"url":"https://api.github.com/repos/o/r/pages",
                 "html_url":"https://o.github.io/r/",
                 "status":"built",
                 "build_type":"legacy",
                 "source":{"branch":"main","path":"/docs"},
                 "public":true}
                """.trimIndent()
            )
        )

        val site = api().get("o", "r")!!
        assertEquals("https://o.github.io/r/", site.htmlUrl)
        assertEquals("built", site.status)
        assertEquals("main", site.source?.branch)
        assertEquals("/docs", site.source?.path)
        assertEquals("已发布", site.statusText)
        assertFalse(site.isBuilding)
    }

    @Test
    fun `构建中与构建失败的状态文案可区分`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"html_url":"https://o.github.io/r/","status":"building"}""")
        )
        assertTrue(api().get("o", "r")!!.isBuilding)

        server.enqueue(
            MockResponse().setBody("""{"html_url":"https://o.github.io/r/","status":"errored"}""")
        )
        val failed = api().get("o", "r")!!
        assertTrue(failed.isErrored)
        assertEquals("构建失败", failed.statusText)
    }

    @Test
    fun `status 为空时文案不是 null 字符串`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"html_url":"https://o.github.io/r/"}"""))
        val site = api().get("o", "r")!!
        assertEquals("尚未构建", site.statusText)
    }

    // ---------- 启用 ----------

    @Test
    fun `启用 Pages 时发送正确的 body`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201)
                .setBody("""{"html_url":"https://o.github.io/r/","status":"built"}""")
        )

        api().enable("o", "r", branch = "main", path = "/docs")

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/repos/o/r/pages", req.path)
        val body = req.body.readUtf8()
        assertTrue("必须指定分支：$body", body.contains("\"branch\":\"main\""))
        assertTrue("必须指定目录：$body", body.contains("\"path\":\"/docs\""))
        // build_type 必须显式是 legacy：workflow 要求仓库里有 Actions 文件，
        // 没有就静默不发布
        assertTrue("必须显式指定 legacy：$body", body.contains("\"build_type\":\"legacy\""))
    }

    @Test
    fun `发布目录只接受根目录与 docs`() = runBlocking {
        // 传 public 时不该发请求 —— 白跑一趟只会拿到一句 Validation Failed
        try {
            api().enable("o", "r", branch = "main", path = "/public")
            fail("应当拒绝非 / 和 /docs 的目录")
        } catch (e: AuthError) {
            assertTrue("错误文案要说明可选值：${e.message}",
                e.message.orEmpty().contains("/docs"))
        }
        assertEquals("不该发出请求", 0, server.requestCount)
    }

    @Test
    fun `根目录是合法的发布目录`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
        api().enable("o", "r", branch = "main", path = "/")
        assertTrue(server.takeRequest().body.readUtf8().contains("\"path\":\"/\""))
    }

    @Test
    fun `分支为空时直接拒绝`() = runBlocking {
        try {
            api().enable("o", "r", branch = "  ", path = "/docs")
            fail("空分支应当被拒绝")
        } catch (e: AuthError) {
            // ok
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `分支名里的特殊字符会被转义`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
        api().enable("o", "r", branch = """feat/"quoted" """.trim(), path = "/docs")
        val body = server.takeRequest().body.readUtf8()
        // 未转义的引号会产生非法 JSON，GitHub 只会回 400
        assertTrue("引号必须转义：$body", body.contains("""\"quoted\""""))
    }

    // ---------- 免费账号 + 私有仓库 ----------

    @Test
    fun `私有仓库在免费账号下给出可操作的提示`() = runBlocking {
        // GitHub 的原文是英文的 billing 说明，用户看不懂
        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """{"message":"Your billing plan does not support private pages."}"""
            )
        )

        try {
            api().enable("o", "r", branch = "main", path = "/docs")
            fail("403 应当抛异常")
        } catch (e: AuthError.InsufficientScope) {
            val m = e.message.orEmpty()
            assertTrue("要说明是私有仓库的问题：$m", m.contains("私有仓库"))
            assertTrue("要给出路：$m", m.contains("公开"))
        }
    }

    @Test
    fun `非套餐原因的 403 不要误报成套餐问题`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setBody("""{"message":"Must have admin rights to Repository."}""")
        )

        try {
            api().enable("o", "r", branch = "main", path = "/docs")
            fail("403 应当抛异常")
        } catch (e: AuthError.InsufficientScope) {
            val m = e.message.orEmpty()
            assertTrue("应是权限提示：$m", m.contains("管理员"))
            assertFalse("不能误报成套餐问题：$m", m.contains("免费账号"))
        }
    }

    @Test
    fun `限流的 403 归为 RateLimited`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setBody("""{"message":"API rate limit exceeded"}""")
        )
        try {
            api().get("o", "r")
            fail("应当抛异常")
        } catch (e: AuthError.RateLimited) {
            // ok
        }
    }

    // ---------- 免费账号判断 ----------

    @Test
    fun `私有仓库不允许部署_公开仓库允许`() {
        // 免费账号的私有仓库必然 403（官方：repository must be public）
        assertFalse(PagesApi.canDeploy(repoIsPrivate = true))
        assertTrue(PagesApi.canDeploy(repoIsPrivate = false))
    }

    // ---------- 更新 / 停用 ----------

    @Test
    fun `更新配置用 PUT`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        api().update("o", "r", branch = "main", path = "/")
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertEquals("/repos/o/r/pages", req.path)
    }

    @Test
    fun `停用成功以 204 无正文为准`() = runBlocking {
        // 按 JSON 解析 204 的空调理会误判成失败
        server.enqueue(MockResponse().setResponseCode(204))
        api().disable("o", "r")
        assertEquals("DELETE", server.takeRequest().method)
    }

    @Test
    fun `停用时 404 也算成功`() = runBlocking {
        // 目标状态就是"没有站点"，已经不在了不该报错
        server.enqueue(MockResponse().setResponseCode(404))
        api().disable("o", "r")
    }

    // ---------- 重复启用 ----------

    @Test
    fun `已启用时再次启用提示改为更新`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"message":"Conflict"}"""))
        try {
            api().enable("o", "r", branch = "main", path = "/docs")
            fail("409 应当抛异常")
        } catch (e: AuthError) {
            assertTrue("要告诉用户改为更新：${e.message}",
                e.message.orEmpty().contains("更新"))
        }
    }

    // ---------- 构建状态 ----------

    @Test
    fun `能读到最近一次构建`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"status":"building","duration":12}""")
        )
        val build = api().latestBuild("o", "r")!!
        assertEquals("building", build.status)
        assertEquals("构建中", build.statusText)
    }

    @Test
    fun `没有构建记录时返回 null`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(api().latestBuild("o", "r"))
    }

    // ---------- 目录标签 ----------

    @Test
    fun `根目录显示为根目录而不是斜杠`() {
        assertEquals("根目录", PagesSource(path = "/").pathLabel)
        assertEquals("/docs", PagesSource(path = "/docs").pathLabel)
    }
}
