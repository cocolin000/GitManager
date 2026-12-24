package com.gitmanager.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/**
 * App 需要但必须用户手动授予的三种权限的**判断**。
 *
 * 为什么集中在一个对象里：这三个判断在「权限获取」页、MCP 页的提示条
 * 都要用。分散在各页面写，很容易出现某一处的 Android 版本分支写错
 * （比如忘了 Android 13 才需要运行时申请通知权限）。
 *
 * 每个方法都只读状态，不负责申请 —— 申请要跳系统页，是界面层的事。
 */
object AppPermissions {

    /** 「所有文件访问」/ 存储权限。本地仓库（JGit 需要真实路径）依赖它。*/
    fun hasStorage(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    /**
     * 通知是否可用。
     *
     * 用 NotificationManagerCompat.areNotificationsEnabled() 而不是只看
     * POST_NOTIFICATIONS：
     *  - Android 13 以下没有这个运行时权限，用户也可能在系统设置里关掉通知
     *  - 这个方法同时覆盖"权限没给"和"用户在设置里关了通知"两种情况
     */
    fun hasNotification(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** 悬浮窗（显示在其他应用上层）权限。*/
    fun hasOverlay(context: Context): Boolean = Settings.canDrawOverlays(context)
}
