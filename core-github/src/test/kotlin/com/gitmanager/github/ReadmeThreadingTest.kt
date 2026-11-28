package com.gitmanager.github

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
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
 * 回归测试：仓库详情页闪退。
 *
 * 根因是 RepoDetailApi.readme() 缺少 withContext(Dispatchers.IO)，
 * OkHttp 同步请求直接跑在主线程，触发 NetworkOnMainThreadException。
 *
 * 断言方式：在 OkHttp Interceptor 里记录**客户端执行线程**。
 * Interceptor 运行在真正发起请求的线程上，能准确反映是否切了 IO。
 * （不用 MockWebServer 的 dispatcher 记录——那跑在服务端线程，
 *   永远不同于调用线程，等于没有断言力。）
 */
class ReadmeThreadingTest {

    private lateinit var server: MockWebServer
    private val requestThreads = mutableListOf<String>()

    @Before
    fun setUp() {
        requestThreads.clear()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun api(): RepoDetailApi {
        val recorder = Interceptor { chain ->
            requestThreads += Thread.currentThread().name
            chain.proceed(chain.request())
        }
        return RepoDetailApi(
            config = GithubConfig(
                clientId = "",
                apiBaseUrl = server.url("").toString().trimEnd('/'),
                useDoh = false,
            ),
            tokenProvider = { "test-token" },
            httpClient = OkHttpClient.Builder().addInterceptor(recorder).build(),
        )
    }

    @Test
    fun readme_runs_off_calling_thread() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("# Hello"))

        val caller = Thread.currentThread().name
        val text = api().readme("octocat", "hello-world")

        assertEquals("# Hello", text)
        assertEquals(1, requestThreads.size)
        assertTrue(
            "README 请求必须在非调用线程执行，实际 调用=$caller 执行=${requestThreads[0]}",
            requestThreads[0] != caller
        )
    }

    @Test
    fun readme_404_is_not_an_error() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))
        assertNull("无 README 应返回 null，而不是抛异常", api().readme("octocat", "empty"))
    }

    @Test
    fun readme_401_maps_to_bad_credentials() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}"""))
        val e = runCatching { api().readme("octocat", "x") }.exceptionOrNull()
        assertTrue("应映射为 AuthError.BadCredentials，实际 $e", e is AuthError.BadCredentials)
    }

    @Test
    fun branches_and_commits_also_off_calling_thread() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))

        val caller = Thread.currentThread().name
        val a = api()
        a.branches("octocat", "hello-world")
        a.commits("octocat", "hello-world")

        assertEquals(2, requestThreads.size)
        requestThreads.forEach {
            assertTrue("网络请求不得在调用线程执行，实际 $it", it != caller)
        }
    }
}
