package com.gitmanager.data

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 日志落盘（规范 D.1.2 / D.6）。
 *
 * 两类日志分开放，因为**取用方式不同**：
 *
 * | 类型 | 位置 | 理由 |
 * |---|---|---|
 * | 崩溃日志 | `getExternalFilesDir(null)/logs/` | 用户能用文件管理器直接取走，用于反馈闪退 |
 * | 运行日志 | `filesDir/logs/` | 内部私有目录，通过 App 内页面查看与导出 |
 *
 * 两者都是本 App 私有（外部私有目录卸载时同样被清理），
 * 区别只在于「用户能不能手动拿到」—— 这正是崩溃日志需要的。
 *
 * 按日期分文件（`前缀-yyyy-MM-dd.log`）：单文件无限增长会拖慢读取，
 * 也不利于按时间定位。但**读取必须跨文件回溯**，否则零点后
 * 打开日志页，昨晚的崩溃会凭空消失。
 */
class LogFileStore(
    private val context: Context,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {

    private val dateFmt: DateTimeFormatter = DateTimeFormatter.ofPattern(LogFormat.FILE_DATE_PATTERN)


    /** 崩溃日志目录：外部私有目录，带内部目录兜底。*/
    val crashDir: File
        get() = resolveDir(CRASH_DIR)

    /** 运行日志目录：内部私有目录。*/
    val runtimeDir: File
        get() = resolveDir(RUNTIME_DIR)

    /**
     * 取目录，必要时创建。
     *
     * `getExternalFilesDir` 可能返回 null（无外部存储的设备），
     * 直接用会 NPE —— 这是规范里点名的坑。
     */
    private fun resolveDir(name: String): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        // 崩溃日志优先外部；运行日志固定内部
        val root = if (name == CRASH_DIR) base else context.filesDir
        val dir = File(root, "logs/$name")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    // ==================== 崩溃日志 ====================

    /**
     * 同步写入一次崩溃（规范 D.4：崩溃路径必须同步写）。
     *
     * 为什么不能异步：进程紧接着被系统杀掉，队列里没执行的日志一起消失，
     * 而这些恰恰是最需要的那几条。写完显式 flush + fd.sync，确保真正落盘。
     *
     * @return 写入的文件；失败返回 null（写日志失败绝不能二次抛出）
     */
    fun writeCrashSync(report: String, now: Instant = Instant.now()): File? =
        writeSync(File(crashDir, crashFileName(now)), report)

    /**
     * 同步写入文件（带 flush + fsync）。
     *
     * 先写临时文件再原子改名：崩溃时刻进程可能被随时杀掉，
     * 直接写目标文件会留下半截内容，下次读出来是残的。
     */
    fun writeSync(target: File, text: String): File? = runCatching {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            // fd.sync：绕过 OS 页缓存，确保掉电/被杀也已落盘
            runCatching { out.fd.sync() }
        }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            return null
        }
        target
    }.getOrNull()

    fun crashFiles(): List<File> = listLogs(crashDir)

    fun hasCrashes(): Boolean = crashFiles().isNotEmpty()

    fun readCrash(file: File): String? = runCatching { file.readText() }.getOrNull()

    fun deleteCrash(file: File) {
        runCatching { file.delete() }
    }

    fun clearCrashes() {
        runCatching { crashDir.listFiles()?.forEach { it.delete() } }
    }

    /**
     * 读取崩溃日志并解析为结构化条目（规范 D.7）。
     *
     * 跨文件回溯：把所有崩溃文件按新旧合并，不只看最新的一个。
     */
    fun crashEntries(): List<LogEntry> {
        val files = crashFiles().sortedByDescending { it.name }
        return files.mapNotNull { f ->
            val text = readCrash(f) ?: return@mapNotNull null
            parseCrashReport(f, text)
        }
    }

    /**
     * 把一份崩溃报告文件解析成**一条**日志条目。
     *
     * 关键：绝不能走 [LogFormat.parse]。那个解析器认的是运行日志的首行格式
     * （`HH:mm:ss.SSS [LEVEL] [tag] [thread] ...`），而崩溃报告是整份自由文本，
     * 头部和堆栈都不匹配首行正则 —— 会被当成"文件开头的孤儿续行"整段丢弃，
     * 界面上一条崩溃都看不到。
     *
     * 曾经的真实事故：报告末尾附带了一段运行日志，那几行恰好匹配首行正则，
     * 于是崩溃页显示的是崩溃前那几条 INFO/WARN，真正的异常堆栈消失，
     * 表现为"崩溃日志里只有崩溃前日志"。现在报告不再附带运行日志，
     * 这里也改成整份文本单条构造，双重保证。
     */
    private fun parseCrashReport(file: File, text: String): LogEntry? =
        CrashReportFormat.parse(
            text = text,
            fallbackTime = runCatching { Instant.ofEpochMilli(file.lastModified()) }
                .getOrDefault(Instant.now()),
            zone = zone,
        )

    // ==================== 运行日志 ====================

    /** 追加一行运行日志到当天文件（同步，由调用方决定在哪个线程）。*/
    fun appendRuntimeSync(line: String, now: Instant = Instant.now()): Boolean = runCatching {
        val f = File(runtimeDir, runtimeFileName(now))
        java.io.FileOutputStream(f, true).use { out ->
            out.write((line + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }
        true
    }.getOrDefault(false)

    fun runtimeFiles(): List<File> = listLogs(runtimeDir)

    /**
     * 读取运行日志（跨文件回溯，规范 D.6）。
     *
     * @param limit 最多返回多少条（新的优先）。日志可能上万行，
     *   全量读进内存会卡死（规范 D.7）。
     */
    fun runtimeEntries(limit: Int = DEFAULT_LIMIT): List<LogEntry> {
        // 从新到旧逐文件累积，够数就停 —— 避免把几年的日志全读进来
        val out = mutableListOf<LogEntry>()
        for (f in runtimeFiles()) {
            val text = runCatching { f.readText() }.getOrNull() ?: continue
            val entries = LogFormat.parse(text)
            out.addAll(entries.asReversed())
            if (out.size >= limit) break
        }
        return out.take(limit)
    }

    fun clearRuntime() {
        runCatching { runtimeDir.listFiles()?.forEach { it.delete() } }
    }

    // ==================== 清理 ====================

    /**
     * 按保留天数清理（规范 D.6：必须设保留上限）。
     *
     * 移动端日志长期不清理会累积到数十 MB，用户会投诉占空间。
     * 从文件名解析日期，解析不了的直接删（多半是残破文件）。
     */
    fun prune(now: Instant = Instant.now()) {
        val cutoff = now.atZone(zone).toLocalDate().minusDays(RETENTION_DAYS.toLong())
        listOf(crashDir, runtimeDir).forEach { dir ->
            runCatching {
                dir.listFiles()?.forEach { f ->
                    val d = dateOf(f.name)
                    if (d == null || d.isBefore(cutoff)) f.delete()
                }
            }
        }
        // 崩溃日志另设条数上限：连续崩溃（启动即崩）会在一分钟内刷满
        runCatching {
            val crashes = crashFiles()
            if (crashes.size > MAX_CRASH_FILES) {
                crashes.drop(MAX_CRASH_FILES).forEach { it.delete() }
            }
        }
    }

    /** 从文件名里解析日期；`.tmp` 或非法名返回 null。*/
    private fun dateOf(fileName: String): LocalDate? = LogFileNames.dateOf(fileName)

    private fun listLogs(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && LogFileNames.isLogFile(f.name) }
            ?.sortedByDescending { it.name }
            ?: emptyList()

    private fun crashFileName(now: Instant): String = LogFileNames.crash(now, zone)

    private fun runtimeFileName(now: Instant): String = LogFileNames.runtime(now, zone)

    /**
     * 导出用：把某个目录下所有日志合成一份纯文本。
     *
     * 加文件头（`=== 文件名 ===`）便于对方定位是哪天的日志（规范 D.8）。
     */
    fun exportText(dir: File): String {
        val files = listLogs(dir).sortedBy { it.name }
        if (files.isEmpty()) return ""
        return files.joinToString("\n") { f ->
            val body = runCatching { f.readText() }.getOrDefault("")
            "=== ${f.name} ===\n$body"
        }
    }

    fun dirExists(dir: File): Boolean = dir.exists()

    companion object {
        private const val CRASH_DIR = "crash"
        private const val RUNTIME_DIR = "runtime"

        /** 保留天数（规范 D.6 建议 7 天）。*/
        const val RETENTION_DAYS = 7

        /** 崩溃文件条数上限，防连续崩溃刷满。*/
        const val MAX_CRASH_FILES = 20

        /** 默认读取条数上限。*/
        const val DEFAULT_LIMIT = 300
    }
}
