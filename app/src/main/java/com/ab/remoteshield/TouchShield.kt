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
 * Touch protection: a transparent overlay that swallows every real finger touch and
 * drops brightness to minimum. Remote gestures (from the browser) briefly make the
 * overlay non-touchable so they pass through to the app underneath.
 * Emergency exit on the phone: tap 5 times (within 4s) in the top-left corner.
 */
class TouchShield(private val ctx: Context) {
    companion object {
        @Volatile var current: TouchShield? = null
    }

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var lp: WindowManager.LayoutParams? = null
    private val taps = ArrayList<Long>()
    private val restore = Runnable { setTouchable(true) }
    @Volatile var active = false
        private set
    var onUserExit: (() -> Unit)? = null

    fun enable() {
        if (view != null || !Settings.canDrawOverlays(ctx)) return
        val v = View(ctx)
        v.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN && e.rawX < 220 && e.rawY < 220) {
                val now = SystemClock.uptimeMillis()
                taps.add(now)
                taps.removeAll { now - it > 4000 }
                if (taps.size >= 5) { taps.clear(); main.post { onUserExit?.invoke(); disable() } }
            }
            true
        }
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        )
        p.screenBrightness = 0.01f
        p.alpha = 0.8f
        wm.addView(v, p)
        view = v
        lp = p
        active = true
        current = this
    }

    fun disable() {
        main.removeCallbacks(restore)
        view?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        view = null
        lp = null
        active = false
        if (current === this) current = null
    }

    /** Let injected remote gestures reach the app below for the next [ms] milliseconds. */
    fun pass(ms: Long) {
        main.post {
            setTouchable(false)
            main.removeCallbacks(restore)
            main.postDelayed(restore, ms + 250)
        }
    }

    private fun setTouchable(t: Boolean) {
        val v = view ?: return
        val p = lp ?: return
        p.flags = if (t) p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm.updateViewLayout(v, p) } catch (_: Exception) {}
    }
}
