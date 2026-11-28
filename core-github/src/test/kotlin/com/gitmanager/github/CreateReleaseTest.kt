package com.gitmanager.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * 创建发行版的请求构造。
 *
 * 这里必须逐字段钉住，因为 GitHub 的 /releases 接口对字段非常挑剔：
 *   - 字段名写成 tagName（驼峰）不会报错，只会被**静默忽略**，
 *     然后返回 422「tag_name is missing」—— 排查起来极浪费时间
 *   - draft=true 时同时传 make_latest 会 422
 *   - 发布说明里的引号/换行没转义会直接产生非法 JSON
 */
class CreateReleaseTest {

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
            config = GithubConfig(webBaseUrl = base, apiBaseUrl = base, clientId = "x"),
            tokenProvider = { "gho_test" },
            httpClient = OkHttpClient(),
        )
    }

    private val releaseBody = """{"id":1,"tag_name":"v1.0.0","name":"第一个版本",
        "body":"说明","draft":false,"prerelease":false,"assets":[]}"""

    private fun takeJson(): JsonObject {
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/repos/me/demo/releases", req.path)
        return DeviceFlowClient.defaultJson()
            .parseToJsonElement(req.body.readUtf8()).jsonObject
    }

    @Test
    fun `基本发布发出正确的字段`() = runBlocking {
        server.enqueue(MockResponse().setBody(releaseBody))

        val r = api().createRelease(
            owner = "me",
            repo = "demo",
            tagName = "v1.0.0",
            name = "第一个版本",
            body = "说明",
        )

        assertEquals("v1.0.0", r.tagName)

        val json = takeJson()
        assertEquals("v1.0.0", json["tag_name"]!!.jsonPrimitive.content)
        assertEquals("第一个版本", json["name"]!!.jsonPrimitive.content)
        assertEquals("说明", json["body"]!!.jsonPrimitive.content)
        assertFalse(json["draft"]!!.jsonPrimitive.boolean)
        assertFalse(json["prerelease"]!!.jsonPrimitive.boolean)
        assertEquals("true", json["make_latest"]!!.jsonPrimitive.content)
    }

    @Test
    fun `草稿不发送 make_latest`() = runBlocking {
        // GitHub 对 draft + make_latest 组合返回 422，
        // 所以草稿时这个字段必须完全不出现
        server.enqueue(MockResponse().setBody(releaseBody))
        api().createRelease(owner = "me", repo = "demo", tagName = "v1", draft = true)

        val json = takeJson()
        assertTrue(json["draft"]!!.jsonPrimitive.boolean)
        assertFalse("草稿不应带 make_latest", "make_latest" in json)
    }

    @Test
    fun `预发布标记正确传递`() = runBlocking {
        server.enqueue(MockResponse().setBody(releaseBody))
        api().createRelease(owner = "me", repo = "demo", tagName = "v1", prerelease = true)

        assertTrue(takeJson()["prerelease"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `不是 latest 时传 false 字符串`() = runBlocking {
        server.enqueue(MockResponse().setBody(releaseBody))
        api().createRelease(owner = "me", repo = "demo", tagName = "v1", makeLatest = false)

        assertEquals("false", takeJson()["make_latest"]!!.jsonPrimitive.content)
    }

    @Test
    fun `target_commitish 用于指定建 tag 的分支`() = runBlocking {
        server.enqueue(MockResponse().setBody(releaseBody))
        api().createRelease(
            owner = "me", repo = "demo", tagName = "v1", targetCommitish = "main",
        )

        assertEquals("main", takeJson()["target_commitish"]!!.jsonPrimitive.content)
    }

    @Test
    fun `没有说明时不发送空 body 字段`() = runBlocking {
        // 传 "" 和省略字段在 GitHub 上结果不同：
        // 传空串会把已有的说明清空（编辑场景），新建时省略更合适
        server.enqueue(MockResponse().setBody(releaseBody))
        api().createRelease(owner = "me", repo = "demo", tagName = "v1")

        val json = takeJson()
        assertFalse("body" in json)
        assertFalse("name" in json)
    }

    @Test
    fun `发布说明里的引号换行反斜杠被正确转义`() = runBlocking {
        server.enqueue(MockResponse().setBody(releaseBody))

        val tricky = "标题带\"引号\"\n第二行\t制表\\反斜杠"
        api().createRelease(owner = "me", repo = "demo", tagName = "v1", body = tricky)

        // 能被 JSONObject 解析就说明 JSON 合法；再用 getString 确认内容没被破坏
        val json = takeJson()
        assertEquals(tricky, json["body"]!!.jsonPrimitive.content)
    }

    @Test
    fun `422 时抛出可读错误而不是原始 JSON`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(422).setBody(
                """{"message":"Validation Failed","errors":[{"resource":"Release","code":"custom","field":"tag_name","message":"tag_name is not a valid tag"}]}"""
            )
        )

        try {
            api().createRelease(owner = "me", repo = "demo", tagName = "bad tag")
            fail("应当抛出异常")
        } catch (e: AuthError) {
            val text = e.message.orEmpty()
            assertTrue("应带上字段级原因，实际：$text", text.contains("tag", ignoreCase = true))
        }
    }
}
