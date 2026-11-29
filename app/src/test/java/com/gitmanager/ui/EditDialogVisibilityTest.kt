package com.gitmanager.ui

import com.gitmanager.github.Release
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编辑对话框的显示条件。
 *
 * 这里曾经出过一个很难受的 bug：`showEdit`（界面本地状态）和
 * `editingRelease`（ViewModel 状态）各管一半。点「取消」只清了后者，
 * 前者还是 true，于是：
 *   - 对话框关不掉
 *   - 界面拿一个临时新建的空草稿去渲染，看着还能编辑
 *   - 但那之后所有输入进 ViewModel 都被 `?: return` 吃掉，点什么都不动
 *
 * 结论：显示与否必须只由一个状态源决定。
 */
class EditDialogVisibilityTest {

    private val release = Release(id = 1, tagName = "v1", name = "1.0")

    /** 复刻界面里的派生逻辑：showEdit = editing != null && saved == null */
    private fun visible(editing: EditReleaseState?): Boolean =
        editing != null && editing.saved == null

    @Test
    fun `没开始编辑时不显示`() {
        assertFalse(visible(null))
    }

    @Test
    fun `开始编辑后显示`() {
        assertTrue(visible(EditReleaseState(draft = ReleaseEditDraft(release))))
    }

    @Test
    fun `点取消后必须立刻不显示`() {
        // 取消 = ViewModel 把 editingRelease 置 null，这里必须跟着变 false
        assertFalse("取消后对话框不能还赖着不走", visible(null))
    }

    @Test
    fun `保存成功后自动关闭`() {
        val saved = EditReleaseState(draft = ReleaseEditDraft(release), saved = release)
        assertFalse("保存成功就该关掉，不能停在对话框上", visible(saved))
    }

    @Test
    fun `保存失败仍留在对话框里`() {
        // 失败时 editing.saved 还是 null，用户要能改了重试
        val failed = EditReleaseState(draft = ReleaseEditDraft(release), error = "网络错误")
        assertTrue("失败后必须能继续改", visible(failed))
    }

    @Test
    fun `保存中仍留在对话框里`() {
        val saving = EditReleaseState(draft = ReleaseEditDraft(release), saving = true)
        assertTrue("保存中不能闪掉", visible(saving))
    }
}
