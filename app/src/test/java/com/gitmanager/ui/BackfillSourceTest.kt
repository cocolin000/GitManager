package com.gitmanager.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 已部署站点把线上配置回填到选择器的逻辑。
 *
 * 这里的陷阱是：写成 `currentBranch.ifBlank { remoteBranch }` 看着对，
 * 但 currentBranch 初始就是仓库默认分支、永远非空，ifBlank 永不成立，
 * 线上配置永远回填不上。用户看到默认值，会以为自己配错或配置被改了。
 */
class BackfillSourceTest {

    private fun backfill(
        currentBranch: String = "main",
        currentPath: String = "/docs",
        defaultBranch: String = "main",
        remoteBranch: String? = "gh-pages",
        remotePath: String? = "/docs",
        firstLoad: Boolean = true,
    ) = backfillSource(
        currentBranch, currentPath, defaultBranch, remoteBranch, remotePath, firstLoad
    )

    @Test
    fun `首次加载时用线上的分支与目录`() {
        // 站点用的是 gh-pages，而仓库默认分支是 main ——
        // 界面必须显示 gh-pages，否则用户看到的是错的
        val (b, p) = backfill(remoteBranch = "gh-pages", remotePath = "/docs")
        assertEquals("gh-pages", b)
        assertEquals("/docs", p)
    }

    @Test
    fun `首次加载时根目录也能正确回填`() {
        val (_, p) = backfill(currentPath = "/docs", remotePath = "/", firstLoad = true)
        assertEquals("/", p)
    }

    @Test
    fun `首次加载时若没选过目录_用线上值覆盖默认 docs`() {
        // 默认是 /docs，线上是 / → 必须变成 /
        val (_, p) = backfill(
            currentPath = "/docs",
            remotePath = "/",
            firstLoad = true,
        )
        assertEquals("/", p)
    }

    @Test
    fun `线上没有发布源时不覆盖当前选择`() {
        val (b, p) = backfill(remoteBranch = null, remotePath = null, firstLoad = true)
        assertEquals("main", b)
        assertEquals("/docs", p)
    }

    @Test
    fun `线上分支为空串时视同没有`() {
        val (b, _) = backfill(remoteBranch = "   ", firstLoad = true)
        assertEquals("main", b)
    }

    @Test
    fun `刷新时不冲掉用户手动改过的分支`() {
        // 用户手动选了 dev，然后点了刷新 —— 不该被线上值冲掉
        val (b, _) = backfill(
            currentBranch = "dev",
            defaultBranch = "main",
            remoteBranch = "gh-pages",
            firstLoad = false,
        )
        assertEquals("dev", b)
    }

    @Test
    fun `刷新时用户没改过选择器_仍以线上值同步`() {
        // 当前值还等于默认值，说明用户没动过 → 可以同步成线上值
        val (b, _) = backfill(
            currentBranch = "main",
            defaultBranch = "main",
            remoteBranch = "gh-pages",
            firstLoad = false,
        )
        assertEquals("gh-pages", b)
    }

    @Test
    fun `刷新时用户改过的目录不被冲掉`() {
        val (_, p) = backfill(
            currentPath = "/",          // 用户手动改成根目录
            remotePath = "/docs",
            firstLoad = false,
        )
        assertEquals("/", p)
    }
}
