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

/** 删除仓库 / 重命名 / 改可见性 */
class RepoMutationsTest {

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

    // ---------------------------------------------------------------- 删除

    @Test
    fun `删除仓库发出 DELETE 到正确路径`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))

        api().deleteRepo("me/demo")

        val req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals("/repos/me/demo", req.path)
        assertEquals("Bearer gho_test", req.getHeader("Authorization"))
    }

    @Test
    fun `删除需要 delete_repo 权限时给出明确提示`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setHeader("X-RateLimit-Remaining", "100")
                .setBody("""{"message":"Must have admin rights to Repository."}""")
        )
        try {
            api().deleteRepo("me/demo")
            fail()
        } catch (e: AuthError.InsufficientScope) {
            assertTrue("应提示需要 delete_repo，实际：${e.message}",
                e.message!!.contains("delete_repo"))
        }
    }

    @Test
    fun `删除不存在的仓库按失败报出而不是静默成功`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}""")
        )
        try {
            api().deleteRepo("me/ghost")
            fail()
        } catch (e: AuthError.Other) {
            assertTrue(e.message!!.contains("不存在"))
        }
    }

    @Test
    fun `删除时未登录不发请求`() = runBlocking {
        try {
            api(token = null).deleteRepo("me/demo")
            fail()
        } catch (e: AuthError.BadCredentials) {
        }
        assertEquals(0, server.requestCount)
    }

    // ------------------------------------------------------------ 重命名

    @Test
    fun `重命名发出 PATCH 且只带 name 字段`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":1,"name":"new-name","full_name":"me/new-name","private":false}"""
            )
        )

        val repo = api().updateRepo("me/old-name", newName = "new-name")

        assertEquals("new-name", repo.name)
        assertEquals("me/new-name", repo.fullName)

        val req = server.takeRequest()
        assertEquals("PATCH", req.method)
        assertEquals("/repos/me/old-name", req.path)
        val body = req.body.readUtf8()
        assertTrue("应带 name，实际：$body", body.contains("\"name\":\"new-name\""))
        assertTrue("不该带 private，实际：$body", !body.contains("private"))
    }

    @Test
    fun `改可见性发出 PATCH 且只带 private 字段`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":1,"name":"demo","full_name":"me/demo","private":true}"""
            )
        )

        val repo = api().updateRepo("me/demo", private = true)

        assertTrue(repo.private)
        val body = server.takeRequest().body.readUtf8()
        assertTrue("应带 private:true，实际：$body", body.contains("\"private\":true"))
        assertTrue("不该带 name，实际：$body", !body.contains("\"name\""))
    }

    @Test
    fun `同时改名和改可见性只发一次请求`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":1,"name":"n2","full_name":"me/n2","private":true}"""
            )
        )
        api().updateRepo("me/n1", newName = "n2", private = true)

        assertEquals("两个改动应合并为一个请求", 1, server.requestCount)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"name\":\"n2\""))
        assertTrue(body.contains("\"private\":true"))
    }

    @Test
    fun `没有要改的内容时不发请求`() = runBlocking {
        try {
            api().updateRepo("me/demo")
            fail()
        } catch (e: AuthError.Other) {
            assertTrue(e.message!!.contains("没有要修改"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `非法新名称不发请求`() = runBlocking {
        for (bad in listOf("", "  ", "my repo", "仓库", "a/b")) {
            try {
                api().updateRepo("me/demo", newName = bad)
                fail("应拒绝：$bad")
            } catch (e: AuthError.Other) {
            }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `新名称超长不发请求`() = runBlocking {
        try {
            api().updateRepo("me/demo", newName = "a".repeat(101))
            fail()
        } catch (e: AuthError.Other) {
            assertTrue(e.message!!.contains("100"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `改名撞名时 422 翻成中文提示`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(422).setBody(
                """{"message":"Repository creation failed.","errors":[
                   {"resource":"Repository","field":"name",
                    "message":"name already exists on this account"}]}"""
            )
        )
        try {
            api().updateRepo("me/demo", newName = "taken")
            fail()
        } catch (e: AuthError.Other) {
            assertTrue("应点明是名称问题，实际：${e.message}",
                e.message!!.contains("仓库名称"))
            assertTrue(e.message!!.contains("already exists"))
        }
    }

    @Test
    fun `改名时名称只接受 ASCII 字母数字和点下划线连字符`() = runBlocking {
        // 合法的应通过校验（会真发请求，所以先排好响应）
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":1,"name":"ok.name_1-2","full_name":"me/ok.name_1-2"}"""
            )
        )
        api().updateRepo("me/demo", newName = "ok.name_1-2")
        assertEquals(1, server.requestCount)
    }
}
