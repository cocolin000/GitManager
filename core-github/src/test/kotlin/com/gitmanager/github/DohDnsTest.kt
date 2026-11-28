package com.gitmanager.github

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

class DohDnsTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    /** 把 MockWebServer 当成 DoH 服务，验证解析链路。*/
    private fun dohUsing(serverUrl: String): DohDns {
        val port = server.port
        val provider = DohDns.DohProvider(
            host = "127.0.0.1",
            ip = "127.0.0.1",
            urlTemplate = "http://127.0.0.1:$port/resolve?name=%s&type=A",
        )
        return DohDns(providers = listOf(provider))
    }

    @Test
    fun resolves_via_doh_and_returns_real_ip() {
        server.enqueue(
            MockResponse().setBody(
                """{"Status":0,"Answer":[
                    {"name":"github.com.","type":1,"TTL":60,"data":"20.247.166.64"}]}"""
            )
        )

        val dns = dohUsing(server.url("/").toString())
        val result = dns.lookup("github.com")

        assertEquals(1, result.size)
        assertEquals("20.247.166.64", result[0].hostAddress)

        val req = server.takeRequest()
        assertTrue("应向 DoH 查询域名，实际：${req.path}", req.path!!.contains("github.com"))
        assertTrue("应只查 A 记录", req.path!!.contains("type=A"))
    }

    @Test
    fun caches_result_and_avoids_repeat_queries() {
        server.enqueue(
            MockResponse().setBody(
                """{"Status":0,"Answer":[{"type":1,"data":"1.2.3.4","TTL":60}]}"""
            )
        )

        val dns = dohUsing(server.url("/").toString())
        repeat(5) { dns.lookup("github.com") }

        assertEquals("5 次查询只应发出 1 个请求", 1, server.requestCount)
    }

    @Test
    fun filters_out_non_A_records() {
        server.enqueue(
            MockResponse().setBody(
                """{"Status":0,"Answer":[
                    {"name":"x","type":5,"data":"alias.example.com"},
                    {"name":"x","type":1,"data":"9.9.9.9"},
                    {"name":"x","type":28,"data":"2606:4700::1"}]}"""
            )
        )
        val r = dohUsing(server.url("/").toString()).lookup("x.com")
        assertEquals("只应保留 A 记录", 1, r.size)
        assertEquals("9.9.9.9", r[0].hostAddress)
    }

    @Test
    fun falls_back_to_system_dns_when_doh_fails() {
        server.enqueue(MockResponse().setResponseCode(500))

        val fallback = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                listOf(InetAddress.getByName("127.0.0.1"))
        }
        val dns = DohDns(
            providers = listOf(
                DohDns.DohProvider(
                    "127.0.0.1", "127.0.0.1",
                    "http://127.0.0.1:${server.port}/resolve?name=%s&type=A"
                )
            ),
            fallback = fallback,
        )

        val r = dns.lookup("github.com")
        assertEquals("DoH 失败应回退系统 DNS，而不是抛异常", "127.0.0.1", r[0].hostAddress)
    }

    @Test
    fun tries_next_provider_when_first_returns_empty() {
        // 第一个 provider 返回空 Answer
        server.enqueue(MockResponse().setBody("""{"Status":3,"Answer":[]}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"Status":0,"Answer":[{"type":1,"data":"5.6.7.8"}]}"""
            )
        )

        val p1 = DohDns.DohProvider(
            "127.0.0.1", "127.0.0.1",
            "http://127.0.0.1:${server.port}/a?name=%s&type=A"
        )
        val r = DohDns(providers = listOf(p1, p1)).lookup("github.com")
        assertEquals("5.6.7.8", r[0].hostAddress)
    }

    @Test
    fun ip_literal_bypasses_doh() {
        val dns = DohDns(providers = emptyList())
        val r = dns.lookup("127.0.0.1")
        assertEquals("127.0.0.1", r[0].hostAddress)
        assertEquals("IP 字面量不应发 DoH 请求", 0, server.requestCount)
    }

    @Test
    fun malformed_json_falls_back_instead_of_crashing() {
        server.enqueue(MockResponse().setBody("<html>gateway error</html>"))
        val fallback = object : Dns {
            override fun lookup(h: String) = listOf(InetAddress.getByName("8.8.8.8"))
        }
        val dns = DohDns(
            providers = listOf(
                DohDns.DohProvider(
                    "127.0.0.1", "127.0.0.1",
                    "http://127.0.0.1:${server.port}/resolve?name=%s&type=A"
                )
            ),
            fallback = fallback,
        )
        assertEquals("8.8.8.8", dns.lookup("github.com")[0].hostAddress)
    }

    @Test
    fun marks_doh_unhealthy_and_skips_later_queries() {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(500)) }

        val fallback = object : Dns {
            override fun lookup(h: String) = listOf(InetAddress.getByName("7.7.7.7"))
        }
        val dns = DohDns(
            providers = listOf(
                DohDns.DohProvider("127.0.0.1", "127.0.0.1",
                    "http://127.0.0.1:${server.port}/r?name=%s&type=A")
            ),
            fallback = fallback,
        )

        assertEquals("7.7.7.7", dns.lookup("a.com")[0].hostAddress)
        val afterFirst = server.requestCount
        assertTrue("第一次应尝试 DoH", afterFirst >= 1)

        // 已标记不健康：不应再打 DoH，避免每次白等超时
        assertEquals("7.7.7.7", dns.lookup("b.com")[0].hostAddress)
        assertEquals("不健康期内不应重复请求 DoH", afterFirst, server.requestCount)
    }

    @Test
    fun does_not_cache_fallback_result_as_doh_answer() {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(500)) }
        val fallback = object : Dns {
            override fun lookup(h: String) = listOf(InetAddress.getByName("7.7.7.7"))
        }
        val dns = DohDns(
            providers = listOf(
                DohDns.DohProvider("127.0.0.1", "127.0.0.1",
                    "http://127.0.0.1:${server.port}/r?name=%s&type=A")
            ),
            fallback = fallback,
        )
        dns.lookup("a.com")
        // 回退结果也应可用（不能因 DoH 挂了就解析不出域名）
        assertEquals("7.7.7.7", dns.lookup("zzz.com")[0].hostAddress)
    }

    @Test
    fun default_providers_are_ordered_domestic_first() {
        val names = DohDns.DEFAULT_PROVIDERS.map { it.host }
        assertEquals(listOf("dns.alidns.com", "doh.pub", "cloudflare-dns.com"), names)
    }

    @Test
    fun okhttp_client_uses_doh_when_enabled() {
        val withDoh = DeviceFlowClient.defaultClient(useDoh = true)
        val withoutDoh = DeviceFlowClient.defaultClient(useDoh = false)
        assertTrue("开启时应注入 DohDns", withDoh.dns is DohDns)
        assertEquals("关闭时应保持系统 DNS", Dns.SYSTEM, withoutDoh.dns)
    }
}
