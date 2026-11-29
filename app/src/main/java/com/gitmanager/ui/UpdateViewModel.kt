package com.gitmanager.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gitmanager.data.AppLog
import com.gitmanager.data.SettingsStore
import com.gitmanager.update.UpdateCheck
import com.gitmanager.update.UpdateSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * 检查版本更新的状态。
 *
 * [Idle] / [Checking] / [Result] 三段：没有单独的"失败"状态，
 * 因为失败和"已是最新"在 UI 上是两种不同的文案，混在一起会让
 * 用户把检查失败误读成"我是最新版"（这一点由 [UpdateCheck.Failed] 保证）。
 */
sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class Result(val check: UpdateCheck) : UpdateUiState
}

/**
 * 检查更新。
 *
 * ## 自动检查与手动检查的区别
 * - 自动：每天首次打开 App 触发一次，**失败不打扰**（直接回到 Idle）。
 *   开屏就弹一个"检查更新失败"是最招人烦的打扰，而它本身无关紧要。
 * - 手动：用户在设置页点的，必须给出明确结果 —— 包括失败原因。
 *   点了没反应等于按钮坏了（规范 §7.6）。
 *
 * ## 为什么自动检查结果要留在 state 里
 * 检查出来有新版本时，用户可能正在别的页面。留一份 Available 状态，
 * 让 UI 能在合适的时机提示，而不是检查完就丢掉。
 */
class UpdateViewModel(
    private val settings: SettingsStore,
    private val currentVersion: String,
    private val checker: UpdateSource,
    /**
     * 取"今天"的 epochDay。
     *
     * 参数化而不是直接调 LocalDate.now()：每日节流是这块唯一有时间依赖的逻辑，
     * 而它错了的表现是"每天都不查"或"每次都查" —— 两种都不会报错。
     * 注入后能在测试里随意跨越日期验证。
     */
    private val today: () -> Long = { LocalDate.now().toEpochDay() },
) : ViewModel() {

    private companion object {
        const val TAG = "UpdateCheck"
    }

    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    /** 自动检查发现的新版本；用户没关掉提示前一直保留，用来做静默提示。*/
    private val _pendingAutoUpdate = MutableStateFlow<UpdateCheck.Available?>(null)
    val pendingAutoUpdate: StateFlow<UpdateCheck.Available?> = _pendingAutoUpdate.asStateFlow()

    /**
     * 每日首次打开时的自动检查。
     *
     * 用 viewModelScope 而不是独立进程：ViewModel 挂在 Activity 上，
     * 同一次启动只会执行一次（Compose 侧用 LaunchedEffect(Unit) 触发）。
     */
    fun autoCheckIfDue() {
        // 开关关掉时连"今天查过没有"都不必看，直接返回。
        // 位置必须在日期判断之前：反过来的话，用户关掉开关的那天
        // 恰好还没查过，就会被查一次，看起来像开关没生效。
        if (!settings.autoCheckUpdate) {
            AppLog.i(TAG, "自动检查更新已关闭，跳过")
            return
        }
        if (settings.lastUpdateCheckDay == today()) {
            AppLog.i(TAG, "今日已检查过更新，跳过")
            return
        }
        AppLog.i(TAG, "开始每日自动检查更新，当前版本 $currentVersion")
        check(silent = true)
    }

    /** 设置页点「检查更新」时调用。*/
    fun manualCheck() {
        check(silent = false)
    }

    fun dismissPending() {
        _pendingAutoUpdate.value = null
    }

    /** 关闭结果展示（用户看完"已是最新"或关掉失败提示）。*/
    fun clearResult() {
        if (_state.value is UpdateUiState.Result) _state.value = UpdateUiState.Idle
    }

    private fun check(silent: Boolean) {
        if (_state.value is UpdateUiState.Checking) return
        // 静默检查不进 _state：设置页的结果展示由用户主动点击驱动，
        // 自动检查悄悄写进去会让用户下次打开设置页时莫名看到上一次的结论
        if (!silent) _state.value = UpdateUiState.Checking

        viewModelScope.launch {
            val result = try {
                checker.check(currentVersion)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // checker 内部已把常见网络异常转成 Failed，这里是兜底：
                // 任何没预料到的异常都不能让"检查更新"这个动作崩掉
                AppLog.e(TAG, "检查更新异常", e)
                UpdateCheck.Failed("检查更新失败：${e.message ?: "未知错误"}")
            }

            // 无论成功失败都记下今天查过了：
            // 否则断网状态下每次冷启动都会重试，一天弹无数次
            settings.lastUpdateCheckDay = today()

            when (result) {
                is UpdateCheck.Available -> {
                    AppLog.i(TAG, "发现新版本 ${result.latestVersion}（当前 $currentVersion）")
                    // 自动检查发现的留在这里，由 UI 决定何时提示；
                    // 手动检查的结果直接进 state 展示
                    if (silent) _pendingAutoUpdate.value = result
                    else _state.value = UpdateUiState.Result(result)
                }
                is UpdateCheck.UpToDate -> {
                    AppLog.i(TAG, "已是最新版本 $currentVersion")
                    if (!silent) _state.value = UpdateUiState.Result(result)
                }
                is UpdateCheck.Failed -> {
                    AppLog.w(TAG, "检查更新失败：${result.message}")
                    // 失败绝不能显示成"已是最新"：那会让用户以为自己在用最新版。
                    // 自动检查失败则静默 —— 开屏弹错误是最招人烦的打扰
                    if (!silent) _state.value = UpdateUiState.Result(result)
                }
            }
            if (silent) _state.value = UpdateUiState.Idle
        }
    }
}
