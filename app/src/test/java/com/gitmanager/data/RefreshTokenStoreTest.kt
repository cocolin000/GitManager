package com.gitmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 刷新令牌的存取。
 *
 * 这块的 bug 特征是"一次刷新看起来成功了，第二次却必然失败"，
 * 或者"切换账号后令牌串了"。两者在手工测试里极难发现：
 * 前者要等 16 小时，后者要恰好卡在刷新与切换之间。
 */
class RefreshTokenStoreTest {

    private lateinit var store: TokenStore

    @Before
    fun setUp() {
        store = TokenStore(TokenStore.InMemoryPrefs())
    }

    private fun login(
        login: String,
        token: String = "gho_$login",
        refresh: String? = "ghr_$login",
        expiresAt: Long = 1_000L,
    ) {
        // 与生产流程一致：已有登录态时再登录，必须先进入"新增账号"模式，
        // 否则 saveToken 会把新令牌写进旧账号（多账号逻辑靠这个隔离）
        if (store.isLoggedIn()) store.beginAddAccount()
        store.saveToken(
            token = token,
            scope = "repo",
            method = "device_flow",
            refreshToken = refresh,
            expiresAt = expiresAt,
        )
        store.saveUser(login, null)
    }

    // ---------- 基础读写 ----------

    @Test
    fun `登录时保存的刷新令牌能读回`() {
        login("alice", token = "gho_a", refresh = "ghr_a", expiresAt = 28_800_000L)

        assertEquals("ghr_a", store.refreshToken())
        assertEquals(28_800_000L, store.tokenExpiresAt())
        assertEquals("gho_a", store.token())
    }

    @Test
    fun `没有刷新令牌时读回 null 而不是空串`() {
        // PAT 场景：本来就没有刷新令牌
        store.saveToken("ghp_x", scope = "repo", method = "pat")
        store.saveUser("alice", null)

        assertNull(store.refreshToken())
        assertEquals(0L, store.tokenExpiresAt())
    }

    @Test
    fun `刷新令牌同时进入账号列表`() {
        login("alice", token = "gho_a", refresh = "ghr_a", expiresAt = 500L)

        val acc = store.accounts().first { it.login == "alice" }
        assertEquals("ghr_a", acc.refreshToken)
        assertEquals(500L, acc.tokenExpiresAt)
        assertEquals("gho_a", acc.token)
    }

    // ---------- 刷新写入 ----------

    @Test
    fun `刷新结果同时更新当前槽位与账号列表`() {
        login("alice", token = "gho_old", refresh = "ghr_old", expiresAt = 100L)

        val ok = store.saveRefreshedTokens(
            expectedLogin = "alice",
            accessToken = "gho_new",
            refreshToken = "ghr_new",
            expiresAt = 200L,
        )

        assertTrue(ok)
        assertEquals("gho_new", store.token())
        // 必须覆盖成新的：旧 ghr 已作废，留着下次刷新必挂
        assertEquals("ghr_new", store.refreshToken())
        assertEquals(200L, store.tokenExpiresAt())

        // 列表里那一份也要同步，否则切走再切回来会读到旧令牌
        val acc = store.accounts().first { it.login == "alice" }
        assertEquals("gho_new", acc.token)
        assertEquals("ghr_new", acc.refreshToken)
    }

    @Test
    fun `切换账号再切回能读到刷新后的令牌`() {
        login("alice", token = "gho_a_old", refresh = "ghr_a_old")
        login("bob", token = "gho_b", refresh = "ghr_b")

        // 切回 alice 刷新
        assertTrue(store.switchTo("alice"))
        store.saveRefreshedTokens("alice", "gho_a_new", "ghr_a_new", 999L)

        // 切到 bob 再切回
        assertTrue(store.switchTo("bob"))
        assertEquals("ghr_b", store.refreshToken())
        assertTrue(store.switchTo("alice"))
        assertEquals("gho_a_new", store.token())
        assertEquals("ghr_a_new", store.refreshToken())
    }

