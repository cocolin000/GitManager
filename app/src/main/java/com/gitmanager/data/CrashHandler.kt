package com.gitmanager.data

import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 全局未捕获异常处理器（规范 D.4 / D.5）。
 *
 * 规范点名过的两类真实事故，本类都刻意规避：
 *
 * **事故一：崩溃处理器不止一个。** 日志模块和崩溃模块各注册一个，
 * 后注册的覆盖前一个，表现成「某些崩溃没有任何记录」。本类通过
 * [install] 的幂等保护 + 项目里只在这一处调用 setDefault 来保证唯一。
 *
 * **事故二：处理器写完日志就自己 exit。** 那样会绕过系统默认处理器
 * （它负责杀进程与上报，部分 ROM 依赖它做后续处理），而且如果链上
 * 还有别的处理器，它们永远不会执行。本类**必须**把事件交回原处理器。
 *
 * 三条铁律：
 * 1. 自身绝不许抛异常 —— 运行在进程临死前，二次异常会盖掉原始堆栈
 * 2. 必须交回系统默认处理器，不自己 exit
 * 3. 崩溃日志走**同步**写并 flush（规范 D.4），否则进程被杀时日志一起没
 */
class CrashHandler(
    private val fileStore: LogFileStore,
    /** 供报告头部记录，便于区分不同版本/设备的崩溃。*/
    private val deviceInfo: () -> String = { "" },
) {

    @Volatile
    private var installed = false

    /** 原处理器。必须保留并在最后调用。*/
    private var previous: Thread.UncaughtExceptionHandler? = null

    /**
     * 安装为全局处理器。
     *
     * 幂等：重复调用不会链式包装。链式包装的后果是同一次崩溃被记多次，
     * 且上一个 handler 指向自己形成自引用 —— 一旦 previous 那条链路上
     * 有谁 exit，日志就再也写不出来了。
     */
    fun install() {
        if (installed) return
        installed = true

        previous = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // 1. 同步落盘崩溃报告（内部已兜异常）
            runCatching { recordCrash(thread, error) }

            // 2. 同步写一条运行日志，让运行日志页也能看到"进程死于崩溃"
            runCatching {
                AppLog.e(TAG, "未捕获异常，进程即将退出（线程 ${thread.name}）", error)
                LogSink.flushSync()
            }

            // 3. 交回系统默认处理器（不自己 exit）
            runCatching { previous?.uncaughtException(thread, error) }
                .onFailure {
                    // 原处理器缺失或本身出错，兜底杀进程避免卡在异常状态
                    runCatching {
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                }
        }
    }

    /**
     * 生成崩溃报告的完整文本。
     *
     * 抽成 public 是为了能被直接测试 —— 崩溃处理器本身没法在单元测试里
     * 完整跑一遍（跑完进程就没了）。
     */
    fun buildReport(
        threadName: String,
        error: Throwable,
        now: Instant = Instant.now(),
    ): String = buildString {
        appendLine("===== 崩溃报告 =====")
        appendLine("时间: ${TIME_FMT.format(now.atZone(ZoneId.systemDefault()))}")
        appendLine("线程: $threadName")
        val info = deviceInfo()
        if (info.isNotBlank()) appendLine(info.trim())
        appendLine()

        appendLine("===== 异常 =====")
        // 完整堆栈：定位问题唯一的依据，这里必须留全
        val sw = StringWriter()
        PrintWriter(sw).use { error.printStackTrace(it) }
        appendLine(sw.toString().trimEnd())
    }

    private fun recordCrash(thread: Thread, error: Throwable) {
        val report = buildReport(threadName = thread.name, error = error)

        // 同步写 + flush（规范 D.4）。走 LogSink 的内部实现而不是异步队列，
        // 因为队列里的东西会随进程一起消失。
        val file = fileStore.writeCrashSync(report)
        LogSink.flushSync()

        runCatching {
            android.util.Log.e(TAG, "崩溃已记录到 ${file?.name ?: "（写入失败）"}", error)
        }
    }

    private companion object {
        const val TAG = "Crash"
        val TIME_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    }
}
