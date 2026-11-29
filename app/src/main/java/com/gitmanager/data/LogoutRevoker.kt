package com.gitmanager.data

import com.gitmanager.github.CredentialRevokeApi

/**
 * 登出/移除账号时，顺带吊销服务端 token。
 *
 * # 为什么需要它
 *
 * 在本类引入之前，`logout()` 和 `removeAccount()` 只清本机记录，
 * **GitHub 侧的 token 依然有效**。共享设备上这是个实打实的风险：
 * 用户以为退出了，凭据还能用。
 *
 * # 多账号互不影响的保证
 *
 * 吊销用的是**该账号自己的 token**（[TokenStore.tokenOf]），不是当前账号的。
 * 移除 A 账号时绝不能拿 B 的 token 去吊销 —— 那会把 B 踢下线。
 *
 * # 失败策略：尽力而为，绝不阻断本地登出
 *
 * 用户点了"退出"，就必须退出。吊销是附加动作：
 * - 网络不通 → 本地照常清，只记日志
 * - 服务端拒（422 限流等）→ 同上
 *
 * 反过来做的坏处很具体：断网时点退出没反应，用户会反复点，最终以为
 * "这 App 退不出去"，比 token 残留更糟。
 */
class LogoutRevoker(
    private val tokenStore: TokenStore,
    private val api: CredentialRevokeApi,
) {

    /** 吊销结果，供 UI 决定提示什么。*/
    sealed interface Outcome {
        /** 没有可吊销的 token（账号不存在 / token 为空）。*/
        data object NothingToRevoke : Outcome

        /** 服务端已受理（202）。注意：无效 token 也是这个结果。*/
        data object Revoked : Outcome

        /** 没走通，但登录已经清掉了。*/
        data class Failed(val reason: String) : Outcome
    }

    /**
     * 先取出 token 再吊销。
     *
     * 注意它返回的 token 需要调用方**自己保管到吊销完成**：
     * 因为本地账号记录可能在这期间就被删掉了，那时再调 [TokenStore.tokenOf]
     * 只会拿到 null。
     *
     * 这是刻意的设计：让"取 token"和"删记录"的先后顺序由调用方掌握，
     * 而不是把两件事塞进一个方法里 —— 那样没法做到"立刻退出登录、
     * 后台慢慢吊销"，而后者才是用户期望的体感。
     */
    fun takeToken(login: String): String? = tokenStore.tokenOf(login)?.takeIf { it.isNotBlank() }

    /**
     * 吊销指定账号的 token（账号记录必须还在）。
     *
     * 若调用方已经先删了本地记录，请改用 [revokeToken]。
     */
    suspend fun revokeFor(login: String): Outcome {
        val token = takeToken(login) ?: return Outcome.NothingToRevoke
        return revokeToken(token, login)
    }

    /**
     * 直接吊销一个已知的 token。
     *
     * 本地账号已删除时用这个 —— 只要手里还留着 token 字符串就能吊销。
     *
     * @param token 要吊销的 token 原文
     * @param label 仅用于日志的账号名
     */
    suspend fun revokeToken(token: String, label: String): Outcome {
        if (token.isBlank()) return Outcome.NothingToRevoke

        return when (val r = api.revoke(token)) {
            is CredentialRevokeApi.Result.Accepted -> Outcome.Revoked
            is CredentialRevokeApi.Result.Rejected -> {
                AppLog.w(TAG, "吊销 token 被拒（$label）：${r.code} ${r.message}")
                Outcome.Failed(r.message)
            }
            is CredentialRevokeApi.Result.Unreachable -> {
                AppLog.w(TAG, "吊销 token 失败（$label）：${r.message}")
                Outcome.Failed(r.message)
            }
        }
    }

    private companion object {
        const val TAG = "LogoutRevoker"
    }
}
