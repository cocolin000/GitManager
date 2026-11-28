package com.gitmanager.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PatFormatTest {

    @Test
    fun classic_ghp_token_is_accepted() {
        val r = PatFormat.normalize("ghp_1234567890abcdefghijABCDEFGH")
        assertEquals(
            PatFormat.Result.Valid("ghp_1234567890abcdefghijABCDEFGH"), r
        )
    }

    @Test
    fun fine_grained_token_is_accepted() {
        val t = "github_pat_11ABCDEFG0123456789_abcdefghijklmnopqrstuvwxyz"
        assertEquals(PatFormat.Result.Valid(t), PatFormat.normalize(t))
    }

    @Test
    fun all_legacy_prefixes_accepted() {
        listOf("ghp_", "gho_", "ghu_", "ghs_", "ghr_").forEach { prefix ->
            val t = prefix + "a".repeat(30)
            assertEquals("前缀 $prefix 应通过", PatFormat.Result.Valid(t), PatFormat.normalize(t))
        }
    }

    @Test
    fun bearer_prefix_is_stripped() {
        val r = PatFormat.normalize("Bearer ghp_" + "a".repeat(30))
        assertTrue("应剥掉 Bearer 前缀: $r", r is PatFormat.Result.Valid)
        assertEquals("ghp_" + "a".repeat(30), (r as PatFormat.Result.Valid).token)
    }

    @Test
    fun surrounding_whitespace_and_newline_trimmed() {
        val r = PatFormat.normalize("  ghp_" + "a".repeat(30) + "\n")
        assertTrue(r is PatFormat.Result.Valid)
    }

    @Test
    fun url_is_rejected_with_actionable_hint() {
        val r = PatFormat.normalize("https://github.com/settings/tokens")
        assertTrue(r is PatFormat.Result.Invalid)
        val msg = (r as PatFormat.Result.Invalid).reason
        assertTrue("应指出这是网址，实际：$msg", msg.contains("网址"))
        assertTrue("应给出生成入口", r.hint?.contains("Personal access tokens") == true)
    }

    @Test
    fun blank_is_rejected() {
        assertTrue(PatFormat.normalize("   ") is PatFormat.Result.Invalid)
    }

    @Test
    fun too_short_is_rejected() {
        val r = PatFormat.normalize("ghp_abc")
        assertTrue(r is PatFormat.Result.Invalid)
        assertTrue(
            "应提示格式，实际：${(r as PatFormat.Result.Invalid).reason}",
            r.reason.contains("格式")
        )
    }

    @Test
    fun missing_prefix_is_rejected() {
        // 用户可能复制成了密码或 SSH key
        assertTrue(PatFormat.normalize("a".repeat(40)) is PatFormat.Result.Invalid)
    }

    @Test
    fun password_like_string_is_rejected() {
        assertTrue(PatFormat.normalize("MyP@ssw0rd!") is PatFormat.Result.Invalid)
    }

    @Test
    fun hint_mentions_valid_prefixes_for_bad_format() {
        val r = PatFormat.normalize("xyz_123") as PatFormat.Result.Invalid
        assertTrue(
            "格式错误时提示要列出合法前缀，实际：${r.hint}",
            r.hint?.contains("ghp_") == true
        )
    }
}
