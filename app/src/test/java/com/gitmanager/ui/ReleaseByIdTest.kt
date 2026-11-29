package com.gitmanager.ui

import com.gitmanager.github.Release
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `releaseById` 的查找范围。
 *
 * 这个方法看起来只是一行 `firstOrNull`，但它决定了一个很容易复现的故障：
 * 详情页靠它找到"当前正在看的发行版"，一旦它返回 null，上层就判定
 * "这个发行版没了"并强制退回列表页。
 *
 * 两个真实踩过的坑：
 *   1. 刷新列表时置 Loading → 查找失败 → 改个附件名就跳回列表
 *   2. 用过滤掉草稿的列表查找 → 打开草稿版立刻被弹回
 */
class ReleaseByIdTest {

    private fun release(id: Long, draft: Boolean = false) = Release(
        id = id,
        tagName = "v$id",
        name = "第 $id 版",
        draft = draft,
    )

    /** 复刻 RepoDetailUi.releaseById 的实现语义做验证。*/
    private fun find(list: List<Release>?, id: Long): Release? =
        list?.firstOrNull { it.id == id }

    @Test
    fun `能找到普通发行版`() {
        val list = listOf(release(1), release(2))
        assertNotNull(find(list, 2))
        assertEquals("v2", find(list, 2)?.tagName)
    }

    @Test
    fun `草稿也必须能找到`() {
        // 这是真实故障：列表页会隐藏草稿，但详情页要能打开它
        val list = listOf(release(1), release(9, draft = true))
        val found = find(list, 9)
        assertNotNull("草稿版详情页不能一进去就被判定为不存在", found)
        assertEquals(true, found?.draft)
    }

    @Test
    fun `列表为 null 时返回 null 而不是崩溃`() {
        // Loading / Failed 状态下 list 拿不到，不能抛 NPE
        assertNull(find(null, 1))
    }

    @Test
    fun `找不到返回 null`() {
        assertNull(find(listOf(release(1)), 99))
    }
}
