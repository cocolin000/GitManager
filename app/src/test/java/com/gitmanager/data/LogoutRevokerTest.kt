package com.gitmanager.data

import com.gitmanager.github.CredentialRevokeApi
import com.gitmanager.github.GithubConfig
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
 * 登出时的吊销编排。
 *
 * 核心不变量：**吊销失败绝不能阻断本地登出**。
 * 断网时点"退出"必须照样退出 —— 否则用户会反复点，
 * 最后结论是"这 App 退不出去"，比 token 残留更糟。
 *
 * 另一个重点是"取哪个 token"。移除 A 账号时若错误地取了当前账号 B 的
 * token，会把 B 踢下线，用户完全无从理解。
 */
class LogoutRevokerTest {

    private lateinit var server: MockWebServer
    private lateinit var store: TokenStore
    private lateinit var revoker: LogoutRevoker

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = TokenStore(TokenStore.InMemoryPrefs())
        val base = server.url("/").toString().trimEnd('/')
        revoker = LogoutRevoker(
            tokenStore = store,
            api = CredentialRevokeApi(
                config = GithubConfig(
                    webBaseUrl = base, apiBaseUrl = base, uploadsBaseUrl = base, clientId = "x",
                ),
                httpClient = OkHttpClient(),
            ),
        )
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun login(login: String, token: String) {
        store.saveToken(token, scope = "repo", method = "pat")
        store.saveUser(login, null)
    }

    private fun twoAccounts() {
        login("alice", "ghp_alice")
        store.beginAddAccount()
        login("bob", "ghp_bob")
    }

    @Test
    fun `takeToken 取到正确的账号`() {
        twoAccounts()
        assertEquals("ghp_alice", revoker.takeToken("alice"))
        assertEquals("ghp_bob", revoker.takeToken("bob"))
    }

    @Test
    fun `takeToken 对不存在的账号返回 null`() {
        twoAccounts()
        assertNull(revoker.takeToken("nobody"))
    }

    @Test
    fun `移除账号后仍能用先前取出的 token 吊销`() = runBlocking {
        // 这是生产代码的实际顺序：先 takeToken，再 removeAccount，
        // 最后 revokeToken。必须验这个组合能走通
        twoAccounts()
        val token = revoker.takeToken("alice")
        store.removeAccount("alice")

        server.enqueue(MockResponse().setResponseCode(202))
        val outcome = revoker.revokeToken(token!!, "alice")

        assertEquals(LogoutRevoker.Outcome.Revoked, outcome)
        assertEquals(
            "吊销的必须是 alice 的 token，不能是 bob 的",
            """{"credentials":["ghp_alice"]}""",
            server.takeRequest().body.readUtf8(),
        )
    }

    @Test
    fun `吊销失败也返回 Failed 而不是抛异常`() = runBlocking {
        // 调方在已经完成本地登出后才调这里，
        // 抛异常会导致协程崩溃、更糟的是可能让用户看到错误弹窗
        twoAccounts()
        server.enqueue(MockResponse().setResponseCode(422))
        val outcome = revoker.revokeFor("alice")
        assertTrue(outcome is LogoutRevoker.Outcome.Failed)
    }

    @Test
    fun `断网时归为 Failed 而非崩溃`() = runBlocking {
        twoAccounts()
        server.shutdown()
        val outcome = revoker.revokeFor("alice")
        assertTrue(
            "网络不可达必须是可处理的失败态，不能抛",
            outcome is LogoutRevoker.Outcome.Failed,
        )
    }

    @Test
    fun `没有 token 时什么都不做`() = runBlocking {
        twoAccounts()
        val outcome = revoker.revokeFor("nobody")
        assertEquals(LogoutRevoker.Outcome.NothingToRevoke, outcome)
        assertEquals("不该发请求", 0, server.requestCount)
    }

    @Test
    fun `吊销 alice 不影响 bob 的凭据`() = runBlocking {
        twoAccounts()
        server.enqueue(MockResponse().setResponseCode(202))
        revoker.revokeFor("alice")

        // 这是用户明确要求的"账号之间不要相互影响"
        assertEquals("ghp_bob", store.tokenOf("bob"))
        assertEquals("bob", store.currentLogin())
        assertEquals("ghp_bob", store.token())
    }
}
