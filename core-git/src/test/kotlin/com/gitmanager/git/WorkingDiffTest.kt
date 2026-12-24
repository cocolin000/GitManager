package com.gitmanager.git

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 工作区 diff（`GitRepo.workingDiff`）。
 *
 * 这个函数是 MCP `repo_diff` 的底座，模型写 commit message 全靠它 ——
 * 口径错了（比如把未跟踪文件也塞进来）会直接把上下文撑爆。
 */
class WorkingDiffTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newRepo(): Pair<File, GitRepo> {
        val dir = tmp.newFolder("repo-${System.nanoTime()}")
        return dir to GitRepo.openOrInit(dir, initIfNeeded = true)
    }

    private fun write(dir: File, name: String, content: String) {
        val f = File(dir, name)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    private fun commitAll(repo: GitRepo, msg: String) {
        repo.stageAll()
        repo.commit(msg, "张三", "z@e.com")
    }

    @Test
    fun `改了一个已跟踪文件时 diff 含减号旧行与加号新行`() {
        val (dir, repo) = newRepo()
        write(dir, "a.txt", "旧内容\n")
        commitAll(repo, "c1")
        write(dir, "a.txt", "新内容\n")

        val d = repo.workingDiff()
        repo.close()

        assertFalse("不该被截断", d.truncated)
        assertTrue("要有旧行：${d.text}", d.text.contains("-旧内容"))
        assertTrue("要有新行：${d.text}", d.text.contains("+新内容"))
    }

    @Test
    fun `没有改动时返回空串`() {
        val (dir, repo) = newRepo()
        write(dir, "a.txt", "x\n")
        commitAll(repo, "c1")

        val d = repo.workingDiff()
        repo.close()

        assertEquals("", d.text)
        assertFalse(d.truncated)
    }

    @Test
    fun `空仓库没有 HEAD 时不抛异常`() {
        val (_, repo) = newRepo()
        val d = repo.workingDiff()
        repo.close()
        // 没有可比的东西，但绝不能炸 —— 刚 init 的仓库就是这种状态
        assertEquals("", d.text)
    }

    @Test
    fun `未跟踪的新文件不进 diff`() {
        val (dir, repo) = newRepo()
        write(dir, "a.txt", "x\n")
        commitAll(repo, "c1")
        write(dir, "brand-new.txt", "新文件内容\n")

        val d = repo.workingDiff()
        val st = repo.status()
        repo.close()

        // 未跟踪的走 status，不走 diff —— 否则一个没配好 .gitignore 的仓库
        // （build/、node_modules/）会把输出撑到几十万行
        assertFalse("未跟踪文件不应出现在 diff 里：${d.text}", d.text.contains("brand-new.txt"))
        assertTrue(
            "但 status 里要能看到它",
            st.files.any { it.path == "brand-new.txt" && it.state == FileState.Untracked },
        )
    }

    @Test
    fun `已暂存的新文件会出现在 diff 里`() {
        val (dir, repo) = newRepo()
        write(dir, "a.txt", "x\n")
        commitAll(repo, "c1")
        write(dir, "added.txt", "新增内容\n")
        repo.stage(listOf("added.txt"))

        val d = repo.workingDiff()
        repo.close()

        assertTrue("已暂存的新文件要能看到：${d.text}", d.text.contains("added.txt"))
        assertTrue(d.text.contains("+新增内容"))
    }

    @Test
    fun `path 参数只看指定文件`() {
        val (dir, repo) = newRepo()
        write(dir, "a.txt", "a\n")
        write(dir, "b.txt", "b\n")
        commitAll(repo, "c1")
        write(dir, "a.txt", "a2\n")
        write(dir, "b.txt", "b2\n")

        val d = repo.workingDiff(path = "a.txt")
        repo.close()

        assertTrue(d.text.contains("a.txt"))
        assertFalse("别的文件不该出现：${d.text}", d.text.contains("b.txt"))
    }

    @Test
    fun `超过上限会被截断并标记`() {
        val (dir, repo) = newRepo()
        write(dir, "big.txt", "x\n".repeat(10))
        commitAll(repo, "c1")
        write(dir, "big.txt", "y\n".repeat(5000))

        val d = repo.workingDiff(maxChars = 500)
        repo.close()

        assertTrue("必须标记截断", d.truncated)
        assertTrue("内容应被限住（实际 ${d.text.length}）", d.text.length <= 600)
    }
}
