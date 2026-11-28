package com.gitmanager.github

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 提交改动详情：解析与 diff 行分类。*/
class CommitDetailTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parses_commit_detail_with_files_and_stats() {
        val raw = """
        {"sha":"abc123","commit":{"message":"fix: 修复登录","author":{"name":"张三","date":"2024-03-15T11:47:00Z"}},
         "author":{"login":"octocat"},
         "stats":{"additions":10,"deletions":2,"total":12},
         "files":[{"filename":"app/Main.kt","status":"modified","additions":10,"deletions":2,
                   "patch":"@@ -1,3 +1,5 @@\n-old\n+new"}]}
        """.trimIndent()
        val d = json.decodeFromString(CommitDetailResponse.serializer(), raw)
        assertEquals("fix: 修复登录", d.summary)
        assertEquals("octocat", d.authorName)
        assertEquals(10, d.stats?.additions)
        assertEquals(1, d.files.size)
        assertEquals("app/Main.kt", d.files[0].filename)
        assertEquals("修改", d.files[0].statusLabel)
    }

    @Test
    fun patch_lines_are_classified_correctly() {
        val file = CommitFile(
            filename = "a.kt",
            patch = "@@ -1,2 +1,2 @@\n context\n-removed\n+added",
        )
        val kinds = file.patchLines.map { it.kind }
        assertEquals(
            listOf(
                PatchLineKind.Hunk,
                PatchLineKind.Context,
                PatchLineKind.Remove,
                PatchLineKind.Add,
            ),
            kinds,
        )
    }

    @Test
    fun file_header_lines_are_not_treated_as_add_remove() {
        // "+++" 和 "---" 是文件头，不能当成增删行着色
        val file = CommitFile(filename = "a.kt", patch = "--- a/a.kt\n+++ b/a.kt\n+x")
        val kinds = file.patchLines.map { it.kind }
        assertEquals(PatchLineKind.Header, kinds[0])
        assertEquals(PatchLineKind.Header, kinds[1])
        assertEquals(PatchLineKind.Add, kinds[2])
    }

    @Test
    fun null_patch_yields_no_lines() {
        // 二进制文件没有 patch，不能崩
        val file = CommitFile(filename = "img.png", patch = null)
        assertTrue(file.patchLines.isEmpty())
    }

    @Test
    fun full_message_keeps_multiline_body() {
        val raw = """
        {"sha":"a","commit":{"message":"标题行\n\n详细说明第一段\n第二段"}}
        """.trimIndent()
        val d = json.decodeFromString(CommitDetailResponse.serializer(), raw)
        assertEquals("标题行", d.summary)
        assertTrue("详情应保留完整正文", d.fullMessage.contains("详细说明第一段"))
    }

    @Test
    fun all_status_labels_are_chinese() {
        fun label(s: String) = CommitFile(filename = "f", status = s).statusLabel
        assertEquals("新增", label("added"))
        assertEquals("删除", label("removed"))
        assertEquals("修改", label("modified"))
        assertEquals("重命名", label("renamed"))
    }

    @Test
    fun missing_optional_fields_do_not_crash() {
        val d = json.decodeFromString(CommitDetailResponse.serializer(), """{"sha":"a"}""")
        assertEquals("(no message)", d.summary)
        assertEquals("unknown", d.authorName)
        assertNull(d.stats)
        assertTrue(d.files.isEmpty())
    }
}
