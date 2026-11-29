package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * 登录方式是否被正确记录。
 *
 * 这个字段只在界面上显示一行小字，看起来无关紧要，但它是
 * **唯一能让用户分辨"这个账号是怎么授权的"** 的信息。
 *
 * 曾经的真实缺陷：Device Flow 登录时忘了传 method，账号页显示
 * "未知方式" —— 用户看到会怀疑登录没成功。
 */
class LoginMethodTest {

    private lateinit var store: TokenStore

    @Before
    fun setUp() {
        store = TokenStore(TokenStore.InMemoryPrefs())
    }

    @Test
    fun `设备码登录记为 device_flow`() {
        // 生产代码 LoginViewModel 的调用形式
        store.saveToken("gho_xxx", scope = null, method = "device_flow")
        store.saveUser("alice", null)

        assertEquals("device_flow", store.method())
        assertEquals("GitHub 授权登录", store.accounts().single().methodLabel())
    }

    @Test
    fun `令牌登录记为 pat`() {
        store.saveToken("ghp_xxx", scope = null, method = "pat")
        store.saveUser("bob", null)

        assertEquals("pat", store.method())
        assertEquals("Personal Access Token", store.accounts().single().methodLabel())
    }

    @Test
    fun `未记录时显示未知而不是崩溃`() {
        // 旧版本升级上来的账号没有 method 字段
        store.saveToken("gho_legacy", scope = null)
        store.saveUser("carol", null)

        assertEquals("未知方式", store.accounts().single().methodLabel())
    }

    @Test
    fun `切换账号后 method 跟着变`() {
        store.saveToken("gho_a", scope = null, method = "device_flow")
        store.saveUser("alice", null)
        store.beginAddAccount()
        store.saveToken("ghp_b", scope = null, method = "pat")
        store.saveUser("bob", null)

        assertEquals("pat", store.method())
        store.switchTo("alice")
        assertEquals("device_flow", store.method())
    }
}
