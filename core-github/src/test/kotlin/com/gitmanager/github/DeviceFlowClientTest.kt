package com.gitmanager.github

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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

class DeviceFlowClientTest {

    private lateinit var server: MockWebServer
    private val sleeps = mutableListOf<Long>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        sleeps.clear()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun config(clientId: String = "test_client") = GithubConfig(
        webBaseUrl = server.url("/").toString().trimEnd('/'),
        apiBaseUrl = server.url("/").toString().trimEnd('/'),
        clientId = clientId,
    )

    private fun client(cfg: GithubConfig = config()) = DeviceFlowClient(
        config = cfg,
        httpClient = OkHttpClient(),
        sleeper = { sleeps += it },
    )

    private fun devCodeJson(devCode: String = "dev123", interval: Int = 5, expires: Int = 900) =
        """{"device_code":"$devCode","user_code":"A1B2-C3D4",""" +
            """"verification_uri":"https://github.com/login/device",""" +
            """"expires_in":$expires,"interval":$interval}"""

    private fun tokenJson(t: String = "gho_token") =
        """{"access_token":"$t","token_type":"bearer","scope":"repo"}"""

    @Test
    fun requestDeviceCode_parses_and_sends_only_client_id() = runBlocking {
        server.enqueue(MockResponse().setBody(devCodeJson()))

        val resp = client().requestDeviceCode()

        assertEquals("dev123", resp.deviceCode)
        assertEquals("A1B2-C3D4", resp.userCode)
        assertEquals(5, resp.interval)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/login/device/code", recorded.path)
        val body = recorded.body.readUtf8()
        assertTrue("必须带 client_id: $body", body.contains("client_id=test_client"))
        assertTrue("绝不能出现 client_secret: $body", !body.contains("client_secret"))
    }

    @Test
    fun blank_client_id_fails_fast_without_network() = runBlocking {
        val bad = DeviceFlowClient(
            config = GithubConfig(
                webBaseUrl = server.url("/").toString().trimEnd('/'),
                clientId = "",
            ),
            httpClient = OkHttpClient(),
            sleeper = { sleeps += it },
        )
        try {
            bad.requestDeviceCode()
            fail("应当抛 Config")
        } catch (e: AuthError.Config) {
            assertTrue(e.message.contains("client_id"))
        }
        assertEquals("不应发出任何请求", 0, server.requestCount)
    }

