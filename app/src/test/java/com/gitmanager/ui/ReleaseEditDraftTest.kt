package com.gitmanager.ui

import com.gitmanager.github.Release
import com.gitmanager.github.ReleaseAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 编辑草稿的"改了什么"计算。
 *
 * 这层存在的唯一理由就是**取消时什么都不做**，所以测试重点不是"能不能删"，
 * 而是"提交清单是否精确"：多算一项会误删用户没动过的附件，
 * 少算一项会让他改了却没生效。
 */
class ReleaseEditDraftTest {

    private fun asset(id: Long, name: String) =
        ReleaseAsset(id = id, name = name, size = 100)

    private fun release(
        assets: List<ReleaseAsset> = listOf(asset(1, "a.apk"), asset(2, "b.apk")),
        name: String? = "1.0",
        body: String? = "说明",
        draft: Boolean = false,
        prerelease: Boolean = false,
    ) = Release(
        id = 99, tagName = "v1.0", name = name, body = body,
        draft = draft, prerelease = prerelease, assets = assets,
    )

    private fun draft(r: Release = release()) = ReleaseEditDraft(r)

    private fun file(name: String) = File.createTempFile("tmpx", name).apply { deleteOnExit() }

    // ---------------------------------------------------------- isDirty

    @Test
    fun `刚创建时没有改动`() {
        assertFalse("打开编辑器不等于要提交", draft().isDirty)
    }

    @Test
    fun `改标题算改动`() {
        assertTrue(draft().withTitle("2.0").isDirty)
    }

    @Test
    fun `标题改回原值不算改动`() {
        // 用户输入后又删回来，不该让"保存"按钮亮着
        assertFalse(draft().withTitle("2.0").withTitle("1.0").isDirty)
    }

    @Test
    fun `改说明算改动`() {
        assertTrue(draft().withBody("新说明").isDirty)
    }

    @Test
    fun `草稿开关算改动`() {
        assertTrue(draft().withDraft(true).isDirty)
    }

    @Test
    fun `预发布开关算改动`() {
        assertTrue(draft().withPrerelease(true).isDirty)
    }

    @Test
    fun `标记删除附件算改动`() {
        assertTrue(draft().markDeleted(1).isDirty)
    }

    @Test
    fun `删除后又撤销不算改动`() {
        assertFalse(draft().markDeleted(1).undoDelete(1).isDirty)
    }

    @Test
    fun `改名算改动`() {
        assertTrue(draft().rename(1, "new.apk").isDirty)
    }

    @Test
    fun `改成一模一样的名字不算改动`() {
        assertFalse("名字没变就不该提交一次改名请求", draft().rename(1, "a.apk").isDirty)
    }

    @Test
    fun `加了待上传文件算改动`() {
        assertTrue(draft().addFile(file(".apk"), "c.apk").isDirty)
    }

    // ---------------------------------------------------------- 提交清单

    @Test
    fun `只有标记删除的才进删除清单`() {
        val d = draft().markDeleted(1)
        assertEquals(1, d.toDelete.size)
        assertEquals(1L, d.toDelete[0].asset.id)
    }

    @Test
    fun `撤销删除后不在删除清单里`() {
        // 这条最关键：撤销必须真的撤销，不能只是界面上划线消失
        val d = draft().markDeleted(1).undoDelete(1)
        assertTrue("撤销后绝不能还留着删除项", d.toDelete.isEmpty())
    }

    @Test
    fun `改名清单只包含真的改了名的`() {
        val d = draft().rename(1, "new.apk").rename(2, "b.apk")
        // 2 号改成同名，不该出现在清单里
        assertEquals(listOf(1L to "new.apk"), d.toRename)
    }

    @Test
    fun `被删除的附件不会同时出现在改名清单里`() {
        // 删了又改名的组合：以删除为准，避免"改名一个已经删掉的资源"报 404
        val d = draft().rename(1, "new.apk").markDeleted(1)
        assertTrue(d.toRename.isEmpty())
        assertEquals(1, d.toDelete.size)
    }

    @Test
    fun `待上传清单只包含新选的文件`() {
        val f = file(".apk")
        val d = draft().addFile(f, "c.apk")
        assertEquals(1, d.toUpload.size)
        assertEquals("c.apk", d.toUpload[0].name)
    }

    @Test
    fun `移除待上传项后不再提交`() {
        val d = draft().addFile(file(".apk"), "c.apk")
        val removed = d.removePending(0)
        assertTrue("移除后不该再上传", removed.toUpload.isEmpty())
        assertFalse(removed.isDirty)
    }

    @Test
    fun `没有任何改动时三个清单都为空`() {
        val d = draft()
        assertTrue(d.toDelete.isEmpty())
        assertTrue(d.toRename.isEmpty())
        assertTrue(d.toUpload.isEmpty())
    }

    // ---------------------------------------------------------- 重名检查

    @Test
    fun `重名检查能发现与已有附件冲突`() {
        val d = draft()
        assertTrue(d.nameConflict("a.apk", exceptAssetId = 2))
    }

    @Test
    fun `重名检查排除自己`() {
        // 改 1 号附件名字时，它自己的原名不算冲突
        val d = draft()
        assertFalse("和自己原名相同不是冲突", d.nameConflict("a.apk", exceptAssetId = 1))
    }

    @Test
    fun `已标记删除的附件不再占用名字`() {
        // 常见操作："删掉旧的 a.apk，再传一个新的 a.apk"
        // 如果删除的还占着名字，这个操作会被误判为重名
        val d = draft().markDeleted(1)
        assertFalse("待删除的附件不该占名字", d.nameConflict("a.apk", exceptAssetId = 2))
    }

    @Test
    fun `重名检查能发现与待上传项冲突`() {
        val d = draft().addFile(file(".apk"), "c.apk")
        assertTrue(d.nameConflict("c.apk", exceptAssetId = null))
    }

    @Test
    fun `显示名优先用改后的名字`() {
        val d = draft().rename(1, "new.apk")
        val item = d.assets.filterIsInstance<DraftAsset.Existing>()
            .first { it.asset.id == 1L }
        assertEquals("new.apk", item.displayName)
    }
}
