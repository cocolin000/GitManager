package com.gitmanager.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gitmanager.data.AppLog
import com.gitmanager.data.TokenStore
import com.gitmanager.github.AuthError
import com.gitmanager.github.GithubConfig
import com.gitmanager.github.GithubApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** API 额度的界面状态。*/
sealed interface RateLimitUi {
    /** 还没查过（首次进入设置页时的初始态）。*/
    data object Idle : RateLimitUi

    data object Loading : RateLimitUi

    data class Ready(
        val coreRemaining: Int,
        val coreLimit: Int,
        val searchRemaining: Int,
        val searchLimit: Int,
        /** 核心额度的重置时刻（Unix 秒）；0 表示服务端没给。*/
        val coreResetEpochSec: Long,
        /** 查询成功的时刻（用于算"还有多久重置"）。*/
        val fetchedAtEpochMs: Long,
    ) : RateLimitUi {
        /**
         * 距离重置还有多久，给人看的文字。
         *
         * 为空表示没法算（服务端没给 reset）。**不显示"已重置"之类的猜测**：
         * 时间过了但服务端可能还没轮转，说"已重置"会让人以为现在就有额度了。
         */
        fun resetHint(nowMs: Long): String? {
            if (coreResetEpochSec <= 0L) return null
            val leftMs = coreResetEpochSec * 1000 - nowMs
            if (leftMs <= 0L) return null
            val minutes = leftMs / 60_000
            return when {
                minutes >= 60 -> "${minutes / 60} 小时 ${minutes % 60} 分钟后重置"
                minutes >= 1 -> "$minutes 分钟后重置"
                else -> "不到 1 分钟后重置"
            }
        }
    }

    data class Failed(val message: String) : RateLimitUi
}

/**
 * 设置页的 ViewModel。
 *
 * 单独一个而不是塞进 MainActivity：设置页有自己的异步状态（额度查询、
 * 失败提示），混进主界面的状态里会让 MainActivity 越来越难读。
 */
class SettingsViewModel(private val tokenStore: TokenStore) : ViewModel() {

    private companion object {
        const val TAG = "Settings"
    }

    private val api = GithubApiClient(
        config = GithubConfig(clientId = ""),
        tokenProvider = { tokenStore.token() },
    )

    private val _rateLimit = MutableStateFlow<RateLimitUi>(RateLimitUi.Idle)
    val rateLimit: StateFlow<RateLimitUi> = _rateLimit.asStateFlow()

    /**
     * 查询额度。
     *
     * 不自动在进入设置页时调用：这是个会消耗一次额度的请求（虽然
     * `/rate_limit` 在 GitHub 上不计数，但没必要赌这一点），
     * 而且多数人进设置不是为了看额度。改成点一下才查，行为可预期。
     */
    fun refreshRateLimit() {
        if (_rateLimit.value is RateLimitUi.Loading) return
        _rateLimit.update { RateLimitUi.Loading }
        viewModelScope.launch {
            try {
                val detail = api.rateLimitDetail()
                AppLog.i(
                    TAG,
                    "额度查询成功：core ${detail.core.remaining}/${detail.core.limit} " +
                        "search ${detail.search.remaining}/${detail.search.limit}",
                )
                _rateLimit.value = RateLimitUi.Ready(
                    coreRemaining = detail.core.remaining,
                    coreLimit = detail.core.limit,
                    searchRemaining = detail.search.remaining,
                    searchLimit = detail.search.limit,
                    coreResetEpochSec = detail.core.reset,
                    fetchedAtEpochMs = System.currentTimeMillis(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "额度查询失败", e)
                _rateLimit.value = RateLimitUi.Failed(
                    friendlyError(e)
                )
            }
        }
    }
}

/**
 * 把异常翻成给用户看的话。
 *
 * 文案与 RepoDetailViewModel.friendly 保持一致：同一个错误在两处
 * 说成不同的话，用户会以为发生了两回事。
 */
private fun friendlyError(e: Throwable): String = when (e) {
    is AuthError.BadCredentials -> "登录已失效，请重新登录"
    is AuthError.RateLimited -> "API 限额已用尽，请稍后再试"
    is AuthError.InsufficientScope -> "当前授权缺少查看额度的权限"
    is AuthError.Network -> "网络不可用：${e.message}"
    else -> e.message ?: "查询失败"
}