    @Test
    fun pending_is_not_error_and_keeps_polling() = runBlocking {
        server.enqueue(MockResponse().setBody(devCodeJson()))
        server.enqueue(MockResponse().setBody("""{"error":"authorization_pending"}"""))
        server.enqueue(MockResponse().setBody("""{"error":"authorization_pending"}"""))
        server.enqueue(MockResponse().setBody(tokenJson("final_token")))

        val c = client()
        val code = c.requestDeviceCode()
        val pending = mutableListOf<Int>()
        val t = c.awaitToken(code) { pending += it }

        assertEquals("final_token", t)
        assertEquals(2, pending.size)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun slow_down_increases_interval() = runBlocking {
        server.enqueue(MockResponse().setBody(devCodeJson(interval = 5)))
        server.enqueue(MockResponse().setBody("""{"error":"slow_down","interval":10}"""))
        server.enqueue(MockResponse().setBody(tokenJson()))

        val c = client()
        c.awaitToken(c.requestDeviceCode())

        assertTrue("首次应等 5s，实际 ${sleeps[0]}", sleeps[0] >= 5_000)
        assertTrue("slow_down 后应 >=10s，实际 ${sleeps[1]}", sleeps[1] >= 10_000)
    }

    @Test
    fun access_denied_stops_immediately() = runBlocking {
        server.enqueue(MockResponse().setBody(devCodeJson()))
        server.enqueue(MockResponse().setBody("""{"error":"access_denied"}"""))

        val c = client()
        try {
            c.awaitToken(c.requestDeviceCode())
            fail("应当抛 Denied")
        } catch (e: AuthError.Denied) {
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun expired_token_throws_Expired() = runBlocking {
        server.enqueue(MockResponse().setBody(devCodeJson()))
        server.enqueue(MockResponse().setBody("""{"error":"expired_token"}"""))
        val c = client()
        try {
            c.awaitToken(c.requestDeviceCode())
            fail("应当抛 Expired")
        } catch (e: AuthError.Expired) {
        }
    }

    @Test
    fun device_flow_disabled_gives_actionable_message() = runBlocking {
        server.enqueue(MockResponse().setBody(devCodeJson()))
        server.enqueue(MockResponse().setBody("""{"error":"device_flow_disabled"}"""))
        val c = client()
        try {
            c.awaitToken(c.requestDeviceCode())
            fail("应当抛 Config")
        } catch (e: AuthError.Config) {
            assertTrue("提示需说明去开 Device Flow，实际：${e.message}",
                e.message.contains("Device Flow"))
        }
    }

    @Test
    fun http_401_throws_BadCredentials() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        try {
            client().requestDeviceCode()
            fail()
        } catch (e: AuthError.BadCredentials) {
        }
    }

    @Test
    fun http_403_with_exhausted_ratelimit_throws_RateLimited() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403).addHeader("X-RateLimit-Remaining", "0"))
        try {
            client().requestDeviceCode()
            fail()
        } catch (e: AuthError.RateLimited) {
        }
    }

    @Test
    fun http_403_scope_problem_throws_InsufficientScope() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403).addHeader("X-RateLimit-Remaining", "42"))
        try {
            client().requestDeviceCode()
            fail()
        } catch (e: AuthError.InsufficientScope) {
        }
    }

    @Test
    fun consecutive_transient_failures_give_up() = runBlocking {
        server.enqueue(MockResponse().setBody(devCodeJson()))
        repeat(3) { server.enqueue(MockResponse().setResponseCode(502)) }
        val c = client()
        try {
            c.awaitToken(c.requestDeviceCode())
            fail("应当抛 Network")
        } catch (e: AuthError.Network) {
            assertTrue("实际：${e.message}", e.message.contains("连续"))
        }
    }

    @Test
    fun single_transient_failure_recovers() = runBlocking {
        server.enqueue(MockResponse().setBody(devCodeJson()))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody(tokenJson("recovered")))
        val c = client()
        assertEquals("recovered", c.awaitToken(c.requestDeviceCode()))
    }

    @Test
    fun cancellation_interrupts_polling() = runBlocking {
        server.enqueue(MockResponse().setBody(devCodeJson()))
        repeat(200) {
            server.enqueue(MockResponse().setBody("""{"error":"authorization_pending"}"""))
        }
        val c = DeviceFlowClient(
            config = config(),
            httpClient = OkHttpClient(),
            sleeper = { delay(30) },
        )
        val code = c.requestDeviceCode()
        val job = async { runCatching { c.awaitToken(code) } }
        delay(100)
        job.cancel()
        val res = runCatching { job.await() }
        assertTrue("取消后 await 应抛 CancellationException 或结果为失败",
            res.isFailure || res.getOrNull()?.isFailure == true)
    }

    @Test
    fun expires_when_deadline_passed() = runBlocking {
        server.enqueue(MockResponse().setBody(devCodeJson(expires = 1)))
        repeat(50) {
            server.enqueue(MockResponse().setBody("""{"error":"authorization_pending"}"""))
        }
        var fakeNow = 0L
        val c = DeviceFlowClient(
            config = config(),
            httpClient = OkHttpClient(),
            now = { fakeNow },
            sleeper = { fakeNow += it },
        )
        val code = c.requestDeviceCode()
        try {
            c.awaitToken(code)
            fail("应当抛 Expired")
        } catch (e: AuthError.Expired) {
        }
    }
}
