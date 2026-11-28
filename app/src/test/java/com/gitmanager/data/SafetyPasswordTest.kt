package com.gitmanager.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 安全密码的设置 / 校验 / 清除。
 *
 * 这段逻辑的危险之处是**错了不会响**：
 * verify 恒返回 true 也照样编译、照样跑、界面一切正常，
 * 只是高危操作的防护彻底失效。所以必须有测试盯着。
 */
class SafetyPasswordTest {

    private lateinit var store: SettingsStore

    @Before
    fun setUp() {
        store = SettingsStore(TokenStore.InMemoryPrefs(), forTest = Unit)
        store.clearSafetyPassword()
    }

    @Test
    fun `未设置密码时任何输入都应放行`() {
        // 否则第一次启动就要求输一个不存在的密码，直接把人锁死在外面
        assertFalse(store.hasSafetyPassword)
        assertTrue(store.verifySafetyPassword("随便什么"))
        assertTrue(store.verifySafetyPassword(""))
    }

    @Test
    fun `设置后正确密码通过_错误密码不通过`() {
        store.setSafetyPassword("abc123")
        assertTrue(store.hasSafetyPassword)
        assertTrue(store.verifySafetyPassword("abc123"))
        assertFalse(store.verifySafetyPassword("abc124"))
        assertFalse(store.verifySafetyPassword(""))
        assertFalse(store.verifySafetyPassword("ABC123"))
    }

    @Test
    fun `修改密码后旧密码立即失效`() {
        store.setSafetyPassword("old-pass")
        store.setSafetyPassword("new-pass")
        assertFalse(store.verifySafetyPassword("old-pass"))
        assertTrue(store.verifySafetyPassword("new-pass"))
    }

    @Test
    fun `清除密码后回到不拦截状态`() {
        store.setSafetyPassword("abc123")
        store.clearSafetyPassword()
        assertFalse(store.hasSafetyPassword)
        assertTrue(store.verifySafetyPassword(""))
    }

    @Test
    fun `相同密码两次设置产生不同摘要`() {
        // 每次设置都换随机盐：两个用户用了同一个密码，
        // 导出 prefs 后无法看出"这俩密码一样"，也就无法通过比对反推
        val a = SettingsStore(TokenStore.InMemoryPrefs(), forTest = Unit).apply {
            setSafetyPassword("same")
        }
        val b = SettingsStore(TokenStore.InMemoryPrefs(), forTest = Unit).apply {
            setSafetyPassword("same")
        }
        // 各自行为必须一致
        assertTrue(a.verifySafetyPassword("same"))
        assertTrue(b.verifySafetyPassword("same"))
        // 但存下来的值不能一样
        assertFalse(storedHash(a) == storedHash(b))
    }

    /** 读出摘要字段，用于验证盐确实随机。*/
    private fun storedHash(store: SettingsStore): String {
        val f = SettingsStore::class.java.getDeclaredField("sp")
        f.isAccessible = true
        val prefs = f.get(store) as android.content.SharedPreferences
        return prefs.all.toString()
    }
}
