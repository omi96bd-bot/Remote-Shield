package com.ab.remoteshield

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager

/**
 * Touch protection: a fully transparent overlay that swallows every real finger touch
 * and drops screen brightness to minimum. Because it is transparent, screen capture
 * still shows the real screen in the browser.
 * Emergency exit on the phone: tap 5 times (within 4s) in the top-left corner.
 */
class TouchShield(private val ctx: Context) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private val taps = ArrayList<Long>()
    @Volatile var active = false
        private set

    fun enable() {
        if (view != null || !Settings.canDrawOverlays(ctx)) return
        val v = View(ctx)
        v.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN && e.rawX < 220 && e.rawY < 220) {
                val now = SystemClock.uptimeMillis()
                taps.add(now)
                taps.removeAll { now - it > 4000 }
                if (taps.size >= 5) { taps.clear(); main.post { disable() } }
            }
            true
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        )
        lp.screenBrightness = 0.01f
        lp.alpha = 0.8f
        wm.addView(v, lp)
        view = v
        active = true
    }

    fun disable() {
        view?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        view = null
        active = false
    }
}
