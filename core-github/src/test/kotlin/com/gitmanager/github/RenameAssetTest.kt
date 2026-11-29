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
 * 附件改名。
 *
 * 这条路容易被写成"删了重传"，那会有三个副作用：
 * 下载次数清零、白耗上传流量、旧链接短暂失效。
 * 所以这里要确认走的是 PATCH 而不是 DELETE+POST。
 */
class RenameAssetTest {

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
                webBaseUrl = base, apiBaseUrl = base, uploadsBaseUrl = base, clientId = "x",
            ),
            tokenProvider = { "gho_test" },
            httpClient = OkHttpClient(),
        )
    }

    private val assetJson = """
        {"id":42,"name":"new.apk","size":1024,"download_count":7,
         "browser_download_url":"https://x/y"}
    """.trimIndent()

    @Test
    fun `改名走 PATCH 且只改一条记录`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(assetJson))
        val asset = api().renameReleaseAsset("o", "r", 42, "new.apk")
        val req = server.takeRequest()
        assertEquals("必须是 PATCH，不能是删了重传", "PATCH", req.method)
        assertEquals("/repos/o/r/releases/assets/42", req.path)
        assertEquals("new.apk", asset.name)
        assertEquals("下载次数必须保留", 7, asset.downloadCount)
    }

    @Test
    fun `请求体把新名字放进 name 字段`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(assetJson))
        api().renameReleaseAsset("o", "r", 42, "new.apk")
        val sent = server.takeRequest().body.readUtf8()
        assertTrue(sent, sent.contains("\"name\":\"new.apk\""))
    }

    @Test
    fun `可以同时设置 label`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(assetJson))
        api().renameReleaseAsset("o", "r", 42, "new.apk", label = "安卓安装包")
        val sent = server.takeRequest().body.readUtf8()
        assertTrue(sent, sent.contains("\"label\":\"安卓安装包\""))
    }

    @Test
    fun `重名时给出能看懂的解释`() = runBlocking {
        // GitHub 返回 422 Validation Failed，直接抛给用户等于没说
        server.enqueue(
            MockResponse().setResponseCode(422)
                .setBody("""{"message":"Validation Failed","errors":[{"message":"already_exists"}]}""")
        )
        try {
            api().renameReleaseAsset("o", "r", 42, "dup.apk")
            fail("应当抛异常")
        } catch (e: AuthError) {
            assertTrue(e.message!!, e.message!!.contains("同名"))
        }
    }

    @Test
    fun `空名字本地就拦住`() = runBlocking {
        try {
            api().renameReleaseAsset("o", "r", 42, "   ")
            fail("空名应当被拒绝")
        } catch (e: AuthError) {
            assertTrue(e.message!!.contains("不能为空"))
        }
        assertEquals("不该发请求", 0, server.requestCount)
    }

    @Test
    fun `名字里的引号被正确转义`() = runBlocking {
        // 附件名可能含引号，手拼 JSON 不转义会得到非法请求体
        server.enqueue(MockResponse().setResponseCode(200).setBody(assetJson))
        api().renameReleaseAsset("o", "r", 42, "a\"b.apk")
        val sent = server.takeRequest().body.readUtf8()
        assertTrue(sent, sent.contains("a\\\"b.apk"))
    }
}
