package com.gitmanager.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网页链接的判别与浏览器选择。
 *
 * 背景：之前用 `LocalUriHandler.openUri()`，它只是发一个通用 ACTION_VIEW，
 * 系统会把**所有**声明能处理 http 的应用都列出来。实际遇到的选择器是
 * 「UC浏览器 / UC浏览器 / 优酷视频」—— 优酷这类 App 声明 http scheme
 * 是为了把流量导进自家应用，用户很容易点错。
 *
 * 现在的做法是主动找浏览器再精确启动，这里的用例守住其中的判断逻辑。
 */
class WebLauncherTest {

    @Test
    fun `http 与 https 交给浏览器`() {
        assertTrue(WebLauncher.isWebUrl("http://example.com"))
        assertTrue(WebLauncher.isWebUrl("https://github.com/settings/tokens?type=beta"))
    }

    @Test
    fun `大小写不影响判断`() {
        assertTrue(WebLauncher.isWebUrl("HTTPS://GitHub.com"))
        assertTrue(WebLauncher.isWebUrl("Http://a.b"))
    }

    @Test
    fun `前后空白被忽略`() {
        // 用户从别处粘贴地址时常带空格或换行
        assertTrue(WebLauncher.isWebUrl("  https://a.b  "))
        assertTrue(WebLauncher.isWebUrl("\nhttps://a.b\n"))
    }

    @Test
    fun `非 http 协议不塞给浏览器`() {
        // 这些各有自己的处理者，硬给浏览器会失败或行为诡异
        assertFalse(WebLauncher.isWebUrl("mailto:a@b.com"))
        assertFalse(WebLauncher.isWebUrl("market://details?id=x"))
        assertFalse(WebLauncher.isWebUrl("tg://resolve?domain=x"))
        assertFalse(WebLauncher.isWebUrl("file:///sdcard/x.html"))
    }

    @Test
    fun `空串与垃圾输入不崩溃`() {
        assertFalse(WebLauncher.isWebUrl(""))
        assertFalse(WebLauncher.isWebUrl("   "))
        assertFalse(WebLauncher.isWebUrl("not a url"))
    }

    @Test
    fun `近似但不是 http 的前缀不能被误判`() {
        // "httpfoo://" 不是 http 协议，靠 startsWith("http://") 精确排除
        assertFalse(WebLauncher.isWebUrl("httpfoo://a.b"))
        assertFalse(WebLauncher.isWebUrl("httpsx://a.b"))
    }

    @Test
    fun `已知浏览器列表覆盖国内主流`() {
        // 国内 ROM 常自带私有浏览器，只认 Chrome 会漏掉一大片设备
        val list = WebLauncher.KNOWN_BROWSERS
        assertTrue("缺少 UC", list.any { it.contains("uc", ignoreCase = true) })
        assertTrue("缺少 QQ 浏览器", list.any { it.contains("tencent") })
        assertTrue("缺少夸克", list.any { it.contains("quark") })
        assertTrue("缺少 Chrome", list.any { it.contains("chrome") })
    }

    @Test
    fun `已知浏览器列表无重复`() {
        val list = WebLauncher.KNOWN_BROWSERS
        assertTrue("包名重复会让兜底顺序失去意义", list.size == list.toSet().size)
    }
}
