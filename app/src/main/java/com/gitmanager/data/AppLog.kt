package com.gitmanager.data

/**
 * 全局日志门面。
 *
 * 只做两件平台相关的事：接 android.util.Log、读 BuildConfig.DEBUG。
 * 所有判断逻辑在 [LogBuffer] 里，可以纯 JVM 单测。
 *
 * 为什么需要应用内日志而不是让用户看 logcat：
 *  - Android 11+ 第三方应用读不到系统日志
 *  - 用户反馈问题时没法连电脑，只能靠 App 自己把日志给他
 */
object AppLog {

    private val buffer = LogBuffer()

    init {
        // Release 包默认 Info：Debug 级日志量大，且常含仅供开发的细节
        buffer.minLevel = if (com.gitmanager.BuildConfig.DEBUG) LogLevel.Debug else LogLevel.Info
    }

    var minLevel: LogLevel
        get() = buffer.minLevel
        set(value) { buffer.minLevel = value }

    fun v(tag: String, message: String) = write(LogLevel.Verbose, tag, message)

    fun d(tag: String, message: String) = write(LogLevel.Debug, tag, message)

    fun i(tag: String, message: String) = write(LogLevel.Info, tag, message)

    fun w(tag: String, message: String, error: Throwable? = null) =
        write(LogLevel.Warn, tag, message, error)

    fun e(tag: String, message: String, error: Throwable? = null) =
        write(LogLevel.Error, tag, message, error)

    /** 崩溃级别：仅由崩溃处理器使用（规范 D.3）。*/
    fun crash(tag: String, message: String, error: Throwable? = null) =
        write(LogLevel.Crash, tag, message, error)

    fun snapshot(minLevel: LogLevel = LogLevel.Verbose): List<LogEntry> =
        buffer.snapshot(minLevel)

    fun exportText(minLevel: LogLevel = LogLevel.Verbose): String =
        buffer.exportText(minLevel)

    fun clear() = buffer.clear()

    fun size(): Int = buffer.size()

    fun observe(listener: (LogEntry) -> Unit): () -> Unit = buffer.observe(listener)

    /**
     * 写一条日志。
     *
     * 三个出口：内存缓冲（UI 用）、系统日志（adb 用）、落盘队列（持久化用）。
     * 落盘走 [LogSink] 的异步队列；崩溃处理器会显式 flushSync。
     */
    private fun write(level: LogLevel, tag: String, message: String, error: Throwable? = null) {
        val entry = buffer.log(level, tag, message, error)
        // 被级别过滤时 buffer 返回 null，此时也不落盘（保持一致）
        if (entry == null) {
            toSystemLog(level, tag, message)
            return
        }

        toSystemLog(level, tag, entry.message)

        // 只持久化 Info 及以上：Debug/Verbose 量大且价值低，
        // 写盘会让手机上积累大量无用文件
        if (level.ordinal >= LogLevel.Info.ordinal) {
            LogSink.enqueue(LogFormat.render(entry))
        }
    }

    /**
     * 写系统日志。
     *
     * 必须包 runCatching：android.util.Log 在纯 JVM 环境（单元测试）下
     * 是 not-mocked 的桩，调用即抛 RuntimeException。
     * 日志写不出去绝不能连累调用方 —— 尤其是 TokenStore 这类
     * 出错时要靠日志定位、但绝不能因为日志失败而二次失败的地方。
     */
    private fun toSystemLog(level: LogLevel, tag: String, message: String) {
        val priority = when (level) {
            LogLevel.Verbose -> android.util.Log.VERBOSE
            LogLevel.Debug -> android.util.Log.DEBUG
            LogLevel.Info -> android.util.Log.INFO
            LogLevel.Warn -> android.util.Log.WARN
            LogLevel.Error, LogLevel.Crash -> android.util.Log.ERROR
        }
        runCatching { android.util.Log.println(priority, tag, message) }
    }

}
