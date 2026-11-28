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

/**
 * 创建仓库的请求构造与错误翻译。
 *
 * 重点覆盖两件事：
 *  1. 发给 GitHub 的 body 字段名/取值必须精确（错了就是 422）
 *  2. 422 的结构化错误要能翻成用户看得懂的话
 */
class CreateRepoTest {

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

    private val okBody = """{"id":9,"name":"demo","full_name":"me/demo","private":true,
        "default_branch":"main"}"""

    // ------------------------------------------------------------ 请求构造

    @Test
    fun `创建私有仓库发出正确的 POST body`() = runBlocking {
        server.enqueue(MockResponse().setBody(okBody))

        val repo = api().createRepo(
            CreateRepoRequest(name = "demo", description = "说明", private = true)
        )

        assertEquals("demo", repo.name)
        assertTrue(repo.private)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/user/repos", req.path)
        val body = req.body.readUtf8()
        assertTrue("应带 name，实际：$body", body.contains("\"name\":\"demo\""))
        assertTrue("应带 description，实际：$body", body.contains("\"description\":\"说明\""))
        assertTrue("应带 private:true，实际：$body", body.contains("\"private\":true"))
    }

    @Test
    fun `未勾选初始化时不发 auto_init`() = runBlocking {
        server.enqueue(MockResponse().setBody(okBody))
        api().createRepo(CreateRepoRequest(name = "demo"))

        val body = server.takeRequest().body.readUtf8()
        // explicitNulls=false + auto_init=false 默认值：两种都可能不出现，
        // 关键是绝不能出现 true
        assertTrue("不该带 auto_init:true，实际：$body", !body.contains("\"auto_init\":true"))
    }

