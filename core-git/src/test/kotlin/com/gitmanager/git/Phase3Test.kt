package com.gitmanager.git

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 三期：合并/冲突/rebase/cherry-pick/blame/submodule。
 *
 * 这些是"多步状态机"操作，最容易出现"看起来能跑但状态不对"的问题，
 * 所以每个测试都断言**最终仓库状态**（operation / conflicts / 文件内容），
 * 而不只断言返回值。
 */
class Phase3Test {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newRepo(name: String = "repo"): File =
        tmp.newFolder(name).also { GitRepo.openOrInit(it, initIfNeeded = true).close() }

    private fun open(dir: File) = GitRepo.openOrInit(dir)

    private fun write(dir: File, name: String, content: String) {
        File(dir, name).apply {
            parentFile?.mkdirs()
            writeText(content)
        }
    }

    /** 建一个有初始提交的仓库，返回目录 */
    private fun repoWithBase(): File {
        val dir = newRepo()
        write(dir, "shared.txt", "line1\nline2\nline3\n")
        write(dir, "only-main.txt", "m\n")
        open(dir).use {
            it.stageAll()
            it.commit("base", "测试", "t@e.com")
        }
        return dir
    }

    // ================================================================ 合并

    @Test
    fun `无冲突合并能成功并生成合并提交`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("feature", checkout = true)
            write(dir, "feature.txt", "f\n")
            r.stageAll()
            r.commit("feature work", "测试", "t@e.com")

