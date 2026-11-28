package com.gitmanager.data

import com.gitmanager.github.Redact
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 日志环形缓冲（纯逻辑，无 Android 依赖）。
 *
 * 与 AppLog 分开的原因：这里全是可单测的逻辑（上限、等级筛选、
 * 脱敏、订阅），AppLog 只负责接 android.util.Log 和 BuildConfig。
 * 混在一起就只能靠真机验证"日志会不会把 token 写出去"——那是不能靠人眼保证的事。
 *
 * 三条硬性约束：
 *
 * 1. **必须有上限**。日志持续写入，无上限就是必然的内存泄漏。
 *    超了丢最旧的：排查问题时最近的信息比最早的有用。
 *
 * 2. **写入必须脱敏**。日志会被用户复制、发到 issue 里，
 *    而 API 异常正文常含 token。这里统一过 Redact，不给调用方选择权：
 *    只要有一处能选择"不脱敏"，就一定会有人在调试时关掉然后忘掉。
 *
 * 3. **线程安全**。多协程写入 + 读时遍历。用 CopyOnWriteArrayList：
 *    写少读多，遍历不加锁（ArrayList 边读边写会抛 ConcurrentModificationException）。
 */
class LogBuffer(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxMessageChars: Int = DEFAULT_MAX_MESSAGE_CHARS,
) {

    private val buffer = CopyOnWriteArrayList<LogEntry>()
    private val listeners = CopyOnWriteArrayList<(LogEntry) -> Unit>()
    private var seqCounter = 0L

    /** 最小记录级别。低于它的日志直接丢弃（连脱敏都不做）。*/
    @Volatile
    var minLevel: LogLevel = LogLevel.Debug

    /**
     * 写入一条日志。
     *
     * @param error 有堆栈时传入，堆栈会进 [LogEntry.raw]（首行之外的部分）
     */
    fun log(
        level: LogLevel,
        tag: String,
        message: String,
        error: Throwable? = null,
    ): LogEntry? {
        // 先按级别过滤再脱敏：脱敏有正则开销，被丢掉的日志不该白算
        if (level.ordinal < minLevel.ordinal) return null

        // 脱敏在这里做，调用方无法绕过。
        // 堆栈也要脱敏 —— 异常消息里常带含 token 的 URL（规范 §1.1.1）
        val safeMessage = Redact.text(message).take(maxMessageChars)
        val safeStack = error?.let { e ->
            runCatching {
                val sw = java.io.StringWriter()
                java.io.PrintWriter(sw).use { e.printStackTrace(it) }
                Redact.text(sw.toString()).take(MAX_STACK_CHARS)
            }.getOrNull()
        }

        val entry = LogEntry(
            seq = nextSeq(),
            time = Instant.now(),
            level = level,
            tag = tag,
            // 线程名是排障关键：主线程卡顿 vs IO 异常靠它区分（规范 D.2）
            thread = Thread.currentThread().name,
            // message 保持"短摘要"语义：含异常类型但**不含堆栈**。
            // 堆栈只进 raw —— 内存缓冲要控体积，UI 收起态也不该被堆栈撑爆。
            message = if (error == null) safeMessage else summarizeError(safeMessage, error),
            raw = if (safeStack.isNullOrBlank()) safeMessage else "$safeMessage\n$safeStack",
        )

        buffer.add(entry)
        trim()
        listeners.forEach { runCatching { it(entry) } }
        return entry
    }

    /** 按级别筛选后的快照（新 → 旧，便于列表直接渲染）。*/
    fun snapshot(minLevel: LogLevel = LogLevel.Debug): List<LogEntry> =
        buffer.filter { it.level.ordinal >= minLevel.ordinal }.reversed()

    /**
     * 导出为纯文本（时间正序，读起来符合直觉）。
     *
     * 用 [LogFormat.render] 而不是拼接 message：导出必须带堆栈与线程名，
     * 否则对方拿到手的是一堆没有上下文的首行。
     */
    fun exportText(minLevel: LogLevel = LogLevel.Debug): String =
        snapshot(minLevel).reversed().joinToString("\n") { LogFormat.render(it) }

    fun clear() = buffer.clear()

    fun size(): Int = buffer.size

    /** 订阅新增日志。返回取消订阅的函数。*/
    fun observe(listener: (LogEntry) -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    private fun trim() {
        val overflow = buffer.size - maxEntries
        if (overflow > 0) {
            // 一次删掉超出的部分，避免每条都判断
            buffer.subList(0, overflow).clear()
        }
    }

    private fun nextSeq(): Long = synchronized(this) { seqCounter++ }

    /**
     * 把消息与异常的**类型/消息**合成一行摘要（不含堆栈）。
     *
     * 为什么 message 里要带异常类型：只看"保存失败"无法判断是网络、权限
     * 还是磁盘问题，带上类型才能一眼分类。但堆栈不能进 message ——
     * 它会把内存缓冲和卡片收起态都撑爆。
     */
    private fun summarizeError(message: String, error: Throwable): String {
        val type = error.javaClass.simpleName.ifBlank { "Throwable" }
        val detail = error.message?.takeIf { it.isNotBlank() }
        val tail = if (detail == null) type else "$type: $detail"
        return "$message（$tail）"
    }

    companion object {
        /** 5000 条约 1~2MB，足够覆盖一次完整操作流程。*/
        const val DEFAULT_MAX_ENTRIES = 5000

        /** 单条消息上限，防止把整个响应体塞进来。*/
        const val DEFAULT_MAX_MESSAGE_CHARS = 4000

        /** 单条堆栈上限。崩溃堆栈通常几 KB，留足够余量但不无限。*/
        const val MAX_STACK_CHARS = 32_000
    }
}
