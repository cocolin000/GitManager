package com.gitmanager.data

import com.gitmanager.github.AuthRetryInterceptor
import com.gitmanager.github.DefaultClientId
import com.gitmanager.github.DeviceFlowClient
import com.gitmanager.github.GithubConfig
import com.gitmanager.github.SharedHttpClient
import com.gitmanager.github.TokenRefresher

/**
 * 令牌自动续期的装配点。
 *
 * # 为什么必须全局单例
 *
 * 1. **并发去重的锁在 [TokenRefresher] 实例上。** 若每个 ViewModel 各建
 *    一个，冷启动时多个页面同时 401 就会各刷各的 —— 第一个把
 *    refresh_token 换掉了，其余的拿着已作废的值去刷，拿到
 *    `bad_refresh_token`，把一次本可成功的续期变成强制重登。
 *
 * 2. 令牌只有一份（存在 [TokenStore]）。谁刷、刷完写到哪，必须是
 *    同一套逻辑，否则会出现"A 刷新了但 B 还拿旧令牌"。
 *
 * # 为什么 7 处 ViewModel 不用改
 *
 * 各 API 类的 `httpClient` 默认值已改为 [SharedHttpClient.get]。
 * 这里注册一次，所有用默认值构造的客户端就自动具备续期能力，
 * 调用点不需要知道刷新机制的存在。
 */
object AuthHttp {

    @Volatile
    private var installedOnce = false

    /**
     * App 启动时调用一次（Application.onCreate）。
     *
     * 必须在任何 API 请求之前完成，否则最先发出的那几个请求会走
     * 没有 Interceptor 的客户端 —— 表现为"启动时刷新不出来"。
     */
    fun install(tokenStore: TokenStore, clientId: String) {
        // 幂等：Activity 重建、多进程初始化都可能重复调用。
        // 重复注册会换掉 TokenRefresher 实例，把互斥锁也换掉，
        // 并发去重就失效了，所以必须防重
        if (installedOnce) return
        synchronized(this) {
            if (installedOnce) return
            installedOnce = true
        }

        DefaultClientId.install(clientId)

        // 刷新请求必须用**不带** Interceptor 的客户端：
        // 否则刷新本身返回 401 时会被 Interceptor 再次拦截，
        // 形成递归刷新 —— 递归几层就栈溢出，且每次都在打认证接口
        val plain = DeviceFlowClient.defaultClient()

        val refresher = TokenRefresher(
            config = GithubConfig(clientId = clientId),
            httpClient = plain,
        )

        val interceptor = AuthRetryInterceptor(
            refresher = refresher,
            readCredentials = {
                TokenRefresher.Credentials(
                    accessToken = tokenStore.token(),
                    refreshToken = tokenStore.refreshToken(),
                    expiresAt = tokenStore.tokenExpiresAt(),
                )
            },
            saveCredentials = { renewed ->
                val login = tokenStore.currentLogin() ?: tokenStore.userName()
                if (login == null) {
                    // 还没走完登录流程（saveUser 未执行），账号槽位未建立，
                    // 此时写入会丢
                    false
                } else {
                    tokenStore.saveRefreshedTokens(
                        expectedLogin = login,
                        accessToken = renewed.accessToken,
                        refreshToken = renewed.refreshToken,
                        expiresAt = renewed.expiresAt,
                    )
                }
            },
            log = { AppLog.i(TAG, it) },
        )

        SharedHttpClient.install(plain.newBuilder().addInterceptor(interceptor).build())
        AppLog.i(TAG, "已启用令牌自动续期")
    }

    private const val TAG = "AuthRefresh"
}
