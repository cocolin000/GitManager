package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 危险操作验证的分档逻辑。
 *
 * 这段代码错了**不会有任何报错**：校验函数永远返回 false 也不崩溃，
 * 只是防护静默失效。这类"错了看不出来"的代码最需要测试，
 * 所以把三个维度（档位 × 有没有密码 × 是否删除）全跑一遍。
 */
class DangerGuardTest {

    @Test
    fun `没设密码时三档都不拦`() {
        // 没有密码就没有可用于验证的东西，此时任何一档都不该拦
        DangerGuard.entries.forEach { guard ->
            assertFalse(
                "${guard.key} 在没密码时不该要求验证",
                guard.effective(hasPassword = false, isDelete = true),
            )
            assertFalse(
                "${guard.key} 在没密码时不该要求验证（非删除）",
                guard.effective(hasPassword = false, isDelete = false),
            )
        }
    }

    @Test
    fun `仅删除档 删除要验证`() {
        assertTrue(DangerGuard.DeleteOnly.effective(hasPassword = true, isDelete = true))
    }

    @Test
    fun `仅删除档 非删除不验证`() {
        // 强制推送、改可见性不在此档范围内
        assertFalse(DangerGuard.DeleteOnly.effective(hasPassword = true, isDelete = false))
    }

    @Test
    fun `所有高危档 删除要验证`() {
        assertTrue(DangerGuard.AllDangerous.effective(hasPassword = true, isDelete = true))
    }

    @Test
    fun `所有高危档 非删除也要验证`() {
        // 这是它和 DeleteOnly 的唯一区别，必须验证到
        assertTrue(DangerGuard.AllDangerous.effective(hasPassword = true, isDelete = false))
    }

    @Test
    fun `不验证档 有密码也不拦`() {
        assertFalse(DangerGuard.Never.effective(hasPassword = true, isDelete = true))
        assertFalse(DangerGuard.Never.effective(hasPassword = true, isDelete = false))
    }

    @Test
    fun `默认档不能是最弱的那一档`() {
        // 默认必须是"至少保护删除"，否则等于默认关闭防护
        assertEquals(DangerGuard.DeleteOnly, DangerGuard.DEFAULT)
        assertTrue(DangerGuard.DEFAULT.effective(hasPassword = true, isDelete = true))
    }

    @Test
    fun `未知 key 回落到默认`() {
        // 旧版本存的值、被篡改的 prefs，都不能抛异常
        assertEquals(DangerGuard.DEFAULT, DangerGuard.fromKey(null))
        assertEquals(DangerGuard.DEFAULT, DangerGuard.fromKey(""))
        assertEquals(DangerGuard.DEFAULT, DangerGuard.fromKey("future_option"))
    }

    @Test
    fun `已知 key 能正确往返`() {
        DangerGuard.entries.forEach { guard ->
            assertEquals(guard, DangerGuard.fromKey(guard.key))
        }
    }

    // ---------- 二级页的进入门槛 ----------

    @Test
    fun `已设置密码时进入二级页必须验证`() {
        // 这一项决定"防护本身是否启用"，能改它等于能关掉所有校验，
        // 所以进入前必须验密码。这个判断错了界面看不出来 —— 页面照样打开
        assertTrue(DangerGuard.requiresPasswordToEnter(hasPassword = true))
    }

    @Test
    fun `未设置密码时进入二级页不验证`() {
        // 没有可校验的东西；硬拦会把用户锁在自己家门外
        assertFalse(DangerGuard.requiresPasswordToEnter(hasPassword = false))
    }

    @Test
    fun `每档的文案都不为空`() {
        // 界面上三档都要展示 label 和 description，空的会是一片空白
        DangerGuard.entries.forEach { guard ->
            assertTrue("${guard.key} 缺 label", guard.label.isNotBlank())
            assertTrue("${guard.key} 缺 description", guard.description.isNotBlank())
        }
    }
}
