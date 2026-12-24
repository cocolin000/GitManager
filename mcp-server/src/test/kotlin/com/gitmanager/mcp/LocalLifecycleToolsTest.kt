package com.gitmanager.mcp

import com.gitmanager.git.GitRepo
import com.gitmanager.github.GithubConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 仓库生命周期（建仓库 / clone / 连接 / 设 remote）、文件读写、发布。
 *
 * 这三块合起来才是"从零到发布"的完整链路：
 * 建远端 → clone → 写代码 → 提交 → 打标签 → 建 release → 传 APK。
 */
class LocalLifecycleToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    /** 记录 remember 的假来源。*/
    private class FakeRepos(
        private val repos: List<File> = emptyList(),
        private val cloneParent: File? = null,
    ) : LocalRepos {
        val remembered = mutableListOf<String>()
        override fun recent(): List<String> = repos.map { it.absolutePath }
        override fun defaultIdentity(): Pair<String, String> = "张三" to "z@e.com"
        override fun remember(path: String) { remembered += path }
        override fun defaultCloneParent(): File = cloneParent ?: File(System.getProperty("java.io.tmpdir")!!)
    }

    private fun base(): String = server.url("/").toString().trimEnd('/')

    private fun env(
        repos: List<File> = emptyList(),
        source: LocalRepos? = null,
        danger: DangerPolicy = DangerPolicy.Allow,
    ) = ToolEnv(
        token = "gho_t",
        config = GithubConfig(
            apiBaseUrl = base(),
            webBaseUrl = base(),
            uploadsBaseUrl = base(),
            clientId = "x",
        ),
        httpClient = OkHttpClient(),
        repos = source ?: FakeRepos(repos),
        danger = danger,
    )

    private fun call(name: String, args: String = "{}", e: ToolEnv = env()): String = runBlocking {
        val tool = ToolContext(e).registry(includeWrites = true).find(name)!!
        val argsObj = Json.parseToJsonElement(args) as JsonObject
        validateAgainstSchema(tool.inputSchema, argsObj)
        tool.handler(Args(argsObj))
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun initRepo(files: Map<String, String> = mapOf("README.md" to "# demo\n")): File {
        val dir = tmp.newFolder("repo-${System.nanoTime()}")
        GitRepo.openOrInit(dir, initIfNeeded = true).use { r ->
            files.forEach { (n, c) ->
                File(dir, n).apply { parentFile?.mkdirs(); writeText(c) }
            }
            r.stageAll()
            r.commit("init", "张三", "z@e.com")
        }
        return dir
    }

    private fun setOrigin(dir: File, url: String) {
        GitRepo.openOrInit(dir).use { it.setRemote("origin", url) }
    }

    // ------------------------------------------------------------ create_repo

    @Test
    fun `create_repo 发 POST 到 user-repos 并返回 clone_url`() {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"id":1,"name":"newrepo","full_name":"octocat/newrepo","private":true,
                     "clone_url":"https://github.com/octocat/newrepo.git","default_branch":"main"}"""
            )
        )
        val out = json(call("create_repo", """{"name":"newrepo","private":true}"""))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/user/repos", req.path)
        assertTrue(req.body.readUtf8().contains("\"private\":true"))
        assertEquals("octocat/newrepo", out["full_name"]!!.jsonPrimitive.content)
        assertEquals("https://github.com/octocat/newrepo.git", out["clone_url"]!!.jsonPrimitive.content)
    }

    @Test
    fun `create_repo 拒绝非法仓库名（不发请求）`() {
        val e = runCatching { call("create_repo", """{"name":"中文名字"}""") }.exceptionOrNull()
        assertTrue(e != null)
        assertEquals(0, server.requestCount)
    }

    // ------------------------------------------------------------ clone_repo

    @Test
    fun `clone_repo 克隆成功后登记进最近列表`() {
        val origin = initRepo()
        val parent = tmp.newFolder("clone-parent")
        val src = FakeRepos(cloneParent = parent)

        val out = json(
            call(
                "clone_repo",
                """{"url":"file://${origin.absolutePath}"}""",
                env(source = src),
            )
        )
        val path = out["path"]!!.jsonPrimitive.content
        assertTrue("要真的克隆出文件", File(path, "README.md").isFile)
        assertTrue("必须登记（否则下次按名字找不到）", src.remembered.contains(path))
    }

    @Test
    fun `clone_repo 拒绝非空目录`() {
        val origin = initRepo()
        val parent = tmp.newFolder("clone-parent2")
        File(parent, "taken").mkdirs()
        File(parent, "taken/x.txt").writeText("x")

        val e = runCatching {
            call(
                "clone_repo",
                """{"url":"file://${origin.absolutePath}","parent_dir":"${parent.absolutePath}","name":"taken"}""",
                env(source = FakeRepos(cloneParent = parent)),
            )
        }.exceptionOrNull()
        assertTrue(e is ToolException)
        assertTrue(e!!.message!!.contains("不为空"))
    }

    @Test
    fun `clone_repo 地址不合法时给出可读错误`() {
        val e = runCatching {
            call("clone_repo", """{"url":"这不是地址"}""", env())
        }.exceptionOrNull()
        assertTrue(e is ToolException)
        assertTrue(e!!.message!!.contains("地址"))
    }

    // ------------------------------------------------------------ repo_connect

    @Test
    fun `repo_connect 校验并登记已有仓库`() {
        val dir = initRepo()
        val src = FakeRepos()
        val out = json(call("repo_connect", """{"path":"${dir.absolutePath}"}""", env(source = src)))
        assertEquals(dir.absolutePath, out["path"]!!.jsonPrimitive.content)
        assertTrue(src.remembered.contains(dir.absolutePath))
        assertTrue(out.containsKey("branch"))
    }

    @Test
    fun `repo_connect 拒绝不是仓库的目录`() {
        val plain = tmp.newFolder("plain")
        val e = runCatching {
            call("repo_connect", """{"path":"${plain.absolutePath}"}""", env())
        }.exceptionOrNull()
        assertTrue(e is ToolException)
    }

    @Test
    fun `repo_connect 拒绝相对路径`() {
        val e = runCatching { call("repo_connect", """{"path":"relative/dir"}""", env()) }
            .exceptionOrNull()
        assertTrue(e is ToolException)
    }

    // ------------------------------------------------------------ repo_set_remote

    @Test
    fun `repo_set_remote 归一化简写地址并写入配置`() {
        val dir = initRepo()
        val out = json(
            call(
                "repo_set_remote",
                """{"url":"octocat/hello"}""",
                env(listOf(dir)),
            )
        )
        assertEquals("https://github.com/octocat/hello", out["url"]!!.jsonPrimitive.content)
        val remotes = GitRepo.openOrInit(dir).use { it.remotes() }
        assertTrue(remotes.any { it.name == "origin" && it.url.contains("github.com/octocat/hello") })
    }

    @Test
    fun `repo_set_remote 拒绝乱七八糟的地址`() {
        val dir = initRepo()
        val e = runCatching {
            call("repo_set_remote", """{"url":"@@@"}""", env(listOf(dir)))
        }.exceptionOrNull()
        assertTrue(e is ToolException)
    }

    // ------------------------------------------------------------ 文件读写

    @Test
    fun `file_write 建文件 file_read 读回 file_list 能看到 file_delete 删掉`() {
        val dir = initRepo()
        val e = env(listOf(dir))

        val w = json(call("file_write", """{"path":"src/A.kt","content":"fun a() = 1"}""", e))
        assertEquals("true", w["created"]!!.jsonPrimitive.content)
        assertTrue(File(dir, "src/A.kt").isFile)

        val r = json(call("file_read", """{"path":"src/A.kt"}""", e))
        assertEquals("fun a() = 1", r["content"]!!.jsonPrimitive.content)

        val l = json(call("file_list", """{"path":"src"}""", e))
        assertTrue(
            l["entries"]!!.jsonArray.any { it.jsonObject["name"]!!.jsonPrimitive.content == "A.kt" }
        )

        call("file_delete", """{"path":"src/A.kt"}""", e)
        assertFalse(File(dir, "src/A.kt").exists())
    }

    @Test
    fun `file_write 覆盖已有文件时 created 为 false`() {
        val dir = initRepo()
        val e = env(listOf(dir))
        val out = json(call("file_write", """{"path":"README.md","content":"# 改了"}""", e))
        assertEquals("false", out["created"]!!.jsonPrimitive.content)
        assertEquals("# 改了", File(dir, "README.md").readText())
    }

    @Test
    fun `写出来的文件会出现在 repo_status 里`() {
        val dir = initRepo()
        val e = env(listOf(dir))
        call("file_write", """{"path":"new.txt","content":"hi"}""", e)
        val st = json(call("repo_status", "{}", e))
        assertTrue(
            st["files"]!!.jsonArray.any {
                it.jsonObject["path"]!!.jsonPrimitive.content == "new.txt"
            }
        )
    }

    @Test
    fun `file_list 跳过 git 目录`() {
        val dir = initRepo()
        val out = json(call("file_list", "{}", env(listOf(dir))))
        val names = out["entries"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertFalse(".git 不该出现在列表里", names.contains(".git"))
        assertTrue(names.contains("README.md"))
    }

    // ------------------------------------------------------------ 越界防护

    @Test
    fun `路径逃逸被拒绝`() {
        val dir = initRepo()
        val e = env(listOf(dir))
        listOf(
            "../outside.txt",
            "src/../../outside.txt",
            "/etc/passwd",
        ).forEach { bad ->
            val err = runCatching {
                call("file_write", """{"path":"$bad","content":"x"}""", e)
            }.exceptionOrNull()
            assertTrue("必须拦住：$bad（实际：$err）", err is ToolException)
        }
    }

    @Test
    fun `不能动 git 目录里的文件`() {
        val dir = initRepo()
        val e = env(listOf(dir))
        val err = runCatching {
            call("file_read", """{"path":".git/config"}""", e)
        }.exceptionOrNull()
        assertTrue(err is ToolException)
        assertTrue(err!!.message!!.contains(".git"))
    }

    @Test
    fun `二进制文件不给读`() {
        val dir = initRepo()
        File(dir, "blob.bin").writeBytes(byteArrayOf(1, 0, 2, 3, 0, 5))
        val err = runCatching {
            call("file_read", """{"path":"blob.bin"}""", env(listOf(dir)))
        }.exceptionOrNull()
        assertTrue(err is ToolException)
        assertTrue(err!!.message!!.contains("二进制"))
    }

    @Test
    fun `不存在的文件读时报错`() {
        val dir = initRepo()
        val err = runCatching {
            call("file_read", """{"path":"nope.txt"}""", env(listOf(dir)))
        }.exceptionOrNull()
        assertTrue(err is ToolException)
    }

    @Test
    fun `file_delete 不删目录`() {
        val dir = initRepo()
        val err = runCatching {
            call("file_delete", """{"path":"src"}""", env(listOf(dir)))
        }.exceptionOrNull()
        assertTrue(err is ToolException || !File(dir, "src").exists())
    }

    // ------------------------------------------------------------ 标签

    @Test
    fun `git_tag_create 在本地建出标签`() {
        val dir = initRepo()
        val out = json(
            call("git_tag_create", """{"name":"v1.0.0","message":"首个版本"}""", env(listOf(dir)))
        )
        assertEquals("v1.0.0", out["name"]!!.jsonPrimitive.content)
        val tags = GitRepo.openOrInit(dir).use { it.tags() }
        assertTrue(tags.any { it.name == "v1.0.0" && it.annotated })
    }

    @Test
    fun `git_push_tags 在没有远端时给可读错误`() {
        val dir = initRepo()
        GitRepo.openOrInit(dir).use { it.createTag("v1.0.0", "x", authorName = "a", authorEmail = "a@b.c") }
        val err = runCatching {
            call("git_push_tags", "{}", env(listOf(dir)))
        }.exceptionOrNull()
        assertTrue(err is ToolException)
        assertTrue(err!!.message!!.contains("远程"))
    }

    // ------------------------------------------------------------ 发布

    @Test
    fun `create_release 按 origin 解析 owner repo 并发 POST`() {
        val dir = initRepo()
        setOrigin(dir, "https://github.com/octocat/hello.git")
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"id":7,"tag_name":"v1.0.0","name":"1.0.0","draft":false,
                     "prerelease":false,"assets":[],"created_at":"2024-05-01T10:00:00Z"}"""
            )
        )
        val out = json(
            call(
                "create_release",
                """{"tag_name":"v1.0.0","title":"1.0.0","body":"说明"}""",
                env(listOf(dir)),
            )
        )
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/repos/octocat/hello/releases", req.path)
        val body = req.body.readUtf8()
        assertTrue(body.contains("v1.0.0"))
        assertEquals("7", out["id"]!!.jsonPrimitive.content)
        assertEquals("octocat", out["owner"]!!.jsonPrimitive.content)
    }

    @Test
    fun `create_release 在没有 GitHub origin 时明确报错`() {
        val dir = initRepo()
        setOrigin(dir, "file:///tmp/somewhere")
        val err = runCatching {
            call("create_release", """{"tag_name":"v1.0.0"}""", env(listOf(dir)))
        }.exceptionOrNull()
        assertTrue(err is ToolException)
        assertTrue(err!!.message!!.contains("origin"))
    }

    @Test
    fun `upload_asset 按 tag 找 release 然后上传`() {
        val dir = initRepo()
        setOrigin(dir, "https://github.com/octocat/hello.git")
        val apk = File(tmp.root, "app-release.apk").apply { writeBytes(ByteArray(2048) { 7 }) }

        server.enqueue(
            MockResponse().setBody(
                """[{"id":7,"tag_name":"v1.0.0","name":"1.0.0","assets":[]}]"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"id":100,"name":"hello-1.0.0.apk","size":2048,
                     "browser_download_url":"https://example.com/a.apk",
                     "content_type":"application/vnd.android.package-archive"}"""
            )
        )

        val out = json(
            call(
                "upload_asset",
                """{"tag_name":"v1.0.0","file_path":"${apk.absolutePath}","asset_name":"hello-1.0.0.apk"}""",
                env(listOf(dir)),
            )
        )

        val listReq = server.takeRequest()
        assertEquals("GET", listReq.method)
        assertTrue(listReq.path!!.startsWith("/repos/octocat/hello/releases"))

        val upReq = server.takeRequest()
        assertEquals("POST", upReq.method)
        assertTrue(upReq.path!!.contains("/releases/7/assets"))
        assertTrue(upReq.path!!.contains("hello-1.0.0.apk"))
        assertEquals("100", out["asset_id"]!!.jsonPrimitive.content)
        assertEquals("2048", out["size"]!!.jsonPrimitive.content)
    }

    @Test
    fun `upload_asset 找不到对应 tag 的 release 时列出已有的`() {
        val dir = initRepo()
        setOrigin(dir, "https://github.com/octocat/hello.git")
        val apk = File(tmp.root, "app.apk").apply { writeText("x") }
        server.enqueue(MockResponse().setBody("""[{"id":7,"tag_name":"v9.9.9","assets":[]}]"""))
        val err = runCatching {
            call("upload_asset", """{"tag_name":"v1.0.0","file_path":"${apk.absolutePath}"}""", env(listOf(dir)))
        }.exceptionOrNull()
        assertTrue(err is ToolException)
        assertTrue(err!!.message!!.contains("v9.9.9"), )
    }

    @Test
    fun `upload_asset 文件不存在时先报错（不发请求）`() {
        val dir = initRepo()
        setOrigin(dir, "https://github.com/octocat/hello.git")
        val err = runCatching {
            call(
                "upload_asset",
                """{"tag_name":"v1.0.0","file_path":"/sdcard/nope.apk"}""",
                env(listOf(dir)),
            )
        }.exceptionOrNull()
        assertTrue(err is ToolException)
        assertEquals(0, server.requestCount)
    }
}
