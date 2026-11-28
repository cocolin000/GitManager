package com.gitmanager

import android.app.Application
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder
import com.gitmanager.data.AppLog
import com.gitmanager.data.CrashHandler
import com.gitmanager.data.LogFileStore
import com.gitmanager.data.LogSink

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
