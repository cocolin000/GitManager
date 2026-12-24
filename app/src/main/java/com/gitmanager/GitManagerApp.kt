package com.gitmanager

import android.app.Application
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder
import com.gitmanager.data.AppLog
import com.gitmanager.data.AuthHttp
import com.gitmanager.data.TokenStore
import com.gitmanager.data.CrashHandler
import com.gitmanager.data.LogFileStore
import com.gitmanager.data.LogSink
import com.gitmanager.mcp.McpHost

/**
 * 全局 Application。
 *
 * 存在的唯一理由：注册 Coil 的 SVG 解码器。
 *
 * **必须是 Application，不能写在 Activity 上。** Coil 查找自定义
 * ImageLoader 的方式是「拿 applicationContext 判是否实现
 * ImageLoaderFactory」，Activity 实现了会被直接忽略，表现就是
 * SvgDecoder 根本没注册 —— shields.io 的徽章全部解码失败，
 * 界面上只剩 alt 文本（只有 "Platform"、没有 "Android"）。
 */
class GitManagerApp : Application(), ImageLoaderFactory {

    /** 日志文件读写入口。日志页靠它展示历史崩溃与运行日志。*/
    lateinit var logFiles: LogFileStore
        private set

    /**
     * 全局唯一的 TokenStore。
     *
     * 供令牌自动续期使用。它与 MainActivity 里那个实例读写同一份
     * EncryptedSharedPreferences，数据天然一致；这里只是避免重复
     * 构建 MasterKey（每次构建都要过一遍 Keystore，有耗时）。
     */
    lateinit var tokenStore: TokenStore
        private set

    /**
     * 应用内 MCP 服务的主机。
     *
     * 挂在 Application 而不是 Activity：Activity 会因旋转/配置变化重建，
     * 而 MCP 服务不该因为用户转了个屏就断掉。
     *
     * 这里只创建**不启动** —— Android 12+ 禁止后台启动前台服务，
     * 从 Application.onCreate 启动会被系统拒绝；实际拉起放在
     * MainActivity 进前台之后（见 ensureRunningIfEnabled 的调用点）。
     */
    lateinit var mcpHost: McpHost
        private set

    override fun onCreate() {
        super.onCreate()

        // 顺序很重要：文件层 → 落盘队列 → 崩溃处理器 → 才允许写日志。
        // 崩溃处理器必须在任何业务代码之前装好，否则初始化阶段的崩溃
        // 抓不到 —— 而"一启动就闪退"恰恰是最需要日志的情况。
        logFiles = LogFileStore(this)

        // 清理过期日志放到后台线程：启动路径上不许做目录扫描（规范 D.6）
        Thread({ runCatching { logFiles.prune() } }, "log-prune").apply {
            isDaemon = true
            start()
        }

        LogSink.start(logFiles)

        AppLog.i(TAG, "进程启动 ${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})")

        CrashHandler(
            fileStore = logFiles,
            deviceInfo = ::describeDevice,
        ).install()

        // 令牌自动续期必须在这里装配：OAuth App 开启了 expiring access
        // tokens，access_token 只有 8 小时寿命。不装这个的话用户每 8 小时
        // 被踢回登录页一次。
        //
        // 放在 CrashHandler 之后：万一装配过程出错，也能被崩溃处理器
        // 记录到日志文件里，而不是变成一个没人看得见的静默失败。
        runCatching {
            tokenStore = TokenStore(this)
            AuthHttp.install(
                tokenStore = tokenStore,
                clientId = BuildConfig.GITHUB_CLIENT_ID,
            )

            mcpHost = McpHost(
                appContext = this,
                settings = com.gitmanager.data.SettingsStore(this),
                tokenStore = tokenStore,
            )
        }.onFailure {
            AppLog.w(TAG, "令牌自动续期装配失败，将退化为不会自动续期", it)
        }
    }

    private fun describeDevice(): String = buildString {
        append("应用: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        append(" 包名: ${packageName}")
        append("\n系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        append("\n机型: ${Build.MANUFACTURER} ${Build.MODEL}")
        append("\nABI: ${Build.SUPPORTED_ABIS.joinToString()}")
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components {
                add(SvgDecoder.Factory())
            }
            .crossfade(true)
            .build()

    private companion object {
        const val TAG = "App"
    }
}
