package com.gitmanager.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.gitmanager.GitManagerApp
import com.gitmanager.MainActivity

/**
 * MCP 服务的前台服务 —— **只用于保活**，不承载业务逻辑。
 *
 * # 为什么需要它
 *
 * MCP 服务跑在 App 进程内（一个 ServerSocket 线程）。App 退到后台后，
 * 系统会把这个进程当「缓存进程」回收掉 —— 服务就断了，而用户看不到
 * 任何提示（他只看到 MCP 客户端连不上了）。
 *
 * 前台服务把进程提到「前台级」优先级，系统不会随便回收。
 *
 * # Android 14 的硬性要求
 *
 * 1. `foregroundServiceType` 必须在 manifest 里声明（这里是 `specialUse`）
 * 2. 对应的 `FOREGROUND_SERVICE_SPECIAL_USE` 权限也要声明
 * 缺一样就会在 `startForeground` 时抛异常。
 *
 * # 通知权限
 *
 * Android 13+ 没给 `POST_NOTIFICATIONS` 的话通知不显示，但**前台服务本身
 * 仍然在运行**（只是用户看不到那条常驻通知）。界面里会提示用户去授权。
 */
class McpService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 通知上的「停止」按钮
        if (intent?.action == ACTION_STOP) {
            (application as? GitManagerApp)?.mcpHost?.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat()

        // 进程被系统重建（START_STICKY）时，HTTP 服务也得跟着起来 ——
        // 否则会出现"通知挂着但端口没监听"的假运行状态
        (application as? GitManagerApp)?.mcpHost?.ensureRunningIfEnabled()

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            // targetSdk 34 起必须带类型，否则抛 ForegroundServiceTypeNotAllowedException
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "MCP 服务",
            // LOW：不出声、不弹窗，只在通知栏常驻
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "MCP 本地服务运行时的常驻通知"
            setShowBadge(false)
        }
        mgr.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val settings = com.gitmanager.data.SettingsStore(applicationContext)
        val port = settings.mcpPort

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, McpService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("MCP 服务运行中")
            .setContentText("127.0.0.1:$port/mcp")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "停止", stop)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "mcp_server"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.gitmanager.mcp.STOP"

        fun start(context: Context) {
            val intent = Intent(context, McpService::class.java)
            // Android 8+ 只能通过 startForegroundService 启动前台服务
            runCatching { context.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, McpService::class.java)) }
        }
    }
}
