package com.gitmanager.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * 日志导出（规范 D.8）。
 *
 * 【必须】导出走系统分享（FileProvider + ACTION_SEND），
 * 不许把路径硬塞给用户让用户自己找 —— 用户根本不知道怎么去
 * `/data/data/.../files` 里翻，那条路径对普通用户等于不存在。
 *
 * 为什么要落成文件而不是直接分享文本：崩溃报告可能几十 KB，
 * 微信/邮件对超长文本会截断，文件不会。
 */
object LogExporter {

    /** 导出文件的子目录（会被下面清理，别放别的东西）。*/
    private const val EXPORT_DIR = "export"

    /**
     * 构造一个 ACTION_SEND 的分享 Intent。
     *
     * @return Intent；失败返回 null（调用方据此提示"导出失败"，
     *   而不是抛异常把页面带崩 —— 规范 §7.6 不许吞异常，
     *   但这里已有明确的用户可见反馈路径）
     */
    fun buildShareIntent(
        context: Context,
        fileName: String,
        content: String,
        subject: String,
    ): Intent? = runCatching {
        val dir = File(context.cacheDir, EXPORT_DIR)
        if (!dir.exists()) dir.mkdirs()

        // 每次导出前清掉旧的导出文件：cacheDir 有容量上限，
        // 攒多了会被系统清理，也可能让用户分享到上一次的内容
        runCatching { dir.listFiles()?.forEach { it.delete() } }

        val file = File(dir, fileName)
        file.writeText(content)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )

        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, subject)
            // 没有这个 flag，接收方 App 读不到 uri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }.getOrNull()

    /** 设备信息，附在导出内容头部，方便对方判断环境。*/
    fun deviceHeader(context: Context): String = buildString {
        appendLine("应用: ${context.packageName}")
        appendLine("系统: Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
        appendLine("机型: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
    }
}
