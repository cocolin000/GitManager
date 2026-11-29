package com.gitmanager.ui

import com.gitmanager.github.Release
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编辑对话框的完整生命周期：打开 → 改 → 取消 / 保存 → 再打开。
 *
 * 复刻 ViewModel 的状态流转（不依赖网络），重点验证一个状态源是否够用：
 * 每一步之后"对话框该不该显示"都必须由 editingRelease 单独决定。
 */
class EditLifecycleTest {

    private val release = Release(id = 1, tagName = "v1", name = "1.0", body = "旧说明")

    /** 模拟 ViewModel 的一个可变状态槽 */
    private var editing: EditReleaseState? = null

    // ---- 复刻 ViewModel 的行为 ----
    private fun begin() { editing = EditReleaseState(draft = ReleaseEditDraft(release)) }
    private fun cancel() { editing = null }
    private fun editTitle(v: String) {
        val cur = editing ?: return
        editing = cur.copy(draft = cur.draft.withTitle(v))
    }
    private fun saveSucceeded() {
        val cur = editing ?: return
        editing = cur.copy(saved = release)
    }
    private fun clearResult() { editing = null }

    /** 界面派生：显示与否只看 editing 一个源 */
    private fun visible() = editing != null && editing!!.saved == null

    @Test
    fun `完整走一遍 打开-取消-再打开`() {
        assertFalse(visible())

        begin()
        assertTrue("点编辑应打开", visible())

        editTitle("2.0")
        assertEquals("2.0", editing!!.draft.title)

        cancel()
        assertFalse("取消后必须关闭", visible())
        assertNull("取消后不应留下任何草稿", editing)

        // 关键：取消后还能再打开，且是干净的草稿
        begin()
        assertTrue("取消后必须能重新打开", visible())
        assertEquals("重新打开应回到原值，不能带着上次的改动", "1.0", editing!!.draft.title)
        assertFalse(editing!!.draft.isDirty)
    }

    @Test
    fun `取消后再操作必须仍然有效`() {
        // 这是用户报的现象："取消后也不能操作了"
        begin()
        cancel()
        begin()
        editTitle("2.0")
        assertEquals("取消过之后输入必须还能生效", "2.0", editing!!.draft.title)
        assertTrue(editing!!.draft.isDirty)
    }

    @Test
    fun `保存成功后关闭`() {
        begin()
        editTitle("2.0")
        saveSucceeded()
        assertFalse("保存成功应关闭", visible())
    }

    @Test
    fun `保存成功后再次编辑是干净草稿`() {
        begin()
        editTitle("2.0")
        saveSucceeded()
        clearResult()

        begin()
        assertTrue(visible())
        assertEquals("重新编辑不该带上已保存的标题", "1.0", editing!!.draft.title)
        assertFalse("saved 残留不能污染新一次编辑", editing!!.draft.isDirty)
    }

    @Test
    fun `关掉保存结果提示后对话框不会弹回来`() {
        // 这个反直觉但很重要：cleqrResult 只是清"已保存"提示，
        // 不能因为清的时候 editing 还有值就重新显示
        begin()
        saveSucceeded()
        assertFalse(visible())
        clearResult()
        assertFalse(visible())
    }
}
