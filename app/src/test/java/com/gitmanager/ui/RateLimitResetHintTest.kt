package com.gitmanager.ui

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "还有多久重置"的文案。
 *
 * 这类时间文案的典型错误是**给出错误的确定性**：时间过了却说
 * "已重置"，让用户以为现在就能用，实际服务端还没轮转。
 * 所以边界情况要逐个验。
 */
class RateLimitResetHintTest {

    private val now = 1_700_000_000_000L  // 固定时刻，避免依赖真实时间

    private fun ready(resetEpochSec: Long) = RateLimitUi.Ready(
        coreRemaining = 100,
        coreLimit = 5000,
        searchRemaining = 10,
        searchLimit = 30,
        coreResetEpochSec = resetEpochSec,
        fetchedAtEpochMs = now,
    )

    @Test
    fun `服务端没给重置时间时不显示`() {
        // reset=0 表示字段缺失，此时不能编一个时间出来
        assertNull(ready(0L).resetHint(now))
    }

    @Test
    fun `已经过了重置时间时不显示`() {
        // 关键：不能显示"已重置"。时间过了但服务端可能还没轮转，
        // 说"已重置"会让人以为额度回来了
        val past = now / 1000 - 600
        assertNull(ready(past).resetHint(now))
    }

    @Test
    fun `一小时后显示小时和分钟`() {
        val hint = ready(now / 1000 + 90 * 60).resetHint(now)
        assertTrue(hint!!, hint.contains("1 小时"))
        assertTrue(hint, hint.contains("30 分钟"))
    }

    @Test
    fun `几十分钟显示分钟`() {
        val hint = ready(now / 1000 + 42 * 60).resetHint(now)
        assertTrue(hint!!, hint.contains("42 分钟"))
    }

    @Test
    fun `不到一分钟单独措辞`() {
        // 显示"0 分钟后重置"读起来像已经可以用了
        val hint = ready(now / 1000 + 30).resetHint(now)
        assertTrue(hint!!, hint.contains("不到 1 分钟"))
    }

    @Test
    fun `整小时不显示0分钟`() {
        val hint = ready(now / 1000 + 120 * 60).resetHint(now)
        assertTrue(hint!!, hint.contains("2 小时"))
    }
}
