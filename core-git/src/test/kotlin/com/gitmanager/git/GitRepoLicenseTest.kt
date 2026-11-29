package com.gitmanager.git

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * LICENSE 文件写入。
 *
 * 重点盯三件容易悄悄出错的事：
 *   - 已有 LICENSE 时不能变成两份（一个仓库挂两个许可证是自相矛盾）
 *   - 文件名要沿用仓库里原有的那个，不能只顾自己新建一个 LICENSE
 *   - 行尾统一 LF，否则 git diff 会把整份文件标成全改
 */
class GitRepoLicenseTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newRepo(): Pair<File, GitRepo> {
        val dir = tmp.newFolder("repo")
        return dir to GitRepo.openOrInit(dir, initIfNeeded = true)
    }

    @Test
    fun `没有许可证时新建 LICENSE`() {
        val (dir, repo) = newRepo()
        repo.use {
            val name = it.writeLicense("MIT License text\n")
            assertEquals("LICENSE", name)
            assertTrue(File(dir, "LICENSE").exists())
            assertEquals("MIT License text\n", File(dir, "LICENSE").readText())
        }
    }

    @Test
    fun `已有 LICENSE 时覆盖而不是新增第二份`() {
        val (dir, repo) = newRepo()
        File(dir, "LICENSE").writeText("old license\n")
        repo.use {
            it.writeLicense("new license\n")
            assertEquals("new license\n", File(dir, "LICENSE").readText())
            // 关键：不能出现 LICENSE.txt 之类的第二份
            val licenses = dir.listFiles()!!.filter { f ->
                f.name.equals("LICENSE", true) || f.name.equals("LICENSE.txt", true) ||
                    f.name.equals("LICENSE.md", true)
            }
            assertEquals("只能有一份许可证文件", 1, licenses.size)
        }
    }

    @Test
    fun `沿用已有的 COPYING 文件名`() {
        val (dir, repo) = newRepo()
        File(dir, "COPYING").writeText("old\n")
        repo.use {
            val name = it.writeLicense("gpl text\n")
            // GPL 惯例是 COPYING，不能又造一个 LICENSE
            assertEquals("COPYING", name)
            assertEquals("gpl text\n", File(dir, "COPYING").readText())
        }
    }

    @Test
    fun `CRLF 被规范成 LF`() {
        val (dir, repo) = newRepo()
        repo.use {
            it.writeLicense("line1\r\nline2\r\n")
            val text = File(dir, "LICENSE").readText()
            assertTrue("不应留下 CR", !text.contains("\r"))
        }
    }

    @Test
    fun `缺少结尾换行时自动补上`() {
        val (dir, repo) = newRepo()
        repo.use {
            it.writeLicense("no trailing newline")
            assertTrue(File(dir, "LICENSE").readText().endsWith("\n"))
        }
    }

    @Test
    fun `licenseFileName 能报告已有文件`() {
        val (dir, repo) = newRepo()
        repo.use {
            assertNull("初始没有许可证", it.licenseFileName())
            File(dir, "LICENSE.md").writeText("x\n")
            assertEquals("LICENSE.md", it.licenseFileName())
        }
    }

    @Test
    fun `拒绝写入空内容`() {
        val (dir, repo) = newRepo()
        repo.use {
            var threw = false
            try {
                it.writeLicense("   ")
            } catch (e: IllegalArgumentException) {
                threw = true
            }
            assertTrue("空内容应该被拒绝：写空 LICENSE 比不写更糟", threw)
            assertTrue("失败时不该留下文件", !File(dir, "LICENSE").exists())
        }
    }
}
