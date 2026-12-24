package com.gitmanager.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 额度条的填充比例与危险判定。
 *
 * 方向（剩余 vs 已用）曾经搞反过一次：界面上只是"条几乎空着"，
 * 肉眼看不出来，所以这里把方向钉死。
 */
class QuotaBarTest {

    @Test
    fun `满额时条是满的`() {
        assertEquals(1f, quotaRatio(5000, 5000), 0.0001f)
    }

    @Test
    fun `额度几乎没用时条接近满格`() {
        // 4978/5000 曾经画成 0.44%（一小截绿竖线）——按剩余口径应是 99.56%
        assertEquals(0.9956f, quotaRatio(4978, 5000), 0.0001f)
    }

    @Test
    fun `剩余越多条越长`() {
        assertTrue(
            "剩余多的条必须更长（方向搞反的回归）",
            quotaRatio(4000, 5000) > quotaRatio(1000, 5000),
        )
    }

    @Test
    fun `归零时条是空的`() {
        assertEquals(0f, quotaRatio(0, 5000), 0.0001f)
    }

    @Test
    fun `越界值被夹到 0 和 1`() {
        assertEquals(0f, quotaRatio(-10, 5000), 0.0001f)
        assertEquals(1f, quotaRatio(6000, 5000), 0.0001f)
    }

    @Test
    fun `总量为 0 时不除零`() {
        // 服务端字段缺失时 limit 会是 0，不能崩、也不能画出满条
        assertEquals(0f, quotaRatio(0, 0), 0.0001f)
        assertFalse(quotaDanger(0, 0))
    }

    @Test
    fun `剩余降到百分之五才变危险`() {
        assertTrue(quotaDanger(250, 5000))   // 正好 5%
        assertFalse(quotaDanger(251, 5000))  // 5.02%
        assertFalse(quotaDanger(4978, 5000))
        assertTrue(quotaDanger(0, 5000))
    }
}
