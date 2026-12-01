package com.gitmanager.github

import okhttp3.OkHttpClient

/**
 * 全局默认 HTTP 客户端的注册点。
 *
 * # 解决的问题
 *
 * 各 API 类的构造参数原本写着 `httpClient = DeviceFlowClient.defaultClient()`。
 * App 层有 7 处构造这些客户端的地方，如果为了加"自动续期"而逐个改，
 * 漏掉一处就是那个接口在令牌过期后直接报"请重新登录"。
 *
 * core 模块不能反向依赖 app（也就拿不到 TokenStore），所以这里留一个
 * 注册点：App 启动时把带 [AuthRetryInterceptor] 的客户端注册进来，
 * 之后所有用默认值构造的 API 客户端自动具备续期能力。
 *
 * # 为什么默认值必须懒取
 *
 * 如果写成 `private val httpClient = SharedHttpClient.get()` 这样的
 * 构造默认参数，取值发生在**构造那一刻**。App 的注册时机是
 * `Application.onCreate()`，而某些组件可能在更早就被构造出来
 * （测试、或将来引入的 ContentProvider）。懒取可以保证"注册之后
 * 构造的实例一定能用上"，而不是依赖初始化顺序这种脆弱的东西。
 */
object SharedHttpClient {

    @Volatile
    private var installed: OkHttpClient? = null

    /**
     * 注册全局客户端。传 null 可清除（仅供测试）。
     *
     * @return 是否注册成功（传入非 null 即为成功）
     */
    fun install(client: OkHttpClient?): Boolean {
        installed = client
        return client != null
    }

    /** 取全局客户端；未注册时退回普通客户端，保证永不崩溃。*/
    fun get(): OkHttpClient = installed ?: DeviceFlowClient.defaultClient()

    /** 仅测试用：是否已注册。*/
    internal fun isInstalled(): Boolean = installed != null
}
