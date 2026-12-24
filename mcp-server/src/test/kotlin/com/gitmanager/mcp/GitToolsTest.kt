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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 本地仓库（git）工具。
 *
 * 跑在真 JGit 上、操作临时目录里的真仓库 —— 这批工具干的就是改仓库，
 * mock 测出来的是"我以为它调了什么"。
 */
class GitToolsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeSource(
        private val repos: List<File>,
        private val currentPath: String? = null,
    ) : LocalRepos {
        override fun recent(): List<String> = repos.map { it.absolutePath }
        override fun current(): String? = currentPath ?: repos.firstOrNull()?.absolutePath
        override fun defaultIdentity(): Pair<String, String> = "张三" to "z@e.com"
    }

    private fun env(
        repos: List<File> = emptyList(),
        current: String? = null,
        danger: DangerPolicy = DangerPolicy.Allow,
        withRepos: Boolean = true,
    ) = ToolEnv(
        token = "gho_t",
        config = GithubConfig(),
        httpClient = OkHttpClient(),
        repos = if (withRepos) FakeSource(repos, current) else null,
        danger = danger,
    )

    private fun registry(e: ToolEnv = env(), writes: Boolean = true): ToolRegistry =
        ToolContext(e).registry(includeWrites = writes)

    private fun call(
        name: String,
        args: String = "{}",
        e: ToolEnv = env(),
        writes: Boolean = true,
    ): String = runBlocking {
        val tool = registry(e, writes).find(name)!!
        val argsObj = Json.parseToJsonElement(args) as JsonObject
        validateAgainstSchema(tool.inputSchema, argsObj)
        tool.handler(Args(argsObj))
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    /** 建一个有初始提交的真仓库。*/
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

    // ------------------------------------------------------------ 注册

    @Test
    fun `只读注册表里有 git 只读工具、没有 git 写工具`() {
        val reg = registry(writes = false)
        listOf("list_local_repos", "repo_status", "repo_diff", "repo_log", "repo_list_branches")
            .forEach { assertTrue("缺少只读工具 $it", reg.find(it) != null) }
        listOf("git_stage", "git_commit", "git_push").forEach {
            assertNull("只读时不该有写工具 $it", reg.find(it))
        }
        reg.all().filter { it.name.startsWith("git_") || it.name.startsWith("repo_") }
            .forEach { assertTrue("${it.name} 必须标只读", it.readOnly) }
    }

    @Test
    fun `打开写操作后 git 写工具全部注册且标为非只读`() {
        val tools = registry(writes = true).all().filter {
            it.name.startsWith("git_")
        }
        assertEquals(
            setOf(
                "git_stage", "git_unstage", "git_commit",
                "git_create_branch", "git_checkout_branch", "git_fetch", "git_push",
                "git_tag_create", "git_push_tags",
            ),
            tools.map { it.name }.toSet(),
        )
        tools.forEach { assertFalse("${it.name} 必须标 readOnly=false", it.readOnly) }
    }

    @Test
    fun `没有 LocalRepos 时不注册 git 工具（桌面版）`() {
        val reg = registry(env(withRepos = false), writes = true)
        assertTrue(reg.find("repo_status") == null)
        assertTrue(reg.find("git_commit") == null)
        // GitHub 只读工具仍在
        assertTrue(reg.find("list_repos") != null)
    }

    @Test
    fun `只有 git_push 标了 destructive`() {
        val d = registry(writes = true).all().filter { it.destructive }.map { it.name }
        assertEquals(listOf("git_push"), d)
    }

    // ------------------------------------------------------------ 仓库解析

    @Test
    fun `不传 repo 时用 App 当前打开的仓库`() {
        val dir = initRepo()
        val out = json(call("repo_status", e = env(listOf(dir))))
        assertEquals(dir.absolutePath, out["repo"]!!.jsonPrimitive.content)
    }

    @Test
    fun `repo 传目录名也能解析`() {
        val dir = initRepo()
        val out = json(call("repo_status", """{"repo":"${dir.name}"}""", env(listOf(dir))))
        assertEquals(dir.absolutePath, out["repo"]!!.jsonPrimitive.content)
    }

    @Test
    fun `找不到仓库时报错并列出可用的`() {
        val dir = initRepo()
        val e = runCatching { call("repo_status", """{"repo":"nope"}""", env(listOf(dir))) }
            .exceptionOrNull()
        assertTrue(e is ToolException)
        assertTrue("要提示可用的仓库：${e!!.message}", e.message!!.contains(dir.name))
    }

    @Test
    fun `App 里没打开过仓库时提示先打开一个`() {
        val e = runCatching { call("repo_status", e = env(emptyList())) }.exceptionOrNull()
        assertTrue(e is ToolException)
        assertTrue(e!!.message!!.contains("本地仓库"))
    }

    @Test
    fun `传一个不是 git 仓库的绝对路径会明确报错`() {
        val plain = tmp.newFolder("not-a-repo")
        val e = runCatching {
            call("repo_status", """{"repo":"${plain.absolutePath}"}""", env(emptyList()))
        }.exceptionOrNull()
        assertTrue(e is ToolException)
        assertTrue(e!!.message!!.contains(".git"))
    }

    // ------------------------------------------------------------ 只读工具

    @Test
    fun `list_local_repos 列出仓库与当前分支`() {
        val dir = initRepo()
        val out = json(call("list_local_repos", e = env(listOf(dir))))
        val repos = out["repos"]!!.jsonArray
        assertEquals(1, repos.size)
        val r = repos[0].jsonObject
        assertEquals(dir.absolutePath, r["path"]!!.jsonPrimitive.content)
        assertEquals("true", r["is_repo"]!!.jsonPrimitive.content)
        assertTrue("要能看出当前分支", r.containsKey("branch"))
    }

    @Test
    fun `repo_status 报出分支与改动文件`() {
        val dir = initRepo()
        File(dir, "README.md").writeText("# 改过了\n")

        val out = json(call("repo_status", e = env(listOf(dir))))
        // JGit init 的默认分支名可能随版本不同（master/main），不写死
        assertTrue(out["branch"]!!.jsonPrimitive.content.isNotBlank())
        assertEquals("false", out["can_commit"]!!.jsonPrimitive.content)
        val files = out["files"]!!.jsonArray
        val changed = files.map { it.jsonObject }.first { it["path"]!!.jsonPrimitive.content == "README.md" }
        assertEquals("Modified", changed["state"]!!.jsonPrimitive.content)
    }

    @Test
    fun `repo_diff 给出改动文本并单独列出未跟踪文件`() {
        val dir = initRepo()
        File(dir, "README.md").writeText("# 新内容\n")
        File(dir, "notes.txt").writeText("还没 add\n")

        val text = call("repo_diff", e = env(listOf(dir)))
        assertTrue("要看到改动的减号行：$text", text.contains("-# demo"))
        assertTrue("要看到改动的新行：$text", text.contains("+# 新内容"))
        assertTrue("未跟踪文件要单独列出来：$text", text.contains("?? notes.txt"))
    }

    @Test
    fun `repo_log 返回最近的提交`() {
        val dir = initRepo()
        val out = json(call("repo_log", """{"limit":5}""", env(listOf(dir))))
        val commits = out["commits"]!!.jsonArray
        assertTrue(commits.isNotEmpty())
        assertEquals("init", commits[0].jsonObject["subject"]!!.jsonPrimitive.content)
    }

    @Test
    fun `repo_list_branches 标出当前分支`() {
        val dir = initRepo()
        val out = json(call("repo_list_branches", e = env(listOf(dir))))
        val cur = out["branches"]!!.jsonArray.map { it.jsonObject }
            .first { it["current"]!!.jsonPrimitive.content == "true" }
        assertEquals(out["current"]!!.jsonPrimitive.content, cur["name"]!!.jsonPrimitive.content)
    }

    // ------------------------------------------------------------ 写工具

    @Test
    fun `stage 之后 can_commit 为真，commit 后出现在 log 里`() {
        val dir = initRepo()
        File(dir, "README.md").writeText("# 第二次\n")

        val staged = json(call("git_stage", """{"paths":["README.md"]}""", env(listOf(dir))))
        assertEquals("true", staged["can_commit"]!!.jsonPrimitive.content)

        val committed = json(
            call("git_commit", """{"message":"改一下 README"}""", env(listOf(dir)))
        )
        assertTrue(committed["sha"]!!.jsonPrimitive.content.length >= 40)

        val log = json(call("repo_log", e = env(listOf(dir))))
        assertEquals(
            "改一下 README",
            log["commits"]!!.jsonArray[0].jsonObject["subject"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `git_stage 既没 paths 也没 all 时报错`() {
        val dir = initRepo()
        val e = runCatching { call("git_stage", "{}", env(listOf(dir))) }.exceptionOrNull()
        assertTrue(e is ToolException)
    }

    @Test
    fun `all=true 暂存全部改动`() {
        val dir = initRepo()
        File(dir, "README.md").writeText("# 改了\n")
        val out = json(call("git_stage", """{"all":true}""", env(listOf(dir))))
        assertTrue(out["staged"]!!.jsonArray.any { it.jsonPrimitive.content == "README.md" })
    }

    @Test
    fun `git_unstage 取消暂存后不能提交`() {
        val dir = initRepo()
        File(dir, "README.md").writeText("# 改了\n")
        call("git_stage", """{"all":true}""", env(listOf(dir)))
        val out = json(
            call("git_unstage", """{"paths":["README.md"]}""", env(listOf(dir)))
        )
        assertEquals("false", out["can_commit"]!!.jsonPrimitive.content)
        assertTrue(out["staged"]!!.jsonArray.isEmpty())
    }

    @Test
    fun `git_commit 没暂存内容时失败`() {
        val dir = initRepo()
        val e = runCatching {
            call("git_commit", """{"message":"空提交"}""", env(listOf(dir)))
        }.exceptionOrNull()
        assertTrue("应该是可读的 ToolException：$e", e is ToolException)
    }

    @Test
    fun `git_commit 缺 message 被 schema 拦住`() {
        val dir = initRepo()
        val e = runCatching { call("git_commit", "{}", env(listOf(dir))) }.exceptionOrNull()
        assertTrue(e is ToolException)
        assertTrue(e!!.message!!.contains("message"))
    }

    @Test
    fun `提交者身份用 App 记住的那个`() {
        val dir = initRepo()
        File(dir, "README.md").writeText("# 改了\n")
        call("git_stage", """{"all":true}""", env(listOf(dir)))
        val out = json(call("git_commit", """{"message":"用默认身份"}""", env(listOf(dir))))
        assertTrue(out.containsKey("sha"))
        val log = json(call("repo_log", e = env(listOf(dir))))
        assertEquals(
            "张三",
            log["commits"]!!.jsonArray[0].jsonObject["author"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `git_create_branch 建完默认就切过去`() {
        val dir = initRepo()
        val out = json(
            call("git_create_branch", """{"name":"feature/x"}""", env(listOf(dir)))
        )
        assertEquals("feature/x", out["branch"]!!.jsonPrimitive.content)
        assertEquals("true", out["checked_out"]!!.jsonPrimitive.content)

        val status = json(call("repo_status", e = env(listOf(dir))))
        assertEquals("feature/x", status["branch"]!!.jsonPrimitive.content)
    }

    @Test
    fun `git_checkout_branch 切回原分支`() {
        val dir = initRepo()
        val status0 = json(call("repo_status", e = env(listOf(dir))))
        val base = status0["branch"]!!.jsonPrimitive.content
        call("git_create_branch", """{"name":"tmp-branch"}""", env(listOf(dir)))
        val out = json(call("git_checkout_branch", """{"name":"$base"}""", env(listOf(dir))))
        assertEquals(base, out["branch"]!!.jsonPrimitive.content)
    }

    @Test
    fun `git_checkout_branch 切不存在的分支给可读错误`() {
        val dir = initRepo()
        val e = runCatching {
            call("git_checkout_branch", """{"name":"no-such-branch"}""", env(listOf(dir)))
        }.exceptionOrNull()
        assertTrue(e is ToolException)
    }

    @Test
    fun `force push 在需要验证安全密码时被拒绝`() {
        val dir = initRepo()
        val deny = DangerPolicy { true }
        val e = runCatching {
            call("git_push", """{"force":true}""", env(listOf(dir), danger = deny))
        }.exceptionOrNull()
        assertTrue(e is ToolException)
        assertTrue("要说清是安全密码的问题：${e!!.message}", e.message!!.contains("安全密码"))
    }

    @Test
    fun `push 到没配置远端的仓库给可读错误`() {
        val dir = initRepo()
        val e = runCatching { call("git_push", "{}", env(listOf(dir))) }.exceptionOrNull()
        assertTrue(e is ToolException)
        // 不能是 "push 失败：Exception" 这种，要带上仓库自己给的解释
        assertTrue(e!!.message!!.isNotBlank())
    }
}
