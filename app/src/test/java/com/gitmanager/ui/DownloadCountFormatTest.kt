package com.gitmanager.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 发行版列表里下载次数的展示文本。
 *
 * 纯格式问题，但显示错了会让人把「1,234」读成「1234 万」之类的量级误会，
 * 而这类错误人眼扫过去根本不会注意。
 */
class DownloadCountFormatTest {

    @Test
    fun `小数字不加分隔符`() {
        assertEquals("0", formatDownloadCount(0))
        assertEquals("7", formatDownloadCount(7))
        assertEquals("999", formatDownloadCount(999))
    }

    @Test
    fun `四位以上加千分位`() {
        assertEquals("1,000", formatDownloadCount(1000))
        assertEquals("12,345", formatDownloadCount(12_345))
        assertEquals("1,234,567", formatDownloadCount(1_234_567))
    }
}
