package com.gitmanager.ui

import com.gitmanager.data.SettingsStore
import com.gitmanager.data.TokenStore
import com.gitmanager.update.UpdateCheck
import com.gitmanager.update.UpdateSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 检查更新的状态机与每日节流。
 *
 * 这块最容易出的两类静默错误：
 *   1. 节流失效 —— 每次冷启动都查（用户无感，但白白耗流量和 API 限额），
 *      或者永远不查（功能形同虚设）
 *   2. 失败被当成"已是最新" —— 用户会一直以为自己用着最新版
 * 两者都不会崩溃、不会打日志，只能靠测试盯着。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UpdateViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    /** 假数据源：不联网，只记录被调了几次、返回预设结果。*/
    private class FakeSource(
        var result: UpdateCheck = UpdateCheck.UpToDate("1.0.0"),
    ) : UpdateSource {
        var calls = 0
        override suspend fun check(currentVersion: String): UpdateCheck {
            calls++
            return result
        }
    }

    private lateinit var settings: SettingsStore
    private lateinit var source: FakeSource
    private var day = 20000L

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        settings = SettingsStore(TokenStore.InMemoryPrefs(), forTest = Unit)
        source = FakeSource()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun vm() = UpdateViewModel(
        settings = settings,
        currentVersion = "1.0.0",
        checker = source,
        today = { day },
    )

    @Test
    fun `同一天第二次进入不重复检查`() = runTest(dispatcher) {
        val vm = vm()
        vm.autoCheckIfDue()
        advanceUntilIdle()
        assertEquals(1, source.calls)

        // 模拟用户关掉再开 App（新实例，但同一天）
        val vm2 = vm()
        vm2.autoCheckIfDue()
        advanceUntilIdle()
        assertEquals("同一天不该重复请求", 1, source.calls)
    }

    @Test
    fun `跨到第二天会再次检查`() = runTest(dispatcher) {
        val vm = vm()
        vm.autoCheckIfDue()
        advanceUntilIdle()
        assertEquals(1, source.calls)

        day += 1
        val vm2 = vm()
        vm2.autoCheckIfDue()
        advanceUntilIdle()
        assertEquals("第二天应该重新检查", 2, source.calls)
    }

    @Test
    fun `自动检查失败时不进结果状态`() = runTest(dispatcher) {
        // 开屏弹"检查更新失败"是最招人烦的打扰，且它无关紧要
        source.result = UpdateCheck.Failed("网络错误")
        val vm = vm()
        vm.autoCheckIfDue()
        advanceUntilIdle()
        assertEquals(UpdateUiState.Idle, vm.state.value)
        assertNull(vm.pendingAutoUpdate.value)
    }

    @Test
    fun `自动检查发现新版本时挂到 pending 而不是弹结果`() = runTest(dispatcher) {
        source.result = UpdateCheck.Available("1.1.0", "v1.1.0", "https://x", null)
        val vm = vm()
        vm.autoCheckIfDue()
        advanceUntilIdle()
        // 不打断用户，留给 UI 用 Snackbar 提示
        assertEquals(UpdateUiState.Idle, vm.state.value)
        assertEquals("1.1.0", vm.pendingAutoUpdate.value?.latestVersion)
    }

    @Test
    fun `手动检查失败必须展示原因而不是已是最新`() = runTest(dispatcher) {
        // 这条如果错了，用户会一直以为自己用的是最新版
        source.result = UpdateCheck.Failed("请求超时")
        val vm = vm()
        vm.manualCheck()
        advanceUntilIdle()
        val state = vm.state.value
        assertTrue(state is UpdateUiState.Result)
        assertTrue((state as UpdateUiState.Result).check is UpdateCheck.Failed)
    }

    @Test
    fun `手动检查成功后关闭结果回到 Idle`() = runTest(dispatcher) {
        val vm = vm()
        vm.manualCheck()
        advanceUntilIdle()
        assertTrue(vm.state.value is UpdateUiState.Result)
        vm.clearResult()
        assertEquals(UpdateUiState.Idle, vm.state.value)
    }

    @Test
    fun `自动检查失败也记下今天查过`() = runTest(dispatcher) {
        // 否则断网时每次冷启动都重试，一天弹无数次（虽然不弹窗，但白耗流量）
        source.result = UpdateCheck.Failed("网络错误")
        val vm = vm()
        vm.autoCheckIfDue()
        advanceUntilIdle()
        assertEquals(day, settings.lastUpdateCheckDay)

        val vm2 = vm()
        vm2.autoCheckIfDue()
        advanceUntilIdle()
        assertEquals(1, source.calls)
    }
}
