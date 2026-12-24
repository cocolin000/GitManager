package com.gitmanager.mcp

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 入参读取与校验。
 *
 * 这些错误信息是**模型**读的，所以既要准确指出哪里错，
 * 又要能直接照着改。写"参数错误"等于没说。
 */
class ArgsTest {

    private fun args(vararg pairs: Pair<String, Any?>): Args =
        Args(buildJsonObject {
            pairs.forEach { (k, v) ->
                when (v) {
                    null -> { }
                    is String -> put(k, v)
                    is Int -> put(k, v)
                    is Boolean -> put(k, v)
                }
            }
        })

    @Test
    fun `读到必填的字符串`() {
        assertEquals("abc", args("q" to "abc").string("q", required = true))
    }

    @Test
    fun `缺必填参数时报错并点明参数名`() {
        try {
            args().string("owner", required = true)
            fail("应当抛异常")
        } catch (e: ToolException) {
            assertTrue("要说出缺哪个：${e.message}", e.message!!.contains("owner"))
        }
    }

    @Test
    fun `空串按没传处理`() {
        // 模型经常把可选字段填成 ""
        assertNull(args("x" to "").string("x"))
        assertEquals("def", args("x" to "  ").string("x", default = "def"))
    }

    @Test
    fun `必填参数是空串也报错`() {
        try {
            args("owner" to "   ").string("owner", required = true)
            fail("应当抛异常")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("owner"))
        }
    }

    @Test
    fun `整数解析`() {
        assertEquals(5, args("n" to 5).int("n"))
        assertEquals(1, args().int("n", default = 1))
    }

    @Test
    fun `整数类型不符时报错包含收到的值`() {
        try {
            args("n" to "abc").int("n")
            fail("应当抛异常")
        } catch (e: ToolException) {
            assertTrue("要说清收到的是啥：${e.message}", e.message!!.contains("abc"))
        }
    }

    @Test
    fun `小于最小值时被拒绝`() {
        try {
            args("page" to 0).int("page", minimum = 1)
            fail("应当抛异常")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("page"))
        }
    }

    @Test
    fun `大于最大值时被拒绝`() {
        try {
            args("per_page" to 999).int("per_page", maximum = 100)
            fail("应当抛异常")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("100"))
        }
    }

    @Test
    fun `ownerRepo 一次读两个`() {
        val (o, r) = args("owner" to "octocat", "repo" to "hello").ownerRepo()
        assertEquals("octocat", o)
        assertEquals("hello", r)
    }

    @Test
    fun `ownerRepo 缺一个就报错`() {
        try {
            args("owner" to "octocat").ownerRepo()
            fail("应当抛异常")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("repo"))
        }
    }

    @Test
    fun `按 schema 校验时拒绝多传的参数`() {
        val s = schema { string("text", "内容", required = true) }
        try {
            validateAgainstSchema(s, buildJsonObject {
                put("text", "hi")
                put("extra", 1)
            })
            fail("应当拒绝未知参数")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("extra"))
            assertTrue("要列出可用参数：${e.message}", e.message!!.contains("text"))
        }
    }

    @Test
    fun `无参数工具的 schema 拒绝任何参数`() {
        try {
            validateAgainstSchema(emptySchema(), buildJsonObject { put("a", 1) })
            fail("应当拒绝")
        } catch (e: ToolException) {
            assertTrue(e.message!!.contains("a"))
        }
    }

    @Test
    fun `合规的入参能通过校验`() {
        val s = schema { string("text", "内容", required = true) }
        validateAgainstSchema(s, buildJsonObject { put("text", "hi") })
    }
}
