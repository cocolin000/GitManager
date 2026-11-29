package com.gitmanager.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.gitmanager.data.AppLog

/**
 * 打开网页链接。
 *
 * # 为什么不用 LocalUriHandler / 裸 ACTION_VIEW
 *
 * `LocalUriHandler.openUri()` 内部只是一个 `Intent(ACTION_VIEW, uri)`，
 * 完全交给系统决定"谁能处理"。结果是它会列出**所有**注册了 http(s)
 * scheme 的应用 —— 不只是浏览器。
 *
 * 实际踩到的例子：某台设备上弹出的选择器是
 * 「UC浏览器 / UC浏览器 / 优酷视频」。优酷视频出现在这里并不是用户装错，
 * 而是这类 App 会声明自己可以处理 http 链接以便把流量导进自家 App。
 * 用户在这种选择器里很容易点错。
 *
 * # 策略：优先精确定位浏览器，选不到才退回系统默认行为
 *
 * 1. 用 `ACTION_MAIN + CATEGORY_APP_BROWSER` 查询系统认定的浏览器。
 *    这是 Android 官方给出的"这是一个浏览器"的标记，比按包名猜可靠。
 * 2. 拿到就以 `setPackage()` 精确启动，不弹选择器。
 * 3. 一个都查不到（罕见：被定制 ROM 剥离、或用户禁用了所有浏览器）
 *    才退回通用 intent，此时仍弹选择器 —— 有选择器总比点了没反应好。
 *
 * @return 是否成功打开
 */
object WebLauncher {

    private const val TAG = "WebLauncher"

    /** 已知的主流浏览器包名，用于在 CATEGORY_APP_BROWSER 查不到时兜底。*/
    internal val KNOWN_BROWSERS = listOf(
        "com.android.chrome",
        "com.chrome.beta",
        "org.mozilla.firefox",
        "com.microsoft.emmx",
        "com.brave.browser",
        "com.sec.android.app.sbrowser",
        "com.UCMobile",
        "com.uc.browser",
        "com.tencent.mtt",
        "com.quark.browser",
        "com.vivo.browser",
        "com.heytap.browser",
        "com.miui.browser",
        "com.huawei.browser",
        "com.android.browser",
    )

    /**
     * 打开链接。
     *
     * @param context 任意 Context（内部用 applicationContext 防泄漏）
     * @param url 必须是 http/https；其他 scheme 直接走通用 intent
     *   （比如 `mailto:`、`tg://` 之类，浏览器处理不了）
     */
    fun open(context: Context, url: String): Boolean {
        val app = context.applicationContext
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false

        // 非 http(s) 不强行交给浏览器：mailto / market 等有各自的处理者
        val isWeb = isWebUrl(url)

        if (isWeb) {
            val browser = findBrowser(app)
            if (browser != null) {
                val ok = start(app, Intent(Intent.ACTION_VIEW, uri).setPackage(browser))
                if (ok) return true
                AppLog.w(TAG, "指定浏览器 $browser 启动失败，退回系统选择")
            } else {
                AppLog.i(TAG, "未找到可识别的浏览器，退回系统选择器")
            }
        }

        // 兜底：通用 intent。
        // 加 CATEGORY_BROWSABLE 是必要的 —— 少了它，系统会把
        // 一些只是"接受了 http scheme"的非浏览器应用也列进来
        return start(
            app,
            Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE),
        )
    }

    /**
     * 找出一个可用的浏览器包名。
     *
     * 顺序：系统认定的浏览器 → 已知包名里装了的那个。
     */
    /**
     * 判断一个 URL 是否应该交给浏览器。
     *
     * 抽成独立函数是为了可测：非 http(s) 的 scheme（mailto、market、tg 等）
     * 有各自的处理者，硬塞给浏览器会失败。
     */
    internal fun isWebUrl(url: String): Boolean {
        // 纯字符串判断，不碰 Uri.parse：后者是 Android API，
        // 在 JVM 单测里会抛 Stub!，逻辑就没法验证了
        val lower = url.trim().lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private fun findBrowser(context: Context): String? {
        val pm = context.packageManager

        // 1) 官方标记：声明了 CATEGORY_APP_BROWSER 的应用
        //    API 15+ 可用，但个别 ROM 会忽略这个 category，所以还要兜底
        val browserIntent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_APP_BROWSER)
        val fromSystem = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    browserIntent,
                    android.content.pm.PackageManager.ResolveInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(browserIntent, 0)
            }
        }.getOrDefault(emptyList())

        fromSystem.firstOrNull()?.activityInfo?.packageName?.let { return it }

        // 2) 已知包名兜底
        return KNOWN_BROWSERS.firstOrNull { pkg ->
            runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
        }
    }

    private fun start(context: Context, intent: Intent): Boolean {
        return try {
            // 从非 Activity 上下文启动必须带 NEW_TASK
            if (context !is android.app.Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            AppLog.w(TAG, "没有应用能打开这个链接：${e.message}")
            false
        } catch (e: SecurityException) {
            AppLog.w(TAG, "打开链接被系统拒绝：${e.message}")
            false
        } catch (e: Exception) {
            AppLog.w(TAG, "打开链接失败：${e.message}")
            false
        }
    }
}
