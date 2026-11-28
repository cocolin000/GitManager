package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 多账号的切换 / 删除 / 新增。
 *
 * 这些用例直接跑生产代码（TokenStore 注入 InMemoryPrefs），不是复刻。
 * 之所以要有，是因为这块逻辑出错的表现极其隐蔽：
 *   - 切过去还是旧账号的仓库（session 没重建）
 *   - 新增账号时把旧账号的 token 覆盖掉（凭据被毁，且不可逆）
 *   - 删掉当前账号后卡在"半登录"状态（token 没了但 UI 以为已登录）
 * 以上三种都不会崩溃，只会让用户觉得"这 App 数据乱了"。
 */
class MultiAccountTest {

    private lateinit var store: TokenStore

    @Before
    fun setUp() {
        store = TokenStore(TokenStore.InMemoryPrefs())
    }

    /** 模拟一次完整登录。*/
    private fun login(login: String, token: String, method: String = "pat") {
        store.saveToken(token, scope = "repo", method = method)
        store.saveUser(login, "https://avatar/$login.png")
    }

    @Test
    fun first_login_creates_account_entry() {
        login("alice", "ghp_alice")

        assertEquals("alice", store.currentLogin())
        assertEquals("ghp_alice", store.token())
        assertEquals(1, store.accounts().size)
        assertEquals("alice", store.accounts().single().login)
    }

    @Test
    fun second_login_adds_without_destroying_first() {
        login("alice", "ghp_alice")
        // 新增账号前必须调 beginAddAccount（生产代码里 AddAccountScreen 会调）
        store.beginAddAccount()
        login("bob", "ghp_bob")

        val logins = store.accounts().map { it.login }.toSet()
        assertEquals(setOf("alice", "bob"), logins)
        assertEquals("bob", store.currentLogin())

        // 关键：alice 的 token 必须完好
        val alice = store.accounts().first { it.login == "alice" }
        assertEquals("新增账号不能毁掉旧账号的 token", "ghp_alice", alice.token)
    }

    @Test
    fun without_beginAddAccount_new_token_overwrites_old() {
        // 这条记录的是"为什么必须有 beginAddAccount"这个设计约束。
        // 不调它就直接登录，新 token 会写进旧账号的槽位。
        login("alice", "ghp_alice")
        login("bob", "ghp_bob") // 故意不调 beginAddAccount

        // 这是错误用法下的实际行为：alice 被覆盖成 bob 的 token
        val alice = store.accounts().firstOrNull { it.login == "alice" }
        assertTrue(
            "没有隔离时旧账号会被污染 —— 这正是 AddAccountScreen 必须调 beginAddAccount 的原因",
            alice == null || alice.token == "ghp_bob",
        )
    }

    @Test
    fun switch_changes_active_token() {
        login("alice", "ghp_alice")
        store.beginAddAccount()
        login("bob", "ghp_bob")

        assertTrue(store.switchTo("alice"))
        assertEquals("alice", store.currentLogin())
        assertEquals("切换后 token 必须是 alice 的", "ghp_alice", store.token())
        assertEquals("https://avatar/alice.png", store.userAvatar())

        assertTrue(store.switchTo("bob"))
        assertEquals("ghp_bob", store.token())
    }

    @Test
    fun switch_to_unknown_account_fails_without_side_effect() {
        login("alice", "ghp_alice")

        assertFalse("不存在的账号要返回 false", store.switchTo("nobody"))
        assertEquals("失败时不能改动当前状态", "alice", store.currentLogin())
        assertEquals("ghp_alice", store.token())
    }

    @Test
    fun switching_preserves_scope_and_method() {
        store.saveToken("ghp_alice", scope = "repo,user", method = "device_flow")
        store.saveUser("alice", null)
        store.beginAddAccount()
        store.saveToken("pat_bob", scope = null, method = "pat")
        store.saveUser("bob", null)

        store.switchTo("alice")
        assertEquals("device_flow", store.method())
        assertEquals("repo,user", store.scope())

        store.switchTo("bob")
        assertEquals("pat", store.method())
    }

    @Test
    fun remove_non_current_keeps_session() {
        login("alice", "ghp_alice")
        store.beginAddAccount()
        login("bob", "ghp_bob")

        val stillIn = store.removeAccount("alice")

        assertTrue("删掉非当前账号不该退出登录", stillIn)
        assertEquals("bob", store.currentLogin())
        assertEquals("ghp_bob", store.token())
        assertEquals(listOf("bob"), store.accounts().map { it.login })
    }

