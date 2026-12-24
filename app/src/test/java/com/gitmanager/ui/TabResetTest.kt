package com.gitmanager.ui

import com.gitmanager.git.RepoOperation
import com.gitmanager.git.RepoStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 切走底部 tab 时「能不能把已打开的仓库关掉」的判断。
 *
 * 这里错了的后果很隐蔽：用户只是切了个 tab，正在跑的提交/推送就被打断，
 * 或者合并到一半的冲突解决现场没了 —— 界面上只表现为一次莫名其妙的失败。
 * 所以把规则抽成纯函数钉在测试里。
 */
class TabResetTest {

    private val status = RepoStatus(
        path = "/tmp/repo",
        head = "abc1234",
        branch = "main",
        empty = false,
        files = emptyList(),
    )

    private fun ready(
        busy: Boolean = false,
        operation: RepoOperation = RepoOperation.None,
    ) = LocalUiState.Ready(
        status = status,
        log = emptyList(),
        busy = busy,
        operation = operation,
    )

    private fun emptyRepo(busy: Boolean = false) =
        LocalUiState.EmptyRepo(status = status, identity = null, busy = busy)

    @Test
    fun `空闲的仓库可以复位回最近列表`() {
        assertTrue(canResetToPicker(ready(), cloning = false))
        assertTrue(canResetToPicker(emptyRepo(), cloning = false))
    }

    @Test
    fun `已经在列表页时不需要复位`() {
        assertFalse(canResetToPicker(LocalUiState.Picker(emptyList()), cloning = false))
    }

    @Test
    fun `写操作进行中不复位`() {
        assertFalse(canResetToPicker(ready(busy = true), cloning = false))
        assertFalse(canResetToPicker(emptyRepo(busy = true), cloning = false))
    }

    @Test
    fun `合并变基做到一半不复位`() {
        assertFalse(canResetToPicker(ready(operation = RepoOperation.Merging), cloning = false))
        assertFalse(canResetToPicker(ready(operation = RepoOperation.Rebasing), cloning = false))
    }

    @Test
    fun `clone 进行中不复位`() {
        assertFalse(canResetToPicker(ready(), cloning = true))
        assertFalse(
            "clone 在别的状态里跑着也不该复位",
            canResetToPicker(LocalUiState.Picker(emptyList()), cloning = true),
        )
    }

    @Test
    fun `错误状态下可以回到列表页重新选仓库`() {
        assertTrue(canResetToPicker(LocalUiState.Error("坏了"), cloning = false))
        assertTrue(canResetToPicker(LocalUiState.NeedPermission, cloning = false))
    }
}
