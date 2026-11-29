package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 令牌列表页面的数据来源正确性。
 *
 * 令牌页显示的是"本 App 已保存的令牌"，数据完全来自 [TokenStore.accounts]。
 * 这里要守住两条：
 *
 * 1. **列表必须逐账号独立** —— 页面靠 tokenHint() 让用户分辨不同令牌，
 *    如果几条 token 显示成一样，用户会吊销错。
 * 2. **吊销顺序不能颠倒** —— 先 takeToken 再 removeAccount。
 *    反过来的话 token 取不到，吊销静默失效（用户以为吊销了，其实没吊销）。
 */
class TokenListTest {

    private lateinit var store: TokenStore

    @Before
    fun setUp() {
        store = TokenStore(TokenStore.InMemoryPrefs())
    }

    private fun login(login: String, token: String, method: String = "pat") {
        store.saveToken(token, scope = "repo", method = method)
        store.saveUser(login, null)
    }

    @Test
    fun `列表逐账号给出各自的令牌片段`() {
        login("alice", "ghp_alice1234567890")
        store.beginAddAccount()
        login("bob", "github_pat_bob0987654321", method = "device_flow")

        val list = store.accounts()
        assertEquals(2, list.size)

        val alice = list.first { it.login == "alice" }
        val bob = list.first { it.login == "bob" }

        // 两个令牌的片段必须不同，否则界面上无法分辨要吊销哪个
        assertTrue(
            "不同令牌的预览不能相同，否则用户会吊销错",
            alice.tokenHint() != bob.tokenHint(),
        )
        assertEquals("Personal Access Token", alice.methodLabel())
        assertEquals("GitHub 授权登录", bob.methodLabel())
    }

    @Test
    fun `预览不泄漏完整令牌`() {
        login("alice", "ghp_supersecretvalue_1234567890")
        val hint = store.accounts().single().tokenHint()

        assertTrue("不能包含完整令牌", !hint.contains("supersecretvalue"))
        assertTrue("要保留可辨认的首尾", hint.contains("ghp_"))
    }

    @Test
    fun `先取 token 再删记录的顺序可用`() {
        login("alice", "ghp_alice_token")
        store.beginAddAccount()
        login("bob", "ghp_bob_token")

        // 生产代码的顺序（AccountsScreen 的删除流程就是这个顺序）
        val token = store.tokenOf("alice")
        store.removeAccount("alice")

        assertEquals("必须先拿到 token", "ghp_alice_token", token)
        // 删完之后就取不到了 —— 这正是顺序不能颠倒的原因
        assertEquals(null, store.tokenOf("alice"))
    }

    @Test
    fun `删除非当前账号后列表只剩另一个`() {
        login("alice", "ghp_alice_token")
        store.beginAddAccount()
        login("bob", "ghp_bob_token")

        store.removeAccount("alice")

        val list = store.accounts()
        assertEquals(1, list.size)
        assertEquals("bob", list.single().login)
        // 当前会话仍是 bob，不受影响
        assertEquals("bob", store.currentLogin())
        assertEquals("ghp_bob_token", store.token())
    }

    @Test
    fun `删除当前账号后自动切到另一个`() {
        login("alice", "ghp_alice_token")
        store.beginAddAccount()
        login("bob", "ghp_bob_token")

        val stillLoggedIn = store.removeAccount("bob")

        assertTrue("还有别的账号，应保持登录", stillLoggedIn)
        assertEquals("alice", store.currentLogin())
        assertEquals("ghp_alice_token", store.token())
    }

    @Test
    fun `删光所有账号后为未登录`() {
        login("alice", "ghp_alice_token")
        val stillLoggedIn = store.removeAccount("alice")

        assertTrue("没有账号了必须算登出", !stillLoggedIn)
        assertTrue("账号列表应为空", store.accounts().isEmpty())
        assertEquals(null, store.token())
    }
}
