package com.gitmanager.git

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 三种 reset 模式对「工作区 / 暂存区」的不同影响。
 *
 * 这三档的差别只在于 HEAD 之后的改动留在哪儿，很容易写错成同一档，
 * 所以每一档都用同一套前置条件逐一钉住：
 *   - 一个提交过的 base
 *   - 一个提交过的 later（工作区干净）
 *   - 外加一处未提交的修改 dirty.txt
 */
class ResetModeTest {

    private fun setup(): Pair<File, Triple<String, String, String>> {
        val dir = kotlin.io.path.createTempDirectory("reset").toFile()
        var base = ""
        var later = ""
        GitRepo.openOrInit(dir, initIfNeeded = true).use { r ->
            File(dir, "base.txt").writeText("base\n")
            r.stageAll(); r.commit("base", "测试", "t@e.com")
            base = r.log(0, 1).first().sha

            File(dir, "later.txt").writeText("later\n")
            r.stageAll(); r.commit("later", "测试", "t@e.com")
            later = r.log(0, 1).first().sha

            // 未提交的改动，且已暂存 —— 最能区分 SOFT / MIXED 的形态
            File(dir, "dirty.txt").writeText("dirty\n")
            r.stageAll()
        }
        return dir to Triple(base, later, "")
    }

    @Test
    fun `SOFT 移动 HEAD 且改动留在暂存区`() {
        val (dir, refs) = setup()
        val base = refs.first
        GitRepo.openOrInit(dir).use { r ->
            assertTrue(r.resetTo(base, ResetMode.SOFT) is OpResult.Done)

            // HEAD 回到 base
            assertEquals(base, r.log(0, 1).first().sha)
            // 文件全部还在（later.txt 是已提交内容，SOFT 不碰工作区）
            assertTrue("later.txt 应仍在", File(dir, "later.txt").exists())
            assertTrue("dirty.txt 应仍在", File(dir, "dirty.txt").exists())
            // 改动仍在暂存区 → stagedFiles 不为空
            val st = r.status()
            assertTrue("SOFT 后改动应仍在暂存区，实际 staged=${st.stagedFiles.map { it.path }}",
                st.stagedFiles.isNotEmpty())
        }
    }

    @Test
    fun `MIXED 移动 HEAD 且改动退回工作区`() {
        val (dir, refs) = setup()
        val base = refs.first
        GitRepo.openOrInit(dir).use { r ->
            assertTrue(r.resetTo(base, ResetMode.MIXED) is OpResult.Done)

            assertEquals(base, r.log(0, 1).first().sha)
            assertTrue("文件内容不该被删", File(dir, "dirty.txt").exists())
            val st = r.status()
            assertTrue("MIXED 后不该有已暂存改动，实际 staged=${st.stagedFiles.map { it.path }}",
                st.stagedFiles.isEmpty())
            assertTrue("改动应退到未暂存区，实际 unstaged=${st.unstagedFiles.map { it.path }}",
                st.unstagedFiles.isNotEmpty())
        }
    }

    @Test
    fun `HARD 移动 HEAD 且丢弃未提交改动`() {
        val (dir, refs) = setup()
        val base = refs.first
        GitRepo.openOrInit(dir).use { r ->
            assertTrue(r.resetTo(base, ResetMode.HARD) is OpResult.Done)

            assertEquals(base, r.log(0, 1).first().sha)
            assertFalse("later.txt 应被删除", File(dir, "later.txt").exists())
            assertFalse("dirty.txt 应被删除", File(dir, "dirty.txt").exists())
            val st = r.status()
            assertTrue("HARD 后工作区应干净", st.stagedFiles.isEmpty() && st.unstagedFiles.isEmpty())
        }
    }

    @Test
    fun `撤销按原模式还原 SOFT 不会碰工作区`() {
        val (dir, refs) = setup()
        val base = refs.first
        val later = refs.second
        GitRepo.openOrInit(dir).use { r ->
            assertTrue(r.resetTo(base, ResetMode.SOFT) is OpResult.Done)

            // SOFT 回退之后再写点东西，撤销不该把它冲掉
            File(dir, "after.txt").writeText("after\n")

            assertTrue(r.undoReset() is OpResult.Done)
            assertEquals("应回到 later", later, r.log(0, 1).first().sha)
            assertTrue("撤销 SOFT 不该删掉新写的文件", File(dir, "after.txt").exists())
        }
    }

    @Test
    fun `撤销 HARD 会把文件也还原`() {
        val (dir, refs) = setup()
        val base = refs.first
        val later = refs.second
        GitRepo.openOrInit(dir).use { r ->
            assertTrue(r.resetTo(base, ResetMode.HARD) is OpResult.Done)
            assertFalse(File(dir, "later.txt").exists())

            assertTrue(r.undoReset() is OpResult.Done)
            assertEquals(later, r.log(0, 1).first().sha)
            assertTrue("撤销 HARD 应把文件拉回来", File(dir, "later.txt").exists())
        }
    }
}