    // ---------- 账号切换保护（最容易出隐蔽 bug 的地方） ----------

    @Test
    fun `刷新期间账号已切换则拒绝写入`() {
        login("alice", token = "gho_a", refresh = "ghr_a")
        login("bob", token = "gho_b", refresh = "ghr_b")

        // 模拟：alice 的刷新请求还在飞，用户切到了 bob
        val ok = store.saveRefreshedTokens(
            expectedLogin = "alice",
            accessToken = "gho_a_new",
            refreshToken = "ghr_a_new",
            expiresAt = 1L,
        )

        assertFalse("账号已切换，必须拒绝写入", ok)
        // bob 的凭据绝不能被 alice 的刷新结果覆盖
        assertEquals("gho_b", store.token())
        assertEquals("ghr_b", store.refreshToken())
        assertEquals("bob", store.currentLogin())
    }

    @Test
    fun `账号切换后拒绝写入时不应污染账号列表`() {
        login("alice", token = "gho_a", refresh = "ghr_a")
        login("bob", token = "gho_b", refresh = "ghr_b")

        store.saveRefreshedTokens("alice", "gho_a_new", "ghr_a_new", 1L)

        val alice = store.accounts().first { it.login == "alice" }
        assertEquals("alice 的记录不该被改动", "gho_a", alice.token)
        assertEquals("ghr_a", alice.refreshToken)
    }

    @Test
    fun `未登录时刷新写入返回 false`() {
        val ok = store.saveRefreshedTokens("alice", "gho_x", "ghr_x", 1L)
        assertFalse(ok)
    }

    // ---------- 旧数据兼容 ----------

    @Test
    fun `旧版本没有刷新字段的账号能正常读取`() {
        // 模拟旧版本存下的 JSON：没有 refreshToken / tokenExpiresAt
        val prefs = TokenStore.InMemoryPrefs()
        prefs.edit()
            .putString(
                "accounts",
                """[{"login":"legacy","token":"gho_legacy","scope":"repo","method":"device_flow","addedAt":1}]"""
            )
            .putString("github_token", "gho_legacy")
            .putString("user_login", "legacy")
            .apply()

        val old = TokenStore(prefs)
        // 关键：不能因为缺字段就抛异常 —— 那会让升级用户整个账号列表读不出来
        assertEquals("legacy", old.currentLogin())
        assertEquals("gho_legacy", old.token())
        assertNull(old.refreshToken())
        assertEquals(0L, old.tokenExpiresAt())
    }

    @Test
    fun `旧账号在刷新后能补上刷新令牌`() {
        val prefs = TokenStore.InMemoryPrefs()
        prefs.edit()
            .putString(
                "accounts",
                """[{"login":"legacy","token":"gho_legacy","addedAt":1}]"""
            )
            .putString("github_token", "gho_legacy")
            .putString("user_login", "legacy")
            .apply()

        val old = TokenStore(prefs)
        assertTrue(old.saveRefreshedTokens("legacy", "gho_new", "ghr_new", 42L))

        assertEquals("gho_new", old.token())
        assertEquals("ghr_new", old.refreshToken())
        assertEquals(42L, old.tokenExpiresAt())
    }

    // ---------- 清理 ----------

    @Test
    fun `clear 之后刷新令牌也没了`() {
        login("alice")
        store.clear()
        assertNull(store.refreshToken())
        assertEquals(0L, store.tokenExpiresAt())
    }

    @Test
    fun `删除当前账号后刷新令牌不残留`() {
        login("alice", token = "gho_a", refresh = "ghr_a")
        login("bob", token = "gho_b", refresh = "ghr_b")
        assertTrue(store.switchTo("bob"))

        store.removeAccount("bob")

        // 删掉当前账号后应落到另一个账号或空，绝不能读出一个"幽灵"刷新令牌
        val r = store.refreshToken()
        if (store.currentLogin() == "alice") {
            assertEquals("ghr_a", r)
        } else {
            assertNull(r)
        }
    }
}
