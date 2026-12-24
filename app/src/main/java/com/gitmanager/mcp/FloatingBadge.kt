package com.gitmanager.mcp

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.gitmanager.data.AppLog

/**
 * 悬浮窗保活：一个只显示「GM」两个字母的小窗。
 *
 * # 为什么悬浮窗也算保活
 *
 * 前台服务能挡住「按重要性回收」，但部分 ROM（尤其国内厂商）仍然会
 * 清掉"没有可见界面"的进程。有一个**可见的窗口**的进程属于
 * 「可感知进程（perceptible）」，被清的概率明显更低。
 *
 * 用户的要求就是只显示「GM」两个字 —— 不显示状态、不带按钮。
 *
 * # 需要权限
 *
 * 需要 `SYSTEM_ALERT_WINDOW`（悬浮窗/显示在其他应用上层）。
 * 没授权时 [show] 直接返回 false，不发任何异常 —— 界面上会提示用户去「权限获取」里开。
 */
object FloatingBadge {

    private const val TAG = "FloatingBadge"

    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null

    /** 是否有悬浮窗权限。*/
    fun canShow(context: Context): Boolean = Settings.canDrawOverlays(context)

    /**
     * 显示小窗。
     *
     * @return 是否已显示（无权限 / 已有窗口失败时返回 false）
     */
    fun show(context: Context): Boolean {
        val app = context.applicationContext
        if (!canShow(app)) return false

        var ok = false
        onMain {
            if (view != null) {
                ok = true
                return@onMain
            }
            try {
                val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val tv = TextView(app).apply {
                    text = "GM"
                    setTextColor(Color.WHITE)
                    textSize = 11f
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(14, 6, 14, 6)
                    // 半透明，避免挡住内容
                    setBackgroundColor(Color.parseColor("#B3000000"))
                }

                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    // minSdk 26，TYPE_APPLICATION_OVERLAY 在 26+ 才有，
                    // 所以不需要处理老的 TYPE_PHONE
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = 0
                    y = 420
                }

                // 可拖动：小窗不能动的话会挡住内容，用户没有别的办法挪开它
                tv.setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = ev.rawX
                            downY = ev.rawY
                            startX = lp.x
                            startY = lp.y
                            true
                        }

                        MotionEvent.ACTION_MOVE -> {
                            lp.x = startX + (ev.rawX - downX).toInt()
                            lp.y = startY + (ev.rawY - downY).toInt()
                            runCatching { wm.updateViewLayout(v, lp) }
                            true
                        }

                        else -> true
                    }
                }

                wm.addView(tv, lp)
                view = tv
                params = lp
                ok = true
                AppLog.i(TAG, "悬浮窗已显示")
            } catch (e: Exception) {
                // 权限在检查与添加之间被撤销、或 ROM 限制添加悬浮窗
                AppLog.w(TAG, "悬浮窗添加失败", e)
                ok = false
            }
        }
        return ok
    }

    /** 关闭小窗。没有显示时是安全的空操作。*/
    fun hide(context: Context) {
        val app = context.applicationContext
        onMain {
            val v = view ?: return@onMain
            view = null
            params = null
            runCatching {
                val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                wm.removeView(v)
                AppLog.i(TAG, "悬浮窗已关闭")
            }.onFailure { AppLog.w(TAG, "悬浮窗移除失败", it) }
        }
    }

    /** 当前是否显示着。*/
    fun isShowing(): Boolean = view != null

    // ---- 拖动用的中间变量（只在主线程读写）----
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            Handler(Looper.getMainLooper()).post(block)
        }
    }
}