    @Test
    fun remove_current_switches_to_remaining() {
        login("alice", "ghp_alice")
        store.beginAddAccount()
        login("bob", "ghp_bob")

        // 当前是 bob，删掉它应自动切到 alice
        val stillIn = store.removeAccount("bob")

        assertTrue(stillIn)
        assertEquals("必须自动切到剩下的账号", "alice", store.currentLogin())
        assertEquals("ghp_alice", store.token())
        assertEquals(listOf("alice"), store.accounts().map { it.login })
    }

    @Test
    fun remove_last_account_logs_out() {
        login("alice", "ghp_alice")

        val stillIn = store.removeAccount("alice")

        assertFalse("删掉最后一个账号就是登出", stillIn)
        assertNull(store.currentLogin())
        assertNull(store.token())
        assertFalse(store.isLoggedIn())
        assertTrue(store.accounts().isEmpty())
    }

    @Test
    fun remove_unknown_account_is_idempotent() {
        login("alice", "ghp_alice")
        // 重复删除不能把状态搞乱（比如误删当前会话）
        val r1 = store.removeAccount("nobody")
        assertTrue(r1)
        assertEquals("alice", store.currentLogin())
        assertEquals("ghp_alice", store.token())
    }

    @Test
    fun abort_add_account_restores_previous() {
        login("alice", "ghp_alice")

        store.beginAddAccount()
        // 用户在登录页按了返回，没登成
        store.abortAddAccount("alice")

        assertEquals("必须恢复到原账号", "alice", store.currentLogin())
        assertEquals("ghp_alice", store.token())
        assertTrue(store.isLoggedIn())
        assertEquals(1, store.accounts().size)
    }

    @Test
    fun abort_add_account_without_account_stays_logged_out() {
        store.beginAddAccount()
        store.abortAddAccount(null)

        assertFalse(store.isLoggedIn())
        assertNull(store.token())
    }

    @Test
    fun re_login_same_account_updates_instead_of_duplicating() {
        login("alice", "ghp_old")
        store.beginAddAccount()
        login("alice", "ghp_new")

        // 同一个 login 重新登录：应更新那一条，不是多出一条
        assertEquals(1, store.accounts().count { it.login == "alice" })
        assertEquals("ghp_new", store.accounts().first { it.login == "alice" }.token)
    }

    @Test
    fun re_login_preserves_addedAt() {
        login("alice", "ghp_old")
        val firstAddedAt = store.accounts().single().addedAt
        Thread.sleep(5)

        store.beginAddAccount()
        login("alice", "ghp_new")

        // "加入时间"不该因为重新登录而变 —— 它是账号排序的依据
        assertEquals(firstAddedAt, store.accounts().single().addedAt)
    }

    @Test
    fun has_account_detects_existing() {
        login("alice", "ghp_alice")
        assertTrue(store.hasAccount("alice"))
        assertFalse(store.hasAccount("bob"))
    }

    @Test
    fun accounts_list_is_stable_across_reloads() {
        login("alice", "t1")
        store.beginAddAccount()
        login("bob", "t2")
        store.beginAddAccount()
        login("carol", "t3")

        // 多次读取顺序必须一致（UI 依赖它）
        val first = store.accounts().map { it.login }
        repeat(3) {
            assertEquals(first, store.accounts().map { it.login })
        }
    }

    @Test
    fun avatar_is_kept_per_account() {
        login("alice", "t1")
        store.beginAddAccount()
        login("bob", "t2")

        store.switchTo("alice")
        assertEquals("https://avatar/alice.png", store.userAvatar())
        store.switchTo("bob")
        assertEquals("https://avatar/bob.png", store.userAvatar())
    }

    @Test
    fun pending_token_without_login_is_not_an_account() {
        // 设备码流程：先拿到 token，查 /user 之前还没有 login
        store.saveToken("ghp_pending", scope = null, method = "device_flow")

        // 此时不该凭空出现一个 login 为空的账号
        assertTrue("还没有 login 时不能新增账号条目", store.accounts().isEmpty())
        // token 本身可用（登录流程后续要靠它查 /user）
        assertEquals("ghp_pending", store.token())

        // 拿到 login 后补写，这时才落成正式账号
        store.saveUser("dave", null)
        assertEquals(1, store.accounts().size)
        assertEquals("dave", store.accounts().single().login)
        assertEquals("ghp_pending", store.accounts().single().token)
    }
}
