package com.gitmanager.git

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.File

class BranchShaTest {
    private fun newRepo(): File = kotlin.io.path.createTempDirectory("br").toFile().also {
        GitRepo.openOrInit(it, initIfNeeded = true).use { r ->
            File(it, "a.txt").writeText("1\n")
            r.stageAll(); r.commit("init", "测试", "t@e.com")
        }
    }

    @Test
    fun `新建分支与当前分支同 sha 是正常的`() {
        val dir = newRepo()
        GitRepo.openOrInit(dir).use { r ->
            val before = r.status().head
            r.createBranch("feat", checkout = true)
            val list = r.branches()
            // 没有新提交 → 所有分支都指向同一个提交
            assertEquals(before, list.first { it.name == "feat" }.sha)
            assertEquals(before, list.first { it.name == "main" || it.name == "master" }.sha)
        }
    }

    @Test
    fun `在新分支上提交后 sha 才会分叉`() {
        val dir = newRepo()
        GitRepo.openOrInit(dir).use { r ->
            val base = r.status().head
            r.createBranch("feat", checkout = true)
            File(dir, "b.txt").writeText("2\n")
            r.stageAll(); r.commit("feat work", "测试", "t@e.com")
            val list = r.branches()
            val feat = list.first { it.name == "feat" }.sha
            val main = list.first { it.name == "main" || it.name == "master" }.sha
            assertNotEquals("提交后应当不同", feat, main)
            assertEquals("原分支应留在原地", base, main)
        }
    }
}
