package com.gitmanager.git

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 空仓库（刚 init、没有任何提交）上的暂存与首次提交。
 *
 * 这是 bug "点了提交没反应" 的底层语义：确认 GitRepo 本身在
 * HEAD 无法解析（unborn branch）时也能正常 stage + commit，
 * 并且提交后 status.empty 会翻成 false。
 */
class EmptyRepoCommitTest {

    private fun emptyRepo(): File {
        val dir = kotlin.io.path.createTempDirectory("empty").toFile()
        GitRepo.openOrInit(dir, initIfNeeded = true).close()
        return dir
    }

    @Test
    fun `空仓库的 status 标记为 empty 且 head 为空`() {
        val dir = emptyRepo()
        GitRepo.openOrInit(dir).use { r ->
            File(dir, "a.sh").writeText("echo hi\n")
            val st = r.status()
            assertTrue("刚 init 的仓库应为 empty", st.empty)
            assertNull("没有提交时 head 应为 null", st.head)
            assertTrue("文件应为未跟踪", st.files.any { it.state == FileState.Untracked })
            assertFalse("未暂存时不该能提交", st.canCommit)
        }
    }

    @Test
    fun `空仓库可以暂存并完成第一次提交`() {
        val dir = emptyRepo()
        GitRepo.openOrInit(dir).use { r ->
            File(dir, "a.sh").writeText("echo hi\n")
            r.stageAll()
            assertTrue("暂存后应能提交", r.status().canCommit)

            val sha = r.commit("第一次提交", "测试", "t@e.com")
            assertTrue("应返回 sha", sha.isNotBlank())

            val after = r.status()
            assertFalse("提交后不再是空仓库", after.empty)
            assertNotNull("提交后 head 应有值", after.head)
            assertEquals("工作区应干净", 0, after.files.size)
            assertEquals("应有一条历史", 1, r.log(0, 10).size)
            assertEquals("第一次提交", r.log(0, 10).first().subject)
        }
    }

    @Test
    fun `空仓库提交后分支指针可解析`() {
        val dir = emptyRepo()
        GitRepo.openOrInit(dir).use { r ->
            File(dir, "a.sh").writeText("echo hi\n")
            r.stageAll()
            r.commit("init", "测试", "t@e.com")
            // unborn branch 变成真实分支，后续分支操作才有依据
            assertNotNull("当前分支应可读", r.currentBranch())
            assertTrue("应能看到本地分支", r.branches().any { !it.isRemote })
        }
    }
}
