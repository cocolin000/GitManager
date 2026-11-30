package com.gitmanager.update

import com.gitmanager.github.GithubConfig
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 检查更新的网络与筛选逻辑。
 *
 * 用 MockWebServer 直接喂 GitHub 的响应结构，因为这里有两处
 * **错了也不会报错、只会表现成"这功能没用"** 的判断：
 *   - 把 draft / prerelease 当成正式版推给用户
 *   - 从列表里取第一个而不是取版本号最大的
 */
class UpdateCheckerTest {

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

    private fun checker() = UpdateChecker(
        owner = "cocolin000",
        repo = "GitManager",
        config = GithubConfig(
            apiBaseUrl = server.url("/").toString().trimEnd('/'),
            webBaseUrl = "https://github.com",
            clientId = "",
        ),
    )

    private fun release(
        tag: String,
        draft: Boolean = false,
        pre: Boolean = false,
        body: String? = "说明",
    ) = """
        {
          "id": 1,
          "tag_name": "$tag",
          "name": "$tag",
          "body": ${if (body == null) "" else "\"$body\""},
          "draft": $draft,
          "prerelease": $pre
        }
    """.trimIndent()

    private fun respond(vararg items: String) {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("[${items.joinToString(",")}]")
        )
    }

    @Test
    fun `有新版本时返回 Available 并给出 Release 页地址`() = runTest {
        respond(release("v0.14.0"))
        val r = checker().check("0.13.0")
        assertTrue(r is UpdateCheck.Available)
        r as UpdateCheck.Available
        assertEquals("0.14.0", r.latestVersion)
        // 必须是 tag 页而不是 APK 直链：用户要先看更新说明
        assertEquals("https://github.com/cocolin000/GitManager/releases/tag/v0.14.0", r.releaseUrl)
    }

    @Test
    fun `版本相同或更旧时是 UpToDate`() = runTest {
        respond(release("v0.13.0"))
        assertTrue(checker().check("0.13.0") is UpdateCheck.UpToDate)
    }

    @Test
    fun `跳过 draft 和 prerelease`() = runTest {
        // 草稿和预发布都不能推给普通用户
        respond(
            release("v0.20.0", draft = true),
            release("v0.19.0", pre = true),
            release("v0.14.0"),
        )
        val r = checker().check("0.13.0")
        r as UpdateCheck.Available
        assertEquals("0.14.0", r.latestVersion)
    }

    @Test
    fun `取版本号最大的而不是列表第一个`() = runTest {
        // GitHub 通常倒序返回，但"通常"不能当保证
        respond(
            release("v0.14.0"),
            release("v0.16.2"),
            release("v0.15.1"),
        )
        val r = checker().check("0.13.0")
        r as UpdateCheck.Available
        assertEquals("0.16.2", r.latestVersion)
    }

    @Test
    fun `只有预发布时如实报告没有正式版`() = runTest {
        // 不能因为"没有更大的正式版"就说"已是最新"——
        // 那会让用户以为检查过了，其实压根没有可比对的正式版本
        respond(release("v0.20.0", pre = true))
        val r = checker().check("0.13.0")
        assertTrue(r is UpdateCheck.Failed)
    }

    @Test
    fun `服务端错误时是 Failed 而不是 UpToDate`() = runTest {
        // 这是最危险的一种错：把检查失败当成"已是最新"，
        // 用户会一直以为自己在用最新版
        server.enqueue(MockResponse().setResponseCode(500).setBody("{}"))
        val r = checker().check("0.13.0")
        assertTrue(r is UpdateCheck.Failed)
        assertTrue((r as UpdateCheck.Failed).message.contains("500"))
    }

    @Test
    fun `限流时给出可理解的提示`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"rate limit"}"""))
        val r = checker().check("0.13.0")
        assertTrue(r is UpdateCheck.Failed)
    }
    // ---- token 失效不应导致"检查更新失败" ----
    //
    // 真实故障：用户 token 被撤销后，每次自动检查都报
    // "检查更新失败：检查失败（HTTP 401）"。
    // 但这里查的是**公开仓库的 releases**，不带凭据也能成功 ——
    // 失效 token 把一个本来能成的请求拖垮了，
    // 而用户看到这句话时完全无法联想到是登录问题。

    @Test
    fun `带失效 token 收到 401 时去掉凭据重试`() = runTest {
        // 第一次：带 token 被拒
        server.enqueue(
            MockResponse().setResponseCode(401)
                .setBody("""{"message":"Bad credentials"}""")
        )
        // 第二次：没带 token，正常返回
        respond(release("v0.14.0"))

        val r = withToken("ghp_revoked").check("0.13.0")

        assertTrue("失效 token 不该拖垮更新检查", r is UpdateCheck.Available)
        assertEquals("0.14.0", (r as UpdateCheck.Available).latestVersion)

        // 重试必须是**不带** Authorization 的那次，否则等于没改
        assertEquals(2, server.requestCount)
        val first = server.takeRequest()
        assertEquals("Bearer ghp_revoked", first.getHeader("Authorization"))
        val retry = server.takeRequest()
        assertNull("重试不能带失效凭据", retry.getHeader("Authorization"))
    }

    @Test
    fun `没有 token 时不会因 401 无限重试`() = runTest {
        // 未登录时不带凭据，401 就是真失败，不该再打一次
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))

        val r = checker().check("0.13.0")

        assertTrue(r is UpdateCheck.Failed)
        assertEquals("只发一次请求", 1, server.requestCount)
    }

    @Test
    fun `不带 token 的 401 仍然报失败而不是假装最新`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("{}"))
        val r = checker().check("0.13.0")
        assertTrue(r is UpdateCheck.Failed)
        assertTrue((r as UpdateCheck.Failed).message.contains("401"))
    }

    private fun withToken(token: String) = UpdateChecker(
        owner = "cocolin000",
        repo = "GitManager",
        config = GithubConfig(
            apiBaseUrl = server.url("/").toString().trimEnd('/'),
            webBaseUrl = "https://github.com",
            clientId = "",
        ),
        tokenProvider = { token },
    )
}
