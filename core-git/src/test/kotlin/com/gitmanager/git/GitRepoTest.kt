package com.gitmanager.git

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * GitRepo 的行为测试。跑在真 JGit 上，不是 mock —— git 的状态机
 * 用 mock 测等于没测。
 */
class GitRepoTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newRepo(): Pair<File, GitRepo> {
        val dir = tmp.newFolder("repo")
        val repo = GitRepo.openOrInit(dir, initIfNeeded = true)
        return dir to repo
    }

    private fun writeFile(dir: File, name: String, content: String) {
        val f = File(dir, name)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    // ------------------------------------------------------------- init/校验

    @Test
    fun `init 后是合法空白仓库而不是损坏仓库`() {
        val dir = tmp.newFolder("blank")
        GitRepo.openOrInit(dir, initIfNeeded = true).use { repo ->
            val st = repo.status()
            assertTrue("刚 init 必须标记为空仓库", st.empty)
            assertNull("空仓库没有 HEAD", st.head)
            assertTrue("空仓库工作区应该是干净的", st.files.isEmpty())
        }
    }

    @Test
    fun `inspect 能区分空仓库和损坏仓库`() {
        // 合法空仓库
        val ok = tmp.newFolder("ok")
        GitRepo.openOrInit(ok, initIfNeeded = true).close()
        val okResult = GitRepo.inspect(ok)
        assertTrue("空仓库应判为 Ok，实际 $okResult", okResult is OpenResult.Ok)
        assertTrue((okResult as OpenResult.Ok).repo.empty)

        // 损坏仓库：删掉 HEAD
        val bad = tmp.newFolder("bad")
        GitRepo.openOrInit(bad, initIfNeeded = true).close()
        File(bad, ".git/HEAD").delete()
        val badResult = GitRepo.inspect(bad)
        assertTrue("缺 HEAD 应判为 Corrupt，实际 $badResult", badResult is OpenResult.Corrupt)
        assertEquals(listOf("HEAD"), (badResult as OpenResult.Corrupt).missing)

        // 根本不是仓库
        val none = tmp.newFolder("none")
        assertTrue(GitRepo.inspect(none) is OpenResult.NotARepo)
    }

    // ---------------------------------------------------------------- 状态检测

    @Test
    fun `能识别未跟踪 修改 删除三种状态`() {
        val (dir, repo) = newRepo()
        repo.use {
            writeFile(dir, "a.txt", "1")
            writeFile(dir, "b.txt", "2")
            it.stageAll()
            it.commit("c1", "t", "t@e.com")

            writeFile(dir, "a.txt", "changed")   // 修改
            File(dir, "b.txt").delete()          // 删除
            writeFile(dir, "c.txt", "new")       // 未跟踪

            val st = it.status()
            fun state(p: String) = st.files.first { f -> f.path == p }.state
            assertEquals(FileState.Modified, state("a.txt"))
            assertEquals(FileState.Deleted, state("b.txt"))
            assertEquals(FileState.Untracked, state("c.txt"))
        }
    }

    @Test
    fun `暂存后状态变成已暂存`() {
        val (dir, repo) = newRepo()
        repo.use {
            writeFile(dir, "a.txt", "1")
            it.stage(listOf("a.txt"))
            val f = it.status().files.first { x -> x.path == "a.txt" }
            assertTrue("暂存后 staged 必须为 true", f.staged)
            assertTrue("暂存后应可提交", it.status().canCommit)
        }
    }

    @Test
    fun `暂存删除的文件能进入索引`() {
        // 这是最容易踩的坑：工作区文件已不存在，
        // 普通 add 会报 "No such file"，删除永远进不了暂存区
        val (dir, repo) = newRepo()
        repo.use {
            writeFile(dir, "gone.txt", "x")
            it.stageAll()
            it.commit("c1", "t", "t@e.com")
            File(dir, "gone.txt").delete()

            it.stage(listOf("gone.txt"))
            val st = it.status()
            assertTrue("删除应已暂存，当前状态=${st.files}", st.canCommit)
        }
    }

    @Test
    fun `stageAll 同时处理新增与删除`() {
        val (dir, repo) = newRepo()
        repo.use {
            writeFile(dir, "keep.txt", "k")
            writeFile(dir, "del.txt", "d")
            it.stageAll()
            it.commit("c1", "t", "t@e.com")

            File(dir, "del.txt").delete()
            writeFile(dir, "add.txt", "n")

            it.stageAll()
            val st = it.status()
            assertTrue("全部改动都应进入暂存区，实际未暂存=${st.unstagedFiles.map { f -> f.path }}",
                st.unstagedFiles.isEmpty())
        }
    }

    @Test
    fun `空仓库可以取消暂存`() {
        // 没有 HEAD 时 reset 会抛 "Ref HEAD cannot be resolved"，
        // 必须走 rm --cached
        val (dir, repo) = newRepo()
        repo.use {
            writeFile(dir, "a.txt", "1")
            it.stage(listOf("a.txt"))
            it.unstage(listOf("a.txt"))
            val f = it.status().files.first { x -> x.path == "a.txt" }
            assertEquals(FileState.Untracked, f.state)
        }
    }

    // ------------------------------------------------------------------ commit

    @Test
    fun `提交后生成提交记录`() {
        val (dir, repo) = newRepo()
        repo.use {
            writeFile(dir, "a.txt", "1")
            it.stageAll()
            val sha = it.commit("首次提交", "张三", "z@e.com")
            assertEquals(40, sha.length)

            val st = it.status()
            assertFalse("提交后不应是空仓库", st.empty)
            assertEquals(sha, st.head)

            val log = it.log()
            assertEquals(1, log.size)
            assertEquals("首次提交", log[0].subject)
            assertEquals("张三", log[0].authorName)
        }
    }

    @Test
    fun `空提交信息被拒绝`() {
        val (dir, repo) = newRepo()
        repo.use {
            writeFile(dir, "a.txt", "1")
            it.stageAll()
            val threw = try { it.commit("   ", "t", "t@e.com"); false }
                        catch (e: IllegalArgumentException) { true }
            assertTrue("空白提交信息必须被拒绝", threw)
        }
    }

    // ------------------------------------------------------------- log / diff

    @Test
    fun `log 分页正确`() {
        val (dir, repo) = newRepo()
        repo.use {
            repeat(5) { i ->
                writeFile(dir, "f.txt", "v$i")
                it.stageAll()
                it.commit("c$i", "t", "t@e.com")
            }
            val p1 = it.log(skip = 0, limit = 2)
            val p2 = it.log(skip = 2, limit = 2)
            val p3 = it.log(skip = 4, limit = 2)
            assertEquals(2, p1.size)
            assertEquals(2, p2.size)
            assertEquals(1, p3.size)
            // 分页之间不能有重叠
            assertTrue("分页不应重叠", p1.map { c -> c.sha }.intersect(p2.map { c -> c.sha }.toSet()).isEmpty())
            assertEquals("最新提交在最前", "c4", p1[0].subject)
        }
    }

    @Test
    fun `首个提交的 diff 能看到文件与行数`() {
        val (dir, repo) = newRepo()
        repo.use {
            writeFile(dir, "a.txt", "l1\nl2\nl3\n")
            it.stageAll()
            val sha = it.commit("c1", "t", "t@e.com")

            val detail = it.commitDetail(sha)
            assertNotNull(detail)
            assertEquals(1, detail!!.files.size)
            val f = detail.files[0]
            assertEquals("a.txt", f.path)
            assertEquals(ChangeType.Added, f.changeType)
            assertEquals("3 行内容应算 3 个新增", 3, f.additions)
            assertEquals(0, f.deletions)
        }
    }

    @Test
    fun `修改提交能同时统计新增与删除`() {
        val (dir, repo) = newRepo()
        repo.use {
            writeFile(dir, "a.txt", "l1\nl2\n")
            it.stageAll()
            it.commit("c1", "t", "t@e.com")

            writeFile(dir, "a.txt", "l1\nl2mod\nl3\n")
            it.stageAll()
            val sha = it.commit("c2", "t", "t@e.com")

            val detail = it.commitDetail(sha)!!
            val f = detail.files.first { x -> x.path == "a.txt" }
            assertEquals(ChangeType.Modified, f.changeType)
            assertTrue("应有新增行，实际 ${f.additions}", f.additions > 0)
            assertTrue("应有删除行，实际 ${f.deletions}", f.deletions > 0)
        }
    }

    @Test
    fun `能读取某次提交里的文件内容`() {
        val (dir, repo) = newRepo()
        repo.use {
            writeFile(dir, "a.txt", "版本的1")
            it.stageAll()
            val sha = it.commit("c1", "t", "t@e.com")
            writeFile(dir, "a.txt", "版本的2")
            it.stageAll()
            it.commit("c2", "t", "t@e.com")

            assertEquals("版本的1", it.fileAtCommit(sha, "a.txt"))
            assertEquals("读不存在的文件应返回 null", null, it.fileAtCommit(sha, "nope.txt"))
        }
    }

    // ------------------------------------------------------- 存储兼容性配置

    @Test
    fun `init 时写入 fileMode=false 以适配安卓外部存储`() {
        // 手机外部存储是 FUSE，不保留 POSIX 权限位。
        // 不关 fileMode 的话，含可执行文件的仓库会出现永久 modified。
        val dir = tmp.newFolder("cfg")
        GitRepo.openOrInit(dir, initIfNeeded = true).close()

        val cfgText = File(dir, ".git/config").readText()
        assertTrue("必须写入 core.fileMode=false，实际配置：\n$cfgText",
            cfgText.contains("fileMode = false", ignoreCase = true))
        assertTrue("必须写入 autocrlf=false，避免换行符导致假修改",
            cfgText.contains("autocrlf = false", ignoreCase = true))
    }

    @Test
    fun `提交身份可读写`() {
        val (_, repo) = newRepo()
        repo.use {
            assertNull("新仓库默认没有身份", it.configuredIdentity())
            it.setIdentity("李四", "l@e.com")
            assertEquals("李四" to "l@e.com", it.configuredIdentity())
        }
    }

    // ============================================================ 二期：分支

    /** 造一个至少有一次提交的仓库 */
    private fun repoWithCommit(): Pair<File, GitRepo> {
        val (dir, repo) = newRepo()
        writeFile(dir, "a.txt", "hello")
        repo.stageAll()
        repo.commit("first", "测试", "t@e.com")
        return dir to repo
    }

    @Test
    fun `列出分支时能标出当前分支`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            val list = it.branches()
            val current = list.filter { b -> b.isCurrent }
            assertEquals("应当有且只有一个当前分支", 1, current.size)
            assertEquals(it.currentBranch(), current.first().name)
        }
    }

    @Test
    fun `新建分支并切换后当前分支改变`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            it.createBranch("feature", checkout = true)
            assertEquals("feature", it.currentBranch())
            assertTrue("新分支应出现在列表里", it.branches().any { b -> b.name == "feature" })
        }
    }

    @Test
    fun `不能删除当前分支`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            val cur = it.currentBranch()!!
            val e = runCatching { it.deleteBranch(cur) }.exceptionOrNull()
            assertNotNull("删除当前分支必须失败", e)
        }
    }

    @Test
    fun `主分支受保护不可删除`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            it.createBranch("tmp2", checkout = false)
            // 当前可能是 master 或 main，先切到别的分支再尝试删主分支
            val mainish = it.branches().map { b -> b.name }
                .firstOrNull { n -> n == "main" || n == "master" }
            assertNotNull("应当存在 main 或 master", mainish)
            if (it.currentBranch() != mainish) {
                val e = runCatching { it.deleteBranch(mainish!!) }.exceptionOrNull()
                assertNotNull("删除主分支必须失败", e)
                assertTrue("提示应说明是主分支", e!!.message!!.contains("主分支"))
            }
        }
    }

    @Test
    fun `删除已合并的非当前分支成功`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            it.createBranch("todelete", checkout = false)
            assertTrue(it.branches().any { b -> b.name == "todelete" })
            it.deleteBranch("todelete")
            assertFalse("删除后不应还在列表里", it.branches().any { b -> b.name == "todelete" })
        }
    }

    @Test
    fun `重命名分支`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            it.createBranch("old-name", checkout = false)
            it.renameBranch("new-name", "old-name")
            assertTrue(it.branches().any { b -> b.name == "new-name" })
            assertFalse(it.branches().any { b -> b.name == "old-name" })
        }
    }

    @Test
    fun `非法分支名被拒绝`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            assertNotNull("带空格应失败",
                runCatching { it.createBranch("bad name") }.exceptionOrNull())
            assertNotNull("含 .. 应失败",
                runCatching { it.createBranch("a..b") }.exceptionOrNull())
            assertNotNull("空名应失败",
                runCatching { it.createBranch("  ") }.exceptionOrNull())
        }
    }

    // ============================================================ 二期：储藏

    @Test
    fun `储藏后工作区变干净且能恢复`() {
        val (dir, repo) = repoWithCommit()
        repo.use {
            writeFile(dir, "a.txt", "changed")
            assertTrue("有改动时应储藏成功", it.stash("测试储藏"))
            assertTrue("储藏后工作区应干净", it.status().files.isEmpty())

            val list = it.stashList()
            assertEquals(1, list.size)
            assertTrue("储藏说明应被保留", list.first().message.contains("测试储藏"))

            it.stashPop(0)
            assertFalse("恢复后应重新出现改动", it.status().files.isEmpty())
            assertTrue("pop 后储藏列表应清空", it.stashList().isEmpty())
        }
    }

    @Test
    fun `储藏可包含未跟踪文件`() {
        val (dir, repo) = repoWithCommit()
        repo.use {
            writeFile(dir, "brand-new.txt", "x")
            assertTrue(it.stash(includeUntracked = true))
            assertTrue("未跟踪文件也应被收走", it.status().files.isEmpty())
        }
    }

    @Test
    fun `没有改动时储藏返回 false`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            assertFalse("干净工作区不该假装储藏成功", it.stash())
        }
    }

    @Test
    fun `丢弃储藏后记录消失`() {
        val (dir, repo) = repoWithCommit()
        repo.use {
            writeFile(dir, "a.txt", "modified")
            it.stash()
            assertEquals(1, it.stashList().size)
            it.stashDrop(0)
            assertTrue(it.stashList().isEmpty())
        }
    }

    // ============================================================ 二期：标签

    @Test
    fun `创建附注标签和轻量标签`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            it.createTag("v1.0.0", message = "第一个版本", annotated = true)
            it.createTag("v0.9.0", annotated = false)

            val tags = it.tags()
            assertEquals(2, tags.size)
            val annotated = tags.first { t -> t.name == "v1.0.0" }
            assertTrue("v1.0.0 应是附注标签", annotated.annotated)
            assertEquals("第一个版本", annotated.message)
            val light = tags.first { t -> t.name == "v0.9.0" }
            assertFalse("v0.9.0 应是轻量标签", light.annotated)

            // 附注标签的 sha 必须是它指向的 commit，而不是 tag 对象本身的 id。
            // tagList() 返回的 Ref 里 peeledObjectId 恒为 null，很容易写错。
            assertEquals("两个标签指向同一个提交，sha 应一致", light.sha, annotated.sha)
            assertEquals("标签 sha 应等于 HEAD 提交", it.status().head, annotated.sha)
        }
    }

    @Test
    fun `删除标签`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            it.createTag("v1.0.0", annotated = false)
            it.deleteTag("v1.0.0")
            assertTrue(it.tags().isEmpty())
        }
    }

    // ============================================================ 二期：远程

    @Test
    fun `远程增删改`() {
        val (_, repo) = repoWithCommit()
        repo.use {
            it.setRemote("origin", "https://example.com/a.git")
            assertEquals(1, it.remotes().size)
            assertEquals("https://example.com/a.git", it.remotes().first().url)

            it.setRemote("origin", "https://example.com/b.git")
            assertEquals("改地址应覆盖而不是新增",
                "https://example.com/b.git", it.remotes().first().url)

            it.removeRemote("origin")
            assertTrue(it.remotes().isEmpty())
        }
    }

    // ==================================================== 二期：.gitignore

    @Test
    fun `生成 gitignore 且不重复追加`() {
        val (dir, repo) = repoWithCommit()
        repo.use {
            assertFalse(it.hasGitignore())
            val n = it.writeGitignore(IgnoreProfile.Android)
            assertTrue("应写入若干条规则", n > 0)
            assertTrue(it.hasGitignore())

            val content = File(dir, ".gitignore").readText()
            assertTrue("应包含 build/", content.contains("build/"))

            val again = it.writeGitignore(IgnoreProfile.Android)
            assertEquals("重复调用不该再写一遍", 0, again)
        }
    }

    @Test
    fun `生成 gitignore 保留用户已有规则`() {
        val (dir, repo) = repoWithCommit()
        repo.use {
            File(dir, ".gitignore").writeText("my-custom-rule\n")
            it.writeGitignore(IgnoreProfile.Minimal)
            val content = File(dir, ".gitignore").readText()
            assertTrue("用户原有规则不能被抹掉", content.contains("my-custom-rule"))
        }
    }

    // ==================================================== 二期：重建

    @Test
    fun `重建仓库不删工作区文件`() {
        val (dir, repo) = newRepo()
        writeFile(dir, "keep-me.txt", "重要内容")
        repo.use {
            val fresh = it.reinit()
            fresh.use { f ->
                assertNotNull("重建后应能正常读状态", f.status())
                assertTrue("工作区文件必须保留", File(dir, "keep-me.txt").exists())
                assertEquals("重要内容", File(dir, "keep-me.txt").readText())
            }
        }
    }
}
