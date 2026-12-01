package com.gitmanager.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gitmanager.BuildConfig
import com.gitmanager.data.AppLog
import com.gitmanager.data.TokenStore
import com.gitmanager.github.AuthError
import com.gitmanager.github.Connectivity
import com.gitmanager.github.DeviceCodeResponse
import com.gitmanager.github.DeviceFlowClient
import com.gitmanager.github.GithubApiClient
import com.gitmanager.github.GithubConfig
import com.gitmanager.github.PatFormat
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 登录页的完整状态。用密封类而不是一堆 boolean，避免出现"既 loading 又 error"的非法态。*/
sealed interface LoginState {
    data object Idle : LoginState

    data object RequestingCode : LoginState

    /** 已拿到 user_code，等待用户在浏览器授权。*/
    data class AwaitingUser(
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String?,
        val elapsedSec: Int,
        val expiresInSec: Int,
    ) : LoginState

    /** PAT 登录：校验中。*/
    data object ValidatingPat : LoginState

    data object Success : LoginState

    data class Failed(
        val message: String,
        val hint: String?,
        val retryable: Boolean,
        /** 自检结果（用户点"检测网络"后填充）*/
        val diag: Connectivity.Report? = null,
    ) : LoginState
}

class LoginViewModel(
    private val tokenStore: TokenStore,
    private val clientFactory: (GithubConfig) -> DeviceFlowClient = {
        DeviceFlowClient(config = it)
    },
) : ViewModel() {

    private val _state = MutableStateFlow<LoginState>(LoginState.Idle)
    val state: StateFlow<LoginState> = _state.asStateFlow()

    private var pollJob: Job? = null

    private fun config() = GithubConfig(clientId = BuildConfig.GITHUB_CLIENT_ID)

    fun startLogin() {
        if (pollJob?.isActive == true) return

        pollJob = viewModelScope.launch {
            _state.value = LoginState.RequestingCode
            val client = clientFactory(config())

            val code: DeviceCodeResponse = try {
                client.requestDeviceCode()
            } catch (e: AuthError) {
                AppLog.w(TAG, "请求设备码失败", e)
                _state.value = e.toFailedState()
                return@launch
            } catch (e: Exception) {
                _state.value = LoginState.Failed(
                    "登录初始化失败：${e.message}", null, retryable = true
                )
                return@launch
            }

            _state.value = LoginState.AwaitingUser(
                userCode = code.userCode,
                verificationUri = code.verificationUri,
                verificationUriComplete = code.verificationUriComplete,
                elapsedSec = 0,
                expiresInSec = code.expiresInSec,
            )

            try {
                // 必须用 awaitTokenFull 而不是 awaitTokenWithScope：
                // 后者只返回 (token, scope)，会把 refresh_token 丢掉。
                // 丢掉的表现是"令牌 8 小时后失效、用户被强制重登"，
                // 而登录页看不出任何异常 —— 极难排查。
                val grant = client.awaitTokenFull(code) { elapsed ->
                    val cur = _state.value
                    if (cur is LoginState.AwaitingUser) {
                        _state.value = cur.copy(elapsedSec = elapsed)
                    }
                }

                val expiresAt = grant.expiresInSec
                    ?.takeIf { it > 0 }
                    ?.let { System.currentTimeMillis() + it * 1000L }
                    ?: 0L

                // method 必须记下来，否则账号页会显示"未知方式" ——
                // 用户看到这个会以为登录出了问题
                tokenStore.saveToken(
                    token = grant.token,
                    scope = grant.scope,
                    method = "device_flow",
                    refreshToken = grant.refreshToken,
                    expiresAt = expiresAt,
                )

                if (grant.refreshToken == null) {
                    // 没拿到刷新令牌通常意味着 OAuth App 没开 expiring tokens。
                    // 这不算错误（令牌长期有效），但记录下来，将来排查
                    // "为什么不会自动续期"时能直接对上。
                    AppLog.i(TAG, "本次授权未返回 refresh_token，令牌将长期有效")
                } else {
                    AppLog.i(TAG, "设备码登录成功，已保存刷新令牌")
                }
                _state.value = LoginState.Success
            } catch (e: AuthError) {
                _state.value = e.toFailedState()
            } catch (e: Exception) {
                _state.value = LoginState.Failed(
                    "登录失败：${e.message}", null, retryable = true
                )
            }
        }
    }

    /**
     * 用 Personal Access Token 登录。
     *
     * 严格先校验后保存：无效 token 绝不落盘，避免用户下次启动时
     * 带着一个坏 token 进入主界面、然后每个请求都 401。
     */
    fun loginWithPat(raw: String) {
        val token = when (val fmt = PatFormat.normalize(raw)) {
            is PatFormat.Result.Invalid -> {
                _state.value = LoginState.Failed(fmt.reason, fmt.hint, retryable = false)
                return
            }
            is PatFormat.Result.Valid -> fmt.token
        }

        viewModelScope.launch {
            _state.value = LoginState.ValidatingPat

            // 必须先真调一次 API：格式对但已撤销/权限不足的 token 只有服务端知道。
            val api = GithubApiClient(
                config = GithubConfig(clientId = ""),
                tokenProvider = { token },
            )
            try {
                val user = api.getCurrentUser()
                tokenStore.saveToken(token, scope = null, method = "pat")
                tokenStore.saveUser(user.login, user.avatarUrl)
                AppLog.i(TAG, "PAT 登录成功：${user.login}")
                _state.value = LoginState.Success
            } catch (e: AuthError.BadCredentials) {
                AppLog.w(TAG, "PAT 无效或已过期")
                _state.value = LoginState.Failed(
                    "Token 无效或已过期",
                    "请确认 token 未过期，且勾选了 repo 权限（访问私有仓库必需）。",
                    retryable = false,
                )
            } catch (e: AuthError.InsufficientScope) {
                _state.value = LoginState.Failed(
                    "Token 权限不足",
                    "请编辑该 token，至少勾选 repo 权限。",
                    retryable = false,
                )
            } catch (e: AuthError) {
                AppLog.w(TAG, "PAT 校验失败", e)
                _state.value = e.toFailedState()
            } catch (e: Exception) {
                AppLog.e(TAG, "PAT 校验异常", e)
                _state.value = LoginState.Failed("校验失败：${e.message}", null, true)
            }
        }
    }

    /** 手动触发网络自检，结果回填到当前失败态上，便于用户看到具体是哪个域名不通。*/
    fun diagnose() {
        val cur = _state.value
        viewModelScope.launch {
            val report = try {
                Connectivity.check()
            } catch (e: Exception) {
                null
            }
            val base = (cur as? LoginState.Failed) ?: LoginState.Failed(
                message = "网络自检", hint = null, retryable = true
            )
            _state.value = base.copy(diag = report)
        }
    }

    fun cancel() {
        pollJob?.cancel()
        pollJob = null
        _state.value = LoginState.Idle
    }

    fun reset() {
        _state.value = LoginState.Idle
    }

    private fun AuthError.toFailedState(): LoginState.Failed = when (this) {
        is AuthError.Config -> LoginState.Failed(
            message = message,
            hint = "可以改用下方的「使用 Token 登录」，不需要任何应用配置；" +
                "或由构建者填入 GITHUB_CLIENT_ID 启用授权登录。",
            retryable = false,
        )

        is AuthError.Network -> LoginState.Failed(
            message = message,
            hint = "授权登录需要访问 github.com（API 域名不能替代）。" +
                "如果开了代理请确认它在全局模式；" +
                "也可以直接用下方的「使用 Token 登录」，它只需要 api.github.com。",
            retryable = true,
        )

        AuthError.Denied -> LoginState.Failed(
            message = "你取消了授权",
            hint = null,
            retryable = true,
        )

        AuthError.Expired -> LoginState.Failed(
            message = "授权码已过期",
            hint = "请重新点击登录，会生成新的代码。",
            retryable = true,
        )

        is AuthError.BadCredentials -> LoginState.Failed(
            message = message,
            hint = "Token 可能已被撤销，需要重新授权。",
            retryable = true,
        )

        is AuthError.InsufficientScope -> LoginState.Failed(
            message = message,
            hint = "当前授权缺少 repo 权限，无法访问私有仓库。",
            retryable = true,
        )

        is AuthError.RateLimited -> LoginState.Failed(
            message = message,
            hint = "GitHub 限制了请求频率，请稍候再试。",
            retryable = true,
        )

        is AuthError.Other -> LoginState.Failed(
            message = message,
            hint = null,
            retryable = true,
        )
    }

    private companion object {
        const val TAG = "Login"
    }
}
