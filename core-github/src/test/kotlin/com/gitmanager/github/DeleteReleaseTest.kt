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

/**
 * 删除发行版与上传附件的请求构造。
 *
 * 这两个接口都容易写错且错得不明显：
 *   - 删除走 DELETE，成功是 204 空体，用 JSON 解析会炸
 *   - 附件上传必须打到 uploads 域名（用 api 域名 404）
 *   - 附件名走 query 参数，不是 body 字段；且需要转义
 */
class DeleteReleaseTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(): RepoDetailApi {
        val base = server.url("/").toString().trimEnd('/')
        return RepoDetailApi(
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

    @Test
    fun `删除发行版用 DELETE 且路径带 release id`() = runBlocking {
        // 真实响应是 204 空体 —— 这里就是空 body，确保实现不会去解析 JSON
        server.enqueue(MockResponse().setResponseCode(204))

        api().deleteRelease(owner = "me", repo = "demo", releaseId = 42)

        val req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals("/repos/me/demo/releases/42", req.path)
        assertEquals("Bearer gho_test", req.getHeader("Authorization"))
    }

    @Test
    fun `删除失败时抛出可读错误`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setBody("""{"message":"Resource not accessible by integration"}""")
        )
        try {
            api().deleteRelease("me", "demo", 42)
            fail("应当抛异常")
        } catch (e: Exception) {
            // 403 被翻译成面向用户的中文原因，比原文 "Resource not accessible
            // by integration" 更有用；这里只要求"有可读说明"而不是空消息
            assertTrue("错误信息应有内容，实际：${e.message}",
                !e.message.isNullOrBlank())
        }
    }

    @Test
    fun `上传附件打到 releases 资产的路径并带文件名`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"id":7,"name":"我的应用-1.0.0.apk","size":12,
                   "browser_download_url":"https://x/y"}"""
            )
        )
        val f = java.io.File.createTempFile("asset", ".apk").apply {
            writeText("hello")
            deleteOnExit()
        }

        val asset = api().uploadAsset(
            owner = "me",
            repo = "demo",
            releaseId = 42,
            file = f,
            assetName = "我的应用-1.0.0.apk",
        )

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        // 名字在 query 里，且必须做 URL 编码（中文/空格）
        assertTrue("路径应带 name 参数，实际：${req.path}",
            req.path!!.startsWith("/repos/me/demo/releases/42/assets?name="))
        assertTrue("中文名应被编码，实际：${req.path}", !req.path!!.contains("我的应用"))
        assertEquals("上传内容应与文件一致", "hello", req.body.readUtf8())
        assertEquals(7L, asset.id)
    }

    @Test
    fun `不传 assetName 时用本地文件名`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201)
                .setBody("""{"id":8,"name":"app-debug.apk","size":5,
                    "browser_download_url":"https://x/z"}""")
        )
        val f = java.io.File.createTempFile("app-debug", ".apk").apply {
            writeText("12345")
            deleteOnExit()
        }

        api().uploadAsset(owner = "me", repo = "demo", releaseId = 42, file = f)

        val req = server.takeRequest()
        assertTrue("应带上本地文件名，实际：${req.path}",
            req.path!!.contains(f.name))
    }
}
