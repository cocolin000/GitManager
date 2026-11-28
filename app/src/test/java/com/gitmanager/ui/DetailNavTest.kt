package com.gitmanager.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 返回键的语义。
 *
 * 规则（对应规范附录 H 的分层返回）：
 *   文件预览 → 回到所在目录（不是退出代码页）
 *   代码/提交/发行版列表 → 回到仓库首页
 *   发行版详情 → 回到发行版列表（不是直接回首页）
 *   仓库首页 → 不处理（交给上层退出仓库）
 *
 * 写错的典型症状：看文件时按返回直接退出到仓库列表，
 * 用户丢失了刚才浏览的目录位置。
 */
class DetailNavTest {

    @Test
    fun home_does_not_consume_back() {
        // 首页要返回 false，上层才知道该退出仓库
        val (_, handled) = backState(RepoDetailUi(page = DetailPage.Home))
        assertFalse("首页不该拦返回键", handled)
    }

    @Test
    fun code_page_returns_home() {
        val (next, handled) = backState(RepoDetailUi(page = DetailPage.Code))
        assertTrue(handled)
        assertEquals(DetailPage.Home, next.page)
    }

    @Test
    fun file_preview_returns_to_directory_not_home() {
        // 关键用例：看文件按返回，必须停在代码页（只是关掉预览）
        val ui = RepoDetailUi(
            page = DetailPage.Code,
            codePath = "app/src/main",
            openedFile = SectionState.Loading,
        )
        val (next, handled) = backState(ui)
        assertTrue(handled)
        assertEquals("必须还留在代码页", DetailPage.Code, next.page)
        assertEquals("目录位置要保留", "app/src/main", next.codePath)
        assertNull("文件预览要关闭", next.openedFile)
    }

    @Test
    fun release_detail_returns_to_release_list() {
        val ui = RepoDetailUi(
            page = DetailPage.ReleaseDetail,
            openedReleaseId = 42L,
        )
        val (next, handled) = backState(ui)
        assertTrue(handled)
        assertEquals(DetailPage.Releases, next.page)
        assertNull("退出详情要清掉选中 id", next.openedReleaseId)
    }

    @Test
    fun releases_list_returns_home() {
        val (next, handled) = backState(RepoDetailUi(page = DetailPage.Releases))
        assertTrue(handled)
        assertEquals(DetailPage.Home, next.page)
    }

    @Test
    fun commits_page_returns_home() {
        val (next, handled) = backState(RepoDetailUi(page = DetailPage.Commits))
        assertTrue(handled)
        assertEquals(DetailPage.Home, next.page)
    }

    @Test
    fun file_preview_closed_shows_directory_on_second_back() {
        // 连按两次返回：先关预览，再回首页。不能一次跳到底
        val ui = RepoDetailUi(page = DetailPage.Code, openedFile = SectionState.Loading)
        val (afterFirst, _) = backState(ui)
        assertEquals(DetailPage.Code, afterFirst.page)

        val (afterSecond, handled) = backState(afterFirst)
        assertTrue(handled)
        assertEquals(DetailPage.Home, afterSecond.page)
    }
}