    @Test
    fun `勾选初始化 README 时带 auto_init 与模板字段`() = runBlocking {
        server.enqueue(MockResponse().setBody(okBody))
        api().createRepo(
            CreateRepoRequest(
                name = "demo",
                autoInit = true,
                gitignoreTemplate = "Android",
                licenseTemplate = "mit",
            )
        )

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"auto_init\":true"))
        assertTrue("gitignore 模板 key 必须精确，实际：$body",
            body.contains("\"gitignore_template\":\"Android\""))
        assertTrue("license 模板 key 必须精确，实际：$body",
            body.contains("\"license_template\":\"mit\""))
    }

    @Test
    fun `请求带正确的认证与内容类型`() = runBlocking {
        server.enqueue(MockResponse().setBody(okBody))
        api("gho_abc").createRepo(CreateRepoRequest(name = "demo"))

        val req = server.takeRequest()
        assertEquals("Bearer gho_abc", req.getHeader("Authorization"))
        assertEquals("application/vnd.github+json", req.getHeader("Accept"))
        assertTrue("Content-Type 应为 JSON，实际：${req.getHeader("Content-Type")}",
            req.getHeader("Content-Type")!!.startsWith("application/json"))
    }

    // ---------------------------------------------------------------- 校验

    @Test
    fun `名称为空不发请求直接报错`() = runBlocking {
        try {
            api().createRepo(CreateRepoRequest(name = "  "))
            fail()
        } catch (e: AuthError.Other) {
            assertTrue(e.message!!.contains("请输入仓库名称"))
        }
        assertEquals("不该发请求", 0, server.requestCount)
    }

    @Test
    fun `名称含非法字符不发请求`() = runBlocking {
        try {
            api().createRepo(CreateRepoRequest(name = "my repo"))
            fail()
        } catch (e: AuthError.Other) {
            assertTrue(e.message!!.contains("只能包含"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `名称超长不发请求`() = runBlocking {
        try {
            api().createRepo(CreateRepoRequest(name = "a".repeat(101)))
            fail()
        } catch (e: AuthError.Other) {
            assertTrue(e.message!!.contains("超过 100"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `合法名称的边界值通过校验`() {
        assertNull(CreateRepoRequest(name = "a").validate())
        assertNull(CreateRepoRequest(name = "a".repeat(100)).validate())
        assertNull(CreateRepoRequest(name = "my-repo_1.0").validate())
        assertNull(CreateRepoRequest(name = "demo", description = "d".repeat(350)).validate())
    }

    @Test
    fun `名称只接受 ASCII 字母数字和点下划线连字符`() {
        // 合法：ASCII 字母 + 数字 + . _ -
        assertNull(CreateRepoRequest(name = "abcABC123._-").validate())
        assertNull(CreateRepoRequest(name = "a.b_c-d").validate())

        // 非法：中文
        assertTrue("中文名应被拒绝",
            CreateRepoRequest(name = "我的仓库").validate() != null)
        // 非法：全角标点
        assertTrue("全角字符应被拒绝",
            CreateRepoRequest(name = "repo。").validate() != null)
        // 非法：空格
        assertTrue("空格应被拒绝",
            CreateRepoRequest(name = "my repo").validate() != null)
        // 非法：斜杠
        assertTrue("斜杠应被拒绝",
            CreateRepoRequest(name = "a/b").validate() != null)
        // 非法：其他常见符号
        for (bad in listOf("repo@1", "repo#1", "repo+1", "repo%1", "repo 1", "仓库")) {
            assertTrue("应拒绝 $bad", CreateRepoRequest(name = bad).validate() != null)
        }
    }

    @Test
    fun `描述超 350 字符被拒绝`() {
        val err = CreateRepoRequest(name = "demo", description = "d".repeat(351)).validate()
        assertTrue("应提示描述过长，实际：$err", err!!.contains("350"))
    }

    @Test
    fun `点号开头的特殊名被拒绝`() {
        assertTrue(CreateRepoRequest(name = ".").validate() != null)
        assertTrue(CreateRepoRequest(name = "..").validate() != null)
        // 但 .github 这类是合法的
        assertNull(CreateRepoRequest(name = ".github").validate())
    }

    // ------------------------------------------------------------ 错误翻译

    @Test
    fun `422 重名错误翻成中文提示`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(422).setBody(
                """{"message":"Repository creation failed.","errors":[
                   {"resource":"Repository","code":"custom","field":"name",
                    "message":"name already exists on this account"}]}"""
            )
        )
        try {
            api().createRepo(CreateRepoRequest(name = "demo"))
            fail()
        } catch (e: AuthError.Other) {
            val m = e.message!!
            assertTrue("应点明是仓库名称的问题，实际：$m", m.contains("仓库名称"))
            assertTrue("应带出服务端原因，实际：$m", m.contains("already exists"))
        }
    }

    @Test
    fun `422 无字段信息时回落到 message`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(422)
                .setBody("""{"message":"Repository creation failed."}""")
        )
        try {
            api().createRepo(CreateRepoRequest(name = "demo"))
            fail()
        } catch (e: AuthError.Other) {
            assertTrue(e.message!!.contains("Repository creation failed"))
        }
    }

    @Test
    fun `401 报登录失效`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}"""))
        try {
            api().createRepo(CreateRepoRequest(name = "demo"))
            fail()
        } catch (e: AuthError.BadCredentials) {
            assertTrue(e.message!!.contains("失效"))
        }
    }

    @Test
    fun `403 权限不足报 scope 问题`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setHeader("X-RateLimit-Remaining", "100")
                .setBody("""{"message":"Resource not accessible by integration"}""")
        )
        try {
            api().createRepo(CreateRepoRequest(name = "demo"))
            fail()
        } catch (e: AuthError.InsufficientScope) {
            assertTrue(e.message!!.contains("权限不足"))
        }
    }

    @Test
    fun `未登录不发请求`() = runBlocking {
        try {
            api(token = null).createRepo(CreateRepoRequest(name = "demo"))
            fail()
        } catch (e: AuthError.BadCredentials) {
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `失败时绝不把 token 泄到错误信息里`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(422)
                .setBody("""{"message":"failed","token":"gho_secret_should_not_leak"}""")
        )
        try {
            api("gho_abc").createRepo(CreateRepoRequest(name = "demo"))
            fail()
        } catch (e: AuthError) {
            val m = e.message.orEmpty()
            assertTrue("错误信息不该包含完整 token，实际：$m",
                !m.contains("gho_secret_should_not_leak"))
        }
    }

    // ---------------------------------------------------------- 许可证枚举

    @Test
    fun `许可证 key 与 GitHub 模板一一对应`() {
        // 抽查几个容易写错的
        assertEquals("mit", LicenseTemplate.Mit.key)
        assertEquals("apache-2.0", LicenseTemplate.Apache2.key)
        assertEquals("gpl-3.0", LicenseTemplate.Gpl3.key)
        assertEquals("agpl-3.0", LicenseTemplate.Agpl3.key)
        assertEquals("lgpl-2.1", LicenseTemplate.Lgpl21.key)
        assertEquals("bsd-2-clause", LicenseTemplate.Bsd2.key)
        assertEquals("cc0-1.0", LicenseTemplate.Cc0.key)
        assertEquals("unlicense", LicenseTemplate.Unlicense.key)
        assertEquals("mpl-2.0", LicenseTemplate.Mpl2.key)
        assertEquals("epl-2.0", LicenseTemplate.Epl2.key)
    }

    @Test
    fun `许可证 key 全部唯一`() {
        val keys = LicenseTemplate.entries.map { it.key }
        assertEquals("key 重复会导致选错许可证", keys.size, keys.toSet().size)
    }

    @Test
    fun `从 key 反查许可证`() {
        assertEquals(LicenseTemplate.Mit, LicenseTemplate.fromKey("mit"))
        assertEquals(LicenseTemplate.Mit, LicenseTemplate.fromKey("MIT"))
        assertNull(LicenseTemplate.fromKey("不存在"))
        assertNull(LicenseTemplate.fromKey(null))
    }

    @Test
    fun `gitignore 模板 key 唯一且不含空串以外的重复`() {
        val keys = GitignoreTemplate.entries.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }
}
