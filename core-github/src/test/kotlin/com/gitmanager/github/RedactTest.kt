package com.gitmanager.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 对应规范 §1.1.1：敏感信息不得出现在界面、日志、错误信息中。
 * 这些用例是安全底线，不是风格检查。
 */
class RedactTest {

    @Test
    fun masks_classic_pat() {
        val raw = """{"access_token":"ghp_abcdefghijklmnopqrstuvwxyz0123","token_type":"bearer"}"""
        val out = Redact.text(raw)
        assertFalse("完整 token 不许出现：$out", out.contains("ghp_abcdefghijklmnopqrstuvwxyz0123"))
        assertTrue("应保留可识别前缀：$out", out.contains("ghp_"))
    }

    @Test
    fun masks_fine_grained_pat() {
        val raw = "token=github_pat_11ABCDEFG0abcdefghijklmnop"
        val out = Redact.text(raw)
        assertFalse("完整 token 不许出现：$out", out.contains("11ABCDEFG0abcdefghijklmnop"))
    }

    @Test
    fun masks_sensitive_json_fields() {
        val raw = """{"access_token":"secret_value_123456","scope":"repo"}"""
        val out = Redact.text(raw)
        assertFalse("access_token 值必须打码：$out", out.contains("secret_value_123456"))
        assertTrue("字段名应保留便于排错：$out", out.contains("access_token"))
        assertTrue("非敏感字段不受影响：$out", out.contains("repo"))
    }

    @Test
    fun masks_bearer_header() {
        val out = Redact.text("Authorization: Bearer gho_0123456789abcdefghij")
        assertFalse("Bearer 后的 token 必须打码：$out", out.contains("gho_0123456789abcdefghij"))
        assertTrue("保留 Bearer 标记：$out", out.contains("Bearer"))
    }

    @Test
    fun masks_refresh_token_and_password_fields() {
        listOf("refresh_token", "client_secret", "password", "authorization").forEach { key ->
            val out = Redact.text("""{"$key":"supersecretvalue"}""")
            assertFalse("$key 的值必须打码：$out", out.contains("supersecretvalue"))
        }
    }

    @Test
    fun errorSummary_prefers_known_error_field() {
        val body = """{"error":"bad_verification_code","error_description":"The code passed is incorrect"}"""
        val s = Redact.errorSummary(body)
        assertTrue("应取 error_description：$s", s.contains("incorrect"))
        assertFalse("不应输出整段 JSON：$s", s.contains("{"))
    }

    @Test
    fun errorSummary_never_leaks_token_from_success_body() {
        // 最危险的场景：解析失败时把成功的 OAuth 响应打出来
        val body = """{"access_token":"ghp_LEAKLEAKLEAKLEAKLEAK1234","token_type":"bearer","scope":"repo"}"""
        val s = Redact.errorSummary(body)
        assertFalse("绝不能泄露 access_token：$s", s.contains("LEAKLEAKLEAKLEAK"))
    }

    @Test
    fun errorSummary_handles_html_error_page() {
        val s = Redact.errorSummary("<html><body>502 Bad Gateway</body></html>")
        assertTrue("应保留可读信息：$s", s.contains("502"))
    }

    @Test
    fun errorSummary_handles_empty_body() {
        assertEquals("（无响应体）", Redact.errorSummary(null))
        assertEquals("（无响应体）", Redact.errorSummary(""))
    }

    @Test
    fun errorSummary_truncates_long_body() {
        val long = "x".repeat(1000)
        assertTrue(Redact.errorSummary(long).length <= 160)
    }

    @Test
    fun normal_text_passes_through_unchanged() {
        val msg = "资源不存在或无权访问"
        assertEquals(msg, Redact.text(msg))
    }

    @Test
    fun short_strings_fully_masked() {
        // 短密钥即使只有 8 位也不能原样输出
        val out = Redact.text("""{"token":"abcdefgh"}""")
        assertFalse(out.contains("\"abcdefgh\""))
    }
}
