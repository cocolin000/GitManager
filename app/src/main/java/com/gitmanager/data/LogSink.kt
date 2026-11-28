package com.gitmanager.data

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 运行日志落盘队列（规范 D.4）。
 *
 * 双路径设计，这是规范里强调的点：
 *
 * - **普通日志走异步**：写盘是 IO，不能卡主线程。日志量大时
 *   每条都同步写会让界面卡顿。
 * - **崩溃时必须能同步 flush**：进程临死前异步队列里的内容
 *   会一起消失，而那些恰恰是最需要的那几条。
 *
 * 队列必须**有界**：日志产生速度可能远高于落盘速度（比如网络重试
 * 疯狂报错）。无界队列在极端情况下会撑爆内存 —— 用"丢最旧的"策略，
 * 丢弃时记一个计数，避免"日志丢了我却不知道"。
 */
object LogSink {

    private const val MAX_QUEUE = 2000

    /** 崩溃时最多等 800ms 排空。再久就是"卡死"而不是"记录日志"了。*/
    private const val MAX_FLUSH_MS = 800L

    private val queue = LinkedBlockingQueue<String>(MAX_QUEUE)

    private val started = AtomicBoolean(false)

    private var worker: Thread? = null

    /** 因队列满被丢弃的条数。用于在日志页提示"有丢弃"。*/
    @Volatile
    var droppedCount: Long = 0
        private set

    private var store: LogFileStore? = null

    @Volatile
    private var enabled = false

    /**
     * 初始化并启动后台写线程。
     *
     * 必须在 Application.onCreate 里调用（规范 D.1：日志门面单例，
     * 且在 Application 初始化）。未初始化时 [enqueue] 静默跳过 ——
     * 这一处允许静默，因为此时 App 还没进入可观测阶段。
     */
    fun start(fileStore: LogFileStore) {
        if (!started.compareAndSet(false, true)) return
        store = fileStore
        enabled = true

        worker = Thread({
            while (true) {
                try {
                    val line = queue.poll(1, TimeUnit.SECONDS)
                    if (line != null) {
                        fileStore.appendRuntimeSync(line)
                    }
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (e: Exception) {
                    // 写盘失败不能让线程死掉，否则后续日志全部丢失。
                    // 这里无法调用 AppLog（会递归入队），只能打系统日志。
                    runCatching { android.util.Log.w("LogSink", "写入运行日志失败", e) }
                }
            }
        }, "log-sink").apply {
            isDaemon = true
            start()
        }
    }

    /** 投递一行运行日志（异步）。队列满则丢最旧的。*/
    fun enqueue(line: String) {
        if (!enabled) return
        if (!queue.offer(line)) {
            // 队列满：丢一条最旧的腾位置，并记数
            queue.poll()
            droppedCount++
            queue.offer(line)
        }
    }

    /**
     * 同步把队列排空（规范 D.4）。
     *
     * 供崩溃处理器调用：进程即将死亡，必须把队列里剩下的日志写完。
     * 有超时保护 —— 崩溃路径上不能无限等待，否则会表现为"卡死"。
     */
    fun flushSync() {
        val s = store ?: return
        val deadline = System.currentTimeMillis() + MAX_FLUSH_MS
        while (System.currentTimeMillis() < deadline) {
            val line = queue.poll() ?: break
            runCatching { s.appendRuntimeSync(line) }
        }
    }

    /** 测试/退出时停止线程。*/
    fun shutdown() {
        enabled = false
        flushSync()
        worker?.interrupt()
        worker = null
        started.set(false)
    }
}
