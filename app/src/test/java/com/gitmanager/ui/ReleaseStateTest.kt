package com.gitmanager.ui

import androidx.compose.ui.graphics.Color
import com.gitmanager.github.Release
import com.gitmanager.github.ReleaseAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 发行版相关的状态推导。
 *
 * 这些逻辑决定「首页显示哪个版本」「点进详情看哪一条」，
 * 算错的表现是显示旧版本或空白页 —— 属于不可接受但不容易肉眼发现的错误。
 */
class ReleaseStateTest {

    private fun release(
        id: Long,
        tag: String,
        published: String? = null,
        draft: Boolean = false,
        prerelease: Boolean = false,
        assets: List<ReleaseAsset> = emptyList(),
    ) = Release(
        id = id,
        tagName = tag,
        name = tag,
        publishedAt = published,
        draft = draft,
        prerelease = prerelease,
        assets = assets,
    )

    private fun ui(list: List<Release>?) = RepoDetailUi(
        releases = SectionState.Ready(list),
    )

    @Test
    fun latest_is_first_of_api_list() {
        // GitHub 的 /releases 已按 published_at 倒序返回，第一个就是最新
        val list = listOf(
            release(3, "oss-177", "2024-11-19T08:00:00Z"),
            release(2, "oss-175", "2024-11-08T08:00:00Z"),
            release(1, "oss-174", "2024-11-08T07:00:00Z"),
        )
        assertEquals("oss-177", ui(list).latestRelease?.tagName)
    }

    @Test
    fun latest_is_null_when_no_releases() {
        assertNull(ui(emptyList()).latestRelease)
        assertNull(ui(null).latestRelease)
    }

    @Test
    fun drafts_are_excluded_from_list() {
        // 草稿是作者还没发布的版本，不该出现在任何列表里
        val list = listOf(
            release(1, "v2.0-draft", draft = true),
            release(2, "v1.0", "2024-01-01T00:00:00Z"),
        )
        val all = ui(list).allReleases
        assertEquals(1, all.size)
        assertEquals("v1.0", all[0].tagName)
    }

    @Test
    fun prerelease_stays_visible_but_flagged() {
        // 预发布是"已发布但不够稳定"，必须可见（有人就是要装测试版）
        val list = listOf(
            release(2, "v2.0-beta", "2024-06-01T00:00:00Z", prerelease = true),
            release(1, "v1.0", "2024-01-01T00:00:00Z"),
        )
        val all = ui(list).allReleases
        assertEquals(2, all.size)
        assertTrue(all.first { it.tagName == "v2.0-beta" }.prerelease)
    }

    @Test
    fun releaseById_finds_opened_release() {
        val list = listOf(
            release(3, "oss-177"),
            release(2, "oss-175"),
        )
        val state = ui(list).copy(openedReleaseId = 2)
        assertEquals("oss-175", state.releaseById(2)?.tagName)
    }

    @Test
    fun releaseById_returns_null_for_unknown_id() {
        // 列表刷新后旧 id 可能消失，页面要能识别并退回列表而不是空白
        val state = ui(listOf(release(1, "v1"))).copy(openedReleaseId = 999)
        assertNull(state.releaseById(999))
    }

    @Test
    fun release_count_shown_on_home_entry() {
        // 首页「发行版」右侧的数字要和列表条数一致
        val list = listOf(
            release(3, "a"),
            release(2, "b"),
            release(1, "c", draft = true),
        )
        assertEquals("草稿不算进数量", 2, ui(list).allReleases.size)
    }

    @Test
    fun source_archive_uses_selected_branch() {
        val repo = com.gitmanager.github.Repo(
            id = 1,
            name = "Ray_Max_Player",
            fullName = "cocolin000/Ray_Max_Player",
            defaultBranch = "main",
        )
        val u = RepoDetailUi(selectedBranch = "dev")
        val urls = u.sourceArchives(repo.fullName).map { it.url }
        assertTrue("源码包必须指向当前分支：$urls", urls.all { it.contains("/refs/heads/dev") })
    }
}
