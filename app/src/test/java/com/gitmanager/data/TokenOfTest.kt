package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * [TokenStore.tokenOf] —— 按 login 取 token，不污染当前会话。
 *
 * 这个方法是为了「移除账号时吊销它的 token」而加的。它正确性直接决定
 * **多账号会不会互相影响**：
 *
 *   如果误用 token()（当前账号的 token）去吊销被移除的账号，
 *   就会把仍在使用中的账号踢下线 —— 用户切回来发现要重新登录，
 *   而且完全不知道原因。
 *
 * 所以这里重点验证：取任意账号的 token，当前会话的 token 都不能变。
 */
class TokenOfTest {

    private lateinit var store: TokenStore

    @Before
    fun setUp() {
        store = TokenStore(TokenStore.InMemoryPrefs())
    }

    private fun login(login: String, token: String) {
        store.saveToken(token, scope = "repo", method = "pat")
        store.saveUser(login, null)
    }

    /** 建立 alice + bob 两个账号，当前是 bob。*/
    private fun twoAccounts() {
        login("alice", "ghp_alice")
        store.beginAddAccount()
        login("bob", "ghp_bob")
    }

    @Test
    fun `取当前账号的 token`() {
        twoAccounts()
        assertEquals("ghp_bob", store.tokenOf("bob"))
    }

    @Test
    fun `取非当前账号的 token`() {
        twoAccounts()
        assertEquals("ghp_alice", store.tokenOf("alice"))
    }

    @Test
    fun `取 token 不影响当前会话`() {
        twoAccounts()
        store.tokenOf("alice")
        // 关键断言：当前 token 必须还是 bob 的
        assertEquals(
            "读 alice 的 token 不能篡改当前会话",
            "ghp_bob",
            store.token(),
        )
        assertEquals("bob", store.currentLogin())
    }

    @Test
    fun `不存在的账号返回 null`() {
        twoAccounts()
        assertNull(store.tokenOf("nobody"))
    }

    @Test
    fun `空 login 返回 null`() {
        twoAccounts()
        assertNull(store.tokenOf(""))
    }

    @Test
    fun `两个账号的 token 各自独立`() {
        twoAccounts()
        // 这条是整个多账号设计的地基：token 必须逐账号保存
        assertEquals("ghp_alice", store.tokenOf("alice"))
        assertEquals("ghp_bob", store.tokenOf("bob"))
    }

    @Test
    fun `移除一个账号后另一个仍可取到 token`() {
        twoAccounts()
        store.removeAccount("alice")

        assertEquals(
            "移除 alice 不能影响 bob 的凭据",
            "ghp_bob",
            store.tokenOf("bob"),
        )
        assertNull(store.tokenOf("alice"))
    }

    @Test
    fun `移除非当前账号不会改变当前会话`() {
        twoAccounts()
        store.removeAccount("alice")

        assertEquals("bob", store.currentLogin())
        assertEquals("ghp_bob", store.token())
    }
}