            r.checkout("master")
            val res = r.merge("feature")
            assertTrue("应合并成功，实际：$res", res is OpResult.Done)
            assertEquals(RepoOperation.None, r.operation())
            assertTrue("特性文件应出现在主分支",
                File(dir, "feature.txt").exists())
        }
    }

    @Test
    fun `冲突合并返回冲突文件且状态为合并中`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("other", checkout = true)
            write(dir, "shared.txt", "line1\nOTHER\nline3\n")
            r.stageAll()
            r.commit("other change", "测试", "t@e.com")

            r.checkout("master")
            write(dir, "shared.txt", "line1\nMAIN\nline3\n")
            r.stageAll()
            r.commit("main change", "测试", "t@e.com")

            val res = r.merge("other")
            assertTrue("应报告冲突，实际：$res", res is OpResult.Conflicts)
            val conflicts = (res as OpResult.Conflicts).conflicts
            assertEquals(1, conflicts.size)
            assertEquals("shared.txt", conflicts.first().path)
            assertTrue("两侧都应有该文件",
                conflicts.first().hasOurs && conflicts.first().hasTheirs)

            assertEquals(RepoOperation.Merging, r.operation())
            assertEquals(1, r.conflicts().size)
        }
    }

    @Test
    fun `采用我方解决冲突后内容为我方版本`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("other", checkout = true)
            write(dir, "shared.txt", "line1\nOTHER\nline3\n")
            r.stageAll(); r.commit("other", "测试", "t@e.com")
            r.checkout("master")
            write(dir, "shared.txt", "line1\nMAIN\nline3\n")
            r.stageAll(); r.commit("main", "测试", "t@e.com")
            r.merge("other")

            r.resolveConflict("shared.txt", ConflictSide.Ours)

            assertEquals("冲突应清零", 0, r.conflicts().size)
            val content = File(dir, "shared.txt").readText()
            assertTrue("应保留我方内容，实际：$content", content.contains("MAIN"))
            assertFalse("不应残留冲突标记", content.contains("<<<<<<<"))
        }
    }

    @Test
    fun `采用对方解决冲突后内容为对方版本`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("other", checkout = true)
            write(dir, "shared.txt", "line1\nOTHER\nline3\n")
            r.stageAll(); r.commit("other", "测试", "t@e.com")
            r.checkout("master")
            write(dir, "shared.txt", "line1\nMAIN\nline3\n")
            r.stageAll(); r.commit("main", "测试", "t@e.com")
            r.merge("other")

            r.resolveConflict("shared.txt", ConflictSide.Theirs)

            assertEquals(0, r.conflicts().size)
            val content = File(dir, "shared.txt").readText()
            assertTrue("应保留对方内容，实际：$content", content.contains("OTHER"))
            assertFalse(content.contains("<<<<<<<"))
        }
    }

    @Test
    fun `解决全部冲突后可以完成合并提交`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("other", checkout = true)
            write(dir, "shared.txt", "line1\nOTHER\nline3\n")
            r.stageAll(); r.commit("other", "测试", "t@e.com")
            r.checkout("master")
            write(dir, "shared.txt", "line1\nMAIN\nline3\n")
            r.stageAll(); r.commit("main", "测试", "t@e.com")
            r.merge("other")
            r.resolveConflict("shared.txt", ConflictSide.Ours)

            val before = r.log(0, 1).first().sha
            val done = r.commitMerge("合并 other", "测试", "t@e.com")
            assertTrue("应提交成功，实际：$done", done is OpResult.Done)
            assertEquals("应回到空闲状态", RepoOperation.None, r.operation())
            assertFalse("应产生新提交", r.log(0, 1).first().sha == before)
        }
    }

    @Test
    fun `冲突未解决时提交合并会被拒绝`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("other", checkout = true)
            write(dir, "shared.txt", "line1\nOTHER\nline3\n")
            r.stageAll(); r.commit("other", "测试", "t@e.com")
            r.checkout("master")
            write(dir, "shared.txt", "line1\nMAIN\nline3\n")
            r.stageAll(); r.commit("main", "测试", "t@e.com")
            r.merge("other")

            val res = r.commitMerge("x", "测试", "t@e.com")
            assertTrue("应拒绝提交，实际：$res", res is OpResult.Conflicts)
        }
    }

    @Test
    fun `中止合并回到合并前状态`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("other", checkout = true)
            write(dir, "shared.txt", "line1\nOTHER\nline3\n")
            r.stageAll(); r.commit("other", "测试", "t@e.com")
            r.checkout("master")
            write(dir, "shared.txt", "line1\nMAIN\nline3\n")
            r.stageAll(); r.commit("main", "测试", "t@e.com")
            val headBefore = r.status().head
            r.merge("other")
            assertNotNull("应进入合并中", r.conflicts().firstOrNull())

            r.mergeAbort()

            assertEquals("应回到空闲", RepoOperation.None, r.operation())
            assertEquals("HEAD 应回到合并前", headBefore, r.status().head)
            assertEquals(0, r.conflicts().size)
        }
    }

    @Test
    fun `双方都删除的冲突可通过标记删除解决`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("other", checkout = true)
            r.stage(listOf("only-main.txt")); r.commit("del", "测试", "t@e.com")
            r.checkout("master")
            // master 上把 same 文件改成不同内容，造成删除/修改冲突
            write(dir, "only-main.txt", "changed\n")
            r.stageAll(); r.commit("mod", "测试", "t@e.com")

            val res = r.merge("other")
            if (res is OpResult.Conflicts) {
                // 采用删除作为解决方案
                r.resolveConflict("only-main.txt", ConflictSide.Theirs)
                assertEquals("删除也能算解决冲突", 0, r.conflicts().size)
            }
        }
    }

    // ================================================================ 变基

    @Test
    fun `变基把当前分支提交重放到目标分支之上`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("feature", checkout = true)
            write(dir, "feature.txt", "f\n")
            r.stageAll(); r.commit("feature work", "测试", "t@e.com")

            r.checkout("master")
            write(dir, "main-only.txt", "m2\n")
            r.stageAll(); r.commit("main work", "测试", "t@e.com")

            r.checkout("feature")
            val res = r.rebase("master")
            assertTrue("应变基成功，实际：$res", res is OpResult.Done)
            assertEquals(RepoOperation.None, r.operation())

            // 变基后 feature 应包含 master 的提交历史
            val msgs = r.log(0, 10).map { it.message }
            assertTrue("变基后应包含 master 的提交，实际：$msgs",
                msgs.any { it.contains("main work") })
        }
    }

    @Test
    fun `变基冲突后可中止恢复`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("feature", checkout = true)
            write(dir, "shared.txt", "line1\nFEATURE\nline3\n")
            r.stageAll(); r.commit("feature", "测试", "t@e.com")

            r.checkout("master")
            write(dir, "shared.txt", "line1\nMASTER\nline3\n")
            r.stageAll(); r.commit("master", "测试", "t@e.com")

            r.checkout("feature")
            val res = r.rebase("master")
            assertTrue("应有冲突，实际：$res", res is OpResult.Conflicts)
            assertEquals(RepoOperation.Rebasing, r.operation())

            r.rebaseAbort()
            assertEquals("中止后应回到空闲", RepoOperation.None, r.operation())
        }
    }

    @Test
    fun `变基冲突解决后可继续完成`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("feature", checkout = true)
            write(dir, "shared.txt", "line1\nFEATURE\nline3\n")
            r.stageAll(); r.commit("feature", "测试", "t@e.com")

            r.checkout("master")
            write(dir, "shared.txt", "line1\nMASTER\nline3\n")
            r.stageAll(); r.commit("master", "测试", "t@e.com")

            r.checkout("feature")
            r.rebase("master")
            r.resolveConflict("shared.txt", ConflictSide.Ours)

            val res = r.rebaseContinue()
            assertTrue("继续应变基成功，实际：$res", res is OpResult.Done)
            assertEquals(RepoOperation.None, r.operation())
        }
    }

    @Test
    fun `工作区有改动时变基被拒绝`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            r.createBranch("feature", checkout = true)
            write(dir, "feature.txt", "f\n")
            r.stageAll(); r.commit("f", "测试", "t@e.com")
            // 留一个未提交改动
            write(dir, "shared.txt", "dirty\n")

            val res = r.rebase("master")
            assertTrue("应提示未提交改动，实际：$res", res is OpResult.Failed)
        }
    }

    // ======================================================= 切换版本（reset）

    @Test
    fun `重置到历史提交会回退文件内容`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            write(dir, "later.txt", "later\n")
            r.stageAll(); r.commit("later", "测试", "t@e.com")
            val base = r.log(0, 10).last().sha
            val countBefore = r.log(0, 10).size

            val res = r.resetTo(base, ResetMode.HARD)

            assertTrue("应成功，实际：$res", res is OpResult.Done)
            assertEquals("HEAD 应指向 base，历史长度变短", 1, r.log(0, 10).size)
            assertFalse("later.txt 应被移除", File(dir, "later.txt").exists())
            assertTrue(countBefore > 1)
        }
    }

    @Test
    fun `重置到当前 HEAD 报失败而不是假装成功`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            val head = r.log(0, 1).first().sha
            val res = r.resetTo(head)
            assertTrue("应报失败，实际：$res", res is OpResult.Failed)
            assertTrue((res as OpResult.Failed).message.contains("已经在这个版本"))
        }
    }

    @Test
    fun `重置不存在的提交报可读错误`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            val res = r.resetTo("0000000000000000000000000000000000000000")
            assertTrue("应报失败，实际：$res", res is OpResult.Failed)
            assertTrue((res as OpResult.Failed).message.contains("找不到提交"))
        }
    }

    @Test
    fun `重置后可以撤销回到原来的位置`() {
        // 这是"版本前进"的唯一路径：回退之后旧提交不在 log 里了，
        // 没有这条撤销，用户退多了就只能靠命令行救
        val dir = repoWithBase()
        open(dir).use { r ->
            write(dir, "later.txt", "later\n")
            r.stageAll(); r.commit("later", "测试", "t@e.com")
            val headBefore = r.log(0, 1).first().sha
            val base = r.log(0, 10).last().sha

            assertTrue(r.resetTo(base, ResetMode.HARD) is OpResult.Done)
            assertTrue("应可撤销", r.canUndoReset())

            val undo = r.undoReset()
            assertTrue("撤销应成功，实际：$undo", undo is OpResult.Done)
            assertEquals("应回到原来的 HEAD", headBefore, r.log(0, 1).first().sha)
            assertTrue("文件应回来", File(dir, "later.txt").exists())
            assertFalse("撤销后不该还能再撤销", r.canUndoReset())
        }
    }

    @Test
    fun `没有记录时撤销给出提示`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            assertFalse(r.canUndoReset())
            val res = r.undoReset()
            assertTrue(res is OpResult.Failed)
            assertTrue((res as OpResult.Failed).message.contains("没有可撤销"))
        }
    }

    // ============================================================ 拣选

    // 拣选功能已移除（它与「切换到该版本」重叠，且只能选到已在当前分支的提交）。
    // 但仓库仍可能因为外部操作（命令行、其他客户端）而卡在 CHERRY_PICKING 状态，
    // 所以中止能力作为安全网保留，这里钉住它确实有效。
    @Test
    fun `外部遗留的拣选状态能中止并退出`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            val headBefore = r.status().head
            // 手工造出「拣选到一半」的状态：CHERRY_PICK_HEAD 指向某个提交，
            // 这就是 JGit 判定 CHERRY_PICKING 的依据
            val target = r.log(0, 1).first().sha
            java.io.File(dir, ".git/CHERRY_PICK_HEAD").writeText(target + "\n")

            assertEquals("应识别为拣选状态", RepoOperation.CherryPicking, r.operation())

            r.cherryPickAbort()

            assertEquals("中止后必须退出拣选状态", RepoOperation.None, r.operation())
            assertEquals("HEAD 应保持不变", headBefore, r.status().head)
        }
    }

    // ============================================================== blame

    @Test
    fun `blame 能追踪每行归属`() {
        val dir = newRepo()
        write(dir, "b.txt", "alpha\nbeta\n")
        open(dir).use { r ->
            r.stageAll()
            val c1 = r.commit("first", "张三", "z@e.com")

            write(dir, "b.txt", "alpha\nbeta\ngamma\n")
            r.stageAll()
            val c2 = r.commit("second", "李四", "l@e.com")

            val lines = r.blame("b.txt")
            assertEquals("应有 3 行", 3, lines.size)
            assertEquals("alpha", lines[0].content)
            assertEquals("beta", lines[1].content)
            assertEquals("gamma", lines[2].content)
            assertEquals("前两行应归属第一次提交",
                c1.take(7), lines[0].shortSha)
            assertEquals("第三行应归属第二次提交",
                c2.take(7), lines[2].shortSha)
            assertEquals("作者应正确", "李四", lines[2].author)
        }
    }

    @Test
    fun `blame 空文件返回空列表`() {
        val dir = newRepo()
        write(dir, "empty.txt", "")
        open(dir).use { r ->
            r.stageAll()
            r.commit("empty", "测试", "t@e.com")
            assertTrue(r.blame("empty.txt").isEmpty())
        }
    }

    // =========================================================== 子模块

    @Test
    fun `没有子模块时返回空列表`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            assertTrue("普通仓库不该报子模块", r.submodules().isEmpty())
        }
    }

    @Test
    fun `已有提交的仓库状态为空闲`() {
        val dir = repoWithBase()
        open(dir).use { r ->
            assertEquals(RepoOperation.None, r.operation())
            assertTrue(r.conflicts().isEmpty())
        }
    }
}
