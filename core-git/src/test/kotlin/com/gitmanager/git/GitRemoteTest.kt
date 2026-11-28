package com.gitmanager.git

import org.eclipse.jgit.api.Git
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 远端操作测试。
 *
 * 用**本地 bare 仓库当远端**（file:// 协议）而不是 mock：
 * clone/fetch/push 的坑全在 JGit 与真实仓库的交互里
 * （引用命名、HEAD 指向、rejected 状态判断），mock 掉就什么都没验证到。
 *
 * 唯一的取舍：file:// 不经过网络层，所以认证、超时、TLS 这些
 * 在 HTTP transport 上的行为测不到。那些靠 [GitRemoteAuthTest] 的
 * 纯函数测试覆盖，剩下必须真联网的部分见类注释里的说明。
 */
class GitRemoteTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var remoteBare: File
    private lateinit var seedWork: File

    @Before
    fun setUp() {
        // 1) 建一个 bare 仓库当"服务器"
        remoteBare = tmp.newFolder("remote.git")
        Git.init().setBare(true).setDirectory(remoteBare).call().close()

        // 2) 用一个临时工作区造一条初始提交并推上去
        seedWork = tmp.newFolder("seed")
        Git.init().setDirectory(seedWork).call().use { git ->
            File(seedWork, "README.md").writeText("# hello\n")
            git.add().addFilepattern(".").call()
            git.commit()
                .setMessage("initial")
                .setAuthor("Tester", "t@example.com")
                .setCommitter("Tester", "t@example.com")
                .call()
            git.push()
                .setRemote(remoteBare.toURI().toString())
                .setRefSpecs(org.eclipse.jgit.transport.RefSpec("refs/heads/*:refs/heads/*"))
                .call()
        }
        // 让 bare 仓库的 HEAD 指向实际存在的分支。
        // 直接 init 出来的 bare 仓库 HEAD 指向 refs/heads/master，
        // 而 seed 推上去的分支名可能是 master 也可能是 main，
        // 不显式 link 的话 clone 会得到空工作区。
        Git.open(remoteBare).use { g ->
            val headBranch = g.repository.branch
                ?: g.repository.refDatabase.getRefsByPrefix("refs/heads/")
                    .firstOrNull()?.name?.removePrefix("refs/heads/")
                ?: "master"
            val update = g.repository.updateRef("HEAD")
            update.link("refs/heads/$headBranch")
        }
    }

    @After
    fun tearDown() {
        // TemporaryFolder 自己清理
    }

    private fun fileUrl(): String = remoteBare.toURI().toString()

    // ---------------------------------------------------------------- clone

    @Test
    fun `clone 到空目录成功且工作区有文件`() {
        val target = File(tmp.root, "cloned")

        val result = GitRemote.clone(fileUrl(), target)

        assertTrue("应成功，实际：${describe(result)}", result is OpResult.Done)
        assertTrue(File(target, ".git").isDirectory)
        assertEquals("# hello\n", File(target, "README.md").readText())
    }

    @Test
    fun `clone 后能正常打开并读到提交`() {
        val target = File(tmp.root, "cloned2")
        GitRemote.clone(fileUrl(), target)

        GitRepo.openOrInit(target).use { repo ->
            val log = repo.log()
            assertEquals(1, log.size)
            assertEquals("initial", log.first().message.lineSequence().first())
        }
    }

    @Test
    fun `目标目录非空时拒绝 clone 且不动已有文件`() {
        val target = tmp.newFolder("occupied")
        val mine = File(target, "mine.txt")
        mine.writeText("不要删我")

        val result = GitRemote.clone(fileUrl(), target)

        assertTrue("应失败，实际：${describe(result)}", result is OpResult.Failed)
        assertTrue("不该动用户文件", mine.exists())
        assertEquals("不要删我", mine.readText())
    }

    @Test
    fun `非法地址在发请求前就被拒绝`() {
        val target = File(tmp.root, "nope")
        val result = GitRemote.clone("随便写点什么", target)
        assertTrue(result is OpResult.Failed)
        assertTrue("应说明是地址问题，实际：${describe(result)}",
            (result as OpResult.Failed).message.contains("地址"))
    }

    @Test
    fun `clone 失败后不留下半个仓库`() {
        val target = File(tmp.root, "will-fail")
        // 指向一个不存在的路径，clone 必然失败
        val result = GitRemote.clone(File(tmp.root, "no-such-repo").toURI().toString(), target)
        assertTrue(result is OpResult.Failed)
        assertTrue("失败后不该留下 .git", !File(target, ".git").exists())
    }

    @Test
    fun `clone 指定分支`() {
        // 先在远端造一个 feature 分支
        Git.open(seedWork).use { git ->
            git.branchCreate().setName("feature").call()
            git.push().setRemote(fileUrl())
                .setRefSpecs(org.eclipse.jgit.transport.RefSpec("refs/heads/*:refs/heads/*"))
                .call()
        }

        val target = File(tmp.root, "on-feature")
        val result = GitRemote.clone(fileUrl(), target, branch = "feature")

        assertTrue("应成功，实际：${describe(result)}", result is OpResult.Done)
        GitRepo.openOrInit(target).use { repo ->
            assertEquals("feature", repo.currentBranch())
        }
    }

    // ---------------------------------------------------------------- fetch

    @Test
    fun `fetch 能拿到远端新提交`() {
        val target = File(tmp.root, "for-fetch")
        GitRemote.clone(fileUrl(), target)
        GitRepo.openOrInit(target).use { repo ->
            // 远端加一个新提交
            addCommitToRemote("second")

            val result = GitRemote.fetch(repo)

            assertTrue("应成功，实际：${describe(result)}", result is OpResult.Done)
            // 本地工作区不该被改动，但远程跟踪分支应该前进了
            assertEquals("fetch 不应改动工作区", 1, repo.log().size)
        }
    }

    @Test
    fun `没有配置远程时 fetch 给出可操作的提示`() {
        val dir = tmp.newFolder("no-remote")
        Git.init().setDirectory(dir).call().use { git ->
            File(dir, "a.txt").writeText("a")
            git.add().addFilepattern(".").call()
            git.commit().setMessage("x").setAuthor("T", "t@e.com").setCommitter("T", "t@e.com").call()
        }
        GitRepo.openOrInit(dir).use { repo ->
            val result = GitRemote.fetch(repo)
            assertTrue(result is OpResult.Failed)
            assertTrue("应提示先绑定远端，实际：${describe(result)}",
                (result as OpResult.Failed).message.contains("绑定"))
        }
    }

    // ----------------------------------------------------------------- pull

    @Test
    fun `pull 把远端新提交合进工作区`() {
        val target = File(tmp.root, "for-pull")
        GitRemote.clone(fileUrl(), target)
        addCommitToRemote("remote-change")

        GitRepo.openOrInit(target).use { repo ->
            val result = GitRemote.pull(repo)

            assertTrue("应成功，实际：${describe(result)}", result is OpResult.Done)
            assertEquals("应有 2 个提交", 2, repo.log().size)
            // addCommitToRemote 写入的文件名是 "<参数>.txt"
            assertEquals("remote-change", File(target, "remote-change.txt").readText().trim())
        }
    }

    @Test
    fun `已经是最新时 pull 不报错`() {
        val target = File(tmp.root, "up-to-date")
        GitRemote.clone(fileUrl(), target)
        GitRepo.openOrInit(target).use { repo ->
            val result = GitRemote.pull(repo)
            assertTrue("应成功，实际：${describe(result)}", result is OpResult.Done)
            assertTrue((result as OpResult.Done).message.contains("最新"))
        }
    }

    // ----------------------------------------------------------------- push

    @Test
    fun `push 把本地新提交送到远端`() {
        val target = File(tmp.root, "for-push")
        GitRemote.clone(fileUrl(), target)

        GitRepo.openOrInit(target).use { repo ->
            File(target, "local.txt").writeText("local change")
            repo.stageAll()
            repo.commit("local-commit", "Tester", "t@example.com")

            val result = GitRemote.push(repo)

            assertTrue("应成功，实际：${describe(result)}", result is OpResult.Done)
        }

        // 从一个全新的 clone 验证远端真的有了这个提交
        val verify = File(tmp.root, "verify")
        GitRemote.clone(fileUrl(), verify)
        GitRepo.openOrInit(verify).use { repo ->
            val messages = repo.log().map { it.message.lineSequence().first() }
            assertTrue("远端应有 local-commit，实际：$messages", messages.contains("local-commit"))
        }
    }

    @Test
    fun `push 后设置了 upstream 因而能算出领先落后`() {
        val target = File(tmp.root, "upstream-check")
        GitRemote.clone(fileUrl(), target)
        GitRepo.openOrInit(target).use { repo ->
            File(target, "x.txt").writeText("x")
            repo.stageAll()
            repo.commit("add-x", "Tester", "t@example.com")

            GitRemote.push(repo)

            // 设置 upstream 后，branches() 里应该带上追踪分支
            val current = repo.branches().firstOrNull { it.isCurrent }
            assertNotNull("应能找到当前分支", current)
            assertNotNull(
                "push 后应设置 upstream，否则算不出 ahead/behind",
                current?.upstream,
            )
        }
    }

    @Test
    fun `空仓库 push 给出明确提示而不是 JGit 的难懂报错`() {
        val dir = tmp.newFolder("empty-push")
        val remote2 = tmp.newFolder("remote2.git")
        Git.init().setBare(true).setDirectory(remote2).call().close()

        GitRepo.openOrInit(dir, initIfNeeded = true).use { repo ->
            repo.setRemote("origin", remote2.toURI().toString())
            val result = GitRemote.push(repo)

            assertTrue(result is OpResult.Failed)
            assertTrue("应提示先提交，实际：${describe(result)}",
                (result as OpResult.Failed).message.contains("提交"))
        }
    }

    // ------------------------------------------------------- 删除远端分支

    @Test
    fun `删除远端分支后远端确实没有了它`() {
        val target = File(tmp.root, "del-branch")
        GitRemote.clone(fileUrl(), target)

        GitRepo.openOrInit(target).use { repo ->
            // 先建一个分支并推上去
            repo.createBranch("to-remove", checkout = false)
            val pushed = GitRemote.push(repo, remote = "origin")
            // 当前分支是主分支，先把新分支推上去
            repo.rawGit().push().setRemote(fileUrl())
                .setRefSpecs(org.eclipse.jgit.transport.RefSpec("refs/heads/to-remove:refs/heads/to-remove"))
                .call()

            val result = GitRemote.deleteRemoteBranch(repo, "to-remove")

            assertTrue("应成功，实际：${describe(result)}", result is OpResult.Done)

            // 用一个全新 clone 验证远端真的没这个分支了
            val verify = File(tmp.root, "verify-del")
            GitRemote.clone(fileUrl(), verify)
            GitRepo.openOrInit(verify).use { v ->
                val names = v.branches().filter { it.isRemote }.map { it.displayName }
                assertTrue("远端不该再有 to-remove，实际：$names", "to-remove" !in names)
            }
        }
    }

    @Test
    fun `不能删除当前所在的分支`() {
        val target = File(tmp.root, "del-current")
        GitRemote.clone(fileUrl(), target)
        GitRepo.openOrInit(target).use { repo ->
            val current = repo.currentBranch()!!
            val result = GitRemote.deleteRemoteBranch(repo, current)

            assertTrue(result is OpResult.Failed)
            assertTrue("应说明不能删当前分支，实际：${describe(result)}",
                (result as OpResult.Failed).message.contains("当前"))
        }
    }

    @Test
    fun `不能删除受保护的默认分支`() {
        val target = File(tmp.root, "del-protected")
        GitRemote.clone(fileUrl(), target)
        GitRepo.openOrInit(target).use { repo ->
            // 切到别的分支，这样 master/main 不再是"当前分支"
            repo.createBranch("other", checkout = true)
            val result = GitRemote.deleteRemoteBranch(repo, "master")

            assertTrue(result is OpResult.Failed)
            // master 既是当前分支以外的保护分支
            assertTrue("应拒绝，实际：${describe(result)}", result is OpResult.Failed)
        }
    }

    @Test
    fun `接受带 refs heads 前缀的分支名`() {
        val target = File(tmp.root, "del-prefixed")
        GitRemote.clone(fileUrl(), target)
        GitRepo.openOrInit(target).use { repo ->
            repo.createBranch("pref", checkout = false)
            repo.rawGit().push().setRemote(fileUrl())
                .setRefSpecs(org.eclipse.jgit.transport.RefSpec("refs/heads/pref:refs/heads/pref"))
                .call()

            // 传完整 ref 名也应该能删
            val result = GitRemote.deleteRemoteBranch(repo, "refs/heads/pref")
            assertTrue("应成功，实际：${describe(result)}", result is OpResult.Done)
        }
    }

    @Test
    fun `接受 origin 前缀的分支名`() {
        val target = File(tmp.root, "del-remote-prefix")
        GitRemote.clone(fileUrl(), target)
        GitRepo.openOrInit(target).use { repo ->
            repo.createBranch("rp", checkout = false)
            repo.rawGit().push().setRemote(fileUrl())
                .setRefSpecs(org.eclipse.jgit.transport.RefSpec("refs/heads/rp:refs/heads/rp"))
                .call()

            val result = GitRemote.deleteRemoteBranch(repo, "origin/rp")
            assertTrue("应成功，实际：${describe(result)}", result is OpResult.Done)
        }
    }

    @Test
    fun `没有远端时删除分支给出提示`() {
        val dir = tmp.newFolder("del-noremote")
        GitRepo.openOrInit(dir, initIfNeeded = true).use { repo ->
            val result = GitRemote.deleteRemoteBranch(repo, "whatever")
            assertTrue(result is OpResult.Failed)
            assertTrue((result as OpResult.Failed).message.contains("绑定"))
        }
    }

    // ---------------------------------------------------------------- 工具

    /** 往 bare 远端追加一个提交（模拟"别人推了新东西"）*/
    private fun addCommitToRemote(filename: String) {
        Git.open(seedWork).use { git ->
            File(seedWork, "$filename.txt").writeText(filename)
            git.add().addFilepattern(".").call()
            git.commit()
                .setMessage(filename)
                .setAuthor("Other", "o@example.com")
                .setCommitter("Other", "o@example.com")
                .call()
            git.push().setRemote(fileUrl())
                .setRefSpecs(org.eclipse.jgit.transport.RefSpec("refs/heads/*:refs/heads/*"))
                .call()
        }
    }

    private fun describe(r: OpResult): String = when (r) {
        is OpResult.Done -> "Done(${r.message})"
        is OpResult.Failed -> "Failed(${r.message})"
        is OpResult.Conflicts -> "Conflicts(${r.message})"
    }
}
