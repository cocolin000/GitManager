package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 账号模型的展示逻辑。
 *
 * tokenHint 是安全相关：给用户的必须是可辨认但不能被直接使用的前缀，
 * 写错就是把密钥显示在屏幕上（用户一截屏、一投屏就泄漏）。
 */
class StoredAccountTest {

    private fun acc(token: String, method: String? = "pat") = StoredAccount(
        login = "octocat",
        token = token,
        method = method,
    )

    @Test
    fun token_hint_shows_only_edges() {
        val t = "ghp_1234567890abcdefghij"
        val hint = acc(t).tokenHint()

        assertTrue("必须保留前 4 位便于辨认：$hint", hint.startsWith(t.take(4)))
        assertTrue("必须保留后 4 位便于辨认：$hint", hint.endsWith(t.takeLast(4)))
        assertFalse("中间必须打码：$hint", hint.contains("567890abcdefg"))
        assertTrue("要有省略号表示被截断", hint.contains("…"))
    }

    @Test
    fun token_hint_never_exposes_short_token() {
        // 短 token 若照搬前后各 4 位就等于全暴露
        val short = "abc123"
        val hint = acc(short).tokenHint()
        assertFalse("短 token 不能原样显示：$hint", hint.contains("abc"))
        assertEquals("应该全部打码", "*".repeat(short.length), hint)
    }

    @Test
    fun token_hint_handles_blank() {
        assertEquals("（空）", acc("").tokenHint())
    }

    @Test
    fun method_label_is_human_readable() {
        assertEquals("Personal Access Token", acc("t", "pat").methodLabel())
        assertEquals("GitHub 授权登录", acc("t", "device_flow").methodLabel())
        // 未知方式不能显示成空串，否则用户以为没登录方式
        assertEquals("未知方式", acc("t", null).methodLabel())
        assertEquals("未知方式", acc("t", "something_new").methodLabel())
    }

    @Test
    fun account_serializes_and_deserializes() {
        val a = StoredAccount(
            login = "octocat",
            token = "ghp_xxx",
            avatarUrl = "https://a.b/c.png",
            scope = "repo",
            method = "device_flow",
            addedAt = 1234567890L,
        )
        val json = kotlinx.serialization.json.Json.encodeToString(
            StoredAccount.serializer(), a,
        )
        val back = kotlinx.serialization.json.Json.decodeFromString(
            StoredAccount.serializer(), json,
        )
        assertEquals(a, back)
    }

    @Test
    fun list_roundtrip_preserves_order() {
        // 顺序就是 UI 上的显示顺序，不能因为序列化被打乱
        val list = listOf(
            StoredAccount("a", "t1", addedAt = 1L),
            StoredAccount("b", "t2", addedAt = 2L),
            StoredAccount("c", "t3", addedAt = 3L),
        )
        val ser = kotlinx.serialization.builtins.ListSerializer(StoredAccount.serializer())
        val json = kotlinx.serialization.json.Json.encodeToString(ser, list)
        val back = kotlinx.serialization.json.Json.decodeFromString(ser, json)
        assertEquals(list.map { it.login }, back.map { it.login })
    }

    @Test
    fun unknown_fields_do_not_break_parsing() {
        // 未来版本加了字段，旧版本读到时不能崩
        val json = """{"login":"a","token":"t","newField":"x","another":123}"""
        val j = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val a = j.decodeFromString(StoredAccount.serializer(), json)
        assertEquals("a", a.login)
    }
}
