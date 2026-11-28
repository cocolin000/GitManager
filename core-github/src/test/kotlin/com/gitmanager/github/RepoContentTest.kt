package com.gitmanager.github

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文件浏览的模型与路径处理。
 *
 * 重点覆盖两处容易错的地方：
 *  1. 目录/文件的 JSON 形态不同（数组 vs 对象），解析必须分开
 *  2. 面包屑要把 "app/src/main" 拆成可点的逐级路径
 */
class RepoContentTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun list(text: String): List<RepoContent> =
        json.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(RepoContent.serializer()),
            text,
        )

    /** 真实目录响应（RayMaxPlayer 仓库根目录，节选）。*/
    private val dirJson = """
        [
          {"name": ".github", "path": ".github", "sha": "a1", "size": 0, "type": "dir"},
          {"name": "app", "path": "app", "sha": "a2", "size": 0, "type": "dir"},
          {"name": "gradle", "path": "gradle", "sha": "a3", "size": 0, "type": "dir"},
          {"name": ".gitattributes", "path": ".gitattributes", "sha": "b1", "size": 100, "type": "file"},
          {"name": ".gitignore", "path": ".gitignore", "sha": "b2", "size": 2048, "type": "file"}
        ]
    """.trimIndent()

    private val fileJson = """
        {
          "name": "README.md",
          "path": "README.md",
          "sha": "c1",
          "size": 3000,
          "type": "file",
          "encoding": "base64",
          "content": "IyBSYXlNYXhQbGF5ZXIK",
          "download_url": "https://raw.githubusercontent.com/o/r/main/README.md"
        }
    """.trimIndent()

    @Test
    fun parses_directory_listing() {
        val entries = list(dirJson)
        assertEquals(5, entries.size)
        assertEquals(3, entries.count { it.isDir })
        assertEquals(2, entries.count { !it.isDir })

        val app = entries.first { it.name == "app" }
        assertTrue(app.isDir)
        assertEquals("app", app.path)
        // 目录没有有意义的大小，不应显示体积
        assertNull("目录不该显示体积", app.sizeText)
    }

    @Test
    fun parses_single_file_with_base64_content() {
        val f = json.decodeFromString(RepoContent.serializer(), fileJson)
        assertEquals("README.md", f.name)
        assertEquals("base64", f.encoding)
        assertFalse(f.isDir)
        assertEquals("2 KB", f.sizeText)
        assertTrue("内容要能取到", !f.content.isNullOrBlank())
    }

    @Test
    fun dirs_sort_before_files_then_by_name() {
        // GitHub 网页端就是目录优先 + 字母序。API 返回的是 git 顺序，不能直接用
        val sorted = list(dirJson).sortedWith(
            compareBy({ if (it.isDir) 0 else 1 }, { it.name.lowercase() })
        )
        val names = sorted.map { it.name }
        assertEquals(
            listOf(".github", "app", "gradle", ".gitattributes", ".gitignore"),
            names,
        )
        assertTrue("目录必须全部排在文件前面", sorted.take(3).all { it.isDir })
    }

    @Test
    fun crumb_trail_splits_path_into_clickable_levels() {
        val trail = crumbTrail("app/src/main")
        assertEquals(
            listOf("根目录", "app", "src", "main"),
            trail.map { it.label },
        )
        // 每一节都要带自己的完整路径，点击才能跳回去
        assertEquals("", trail[0].path)
        assertEquals("app", trail[1].path)
        assertEquals("app/src", trail[2].path)
        assertEquals("app/src/main", trail[3].path)
    }

    @Test
    fun crumb_trail_for_root_is_single_crumb() {
        val trail = crumbTrail("")
        assertEquals(1, trail.size)
        assertEquals("根目录", trail[0].label)
        assertEquals("", trail[0].path)
    }

    @Test
    fun crumb_trail_ignores_extra_slashes() {
        // 路径来自拼接，可能有多余斜杠；不能因此出现空层级
        val trail = crumbTrail("/app/src/")
        assertEquals(listOf("根目录", "app", "src"), trail.map { it.label })
    }

    @Test
    fun size_text_handles_units() {
        fun sz(n: Long) = RepoContent(name = "f", type = "file", size = n).sizeText
        assertEquals("512 B", sz(512))
        assertEquals("2 KB", sz(2048))
        assertEquals("1.5 MB", sz((1.5 * 1024 * 1024).toLong()))
        assertNull("0 字节不显示", sz(0))
    }

    @Test
    fun large_file_has_null_content() {
        // GitHub 对 >1MB 的文件不返回 content，UI 要能识别并提示
        val big = """
          {"name":"big.zip","path":"big.zip","size":5000000,"type":"file"}
        """.trimIndent()
        val f = json.decodeFromString(RepoContent.serializer(), big)
        assertNull("超大文件没有内容", f.content)
    }
}
