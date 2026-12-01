package com.ab.remoteshield

import android.app.Service
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/**
 * Small label at the top-right of the screen showing the address to connect to.
 * Uses an accessibility overlay when possible (these normally stay visible on the lock screen).
 * Never shows the PIN.
 */
class AddressLabel(private val svc: Service) {
    private var view: TextView? = null
    private var wm: WindowManager? = null
    private var shownText = ""

    @Suppress("DEPRECATION")
    fun show(text: String) {
        val v = view
        if (v != null) {
            if (text != shownText) { v.text = text; shownText = text }
            return
        }
        val acc = ControlAccessibilityService.instance
        if (acc == null && !Settings.canDrawOverlays(svc)) return
        val ctx: Context = acc ?: svc
        val type = if (acc != null) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val w = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val d = ctx.resources.displayMetrics.density
        val tv = TextView(ctx).apply {
            this.text = text
            setTextColor(Color.WHITE)
            textSize = 11f
            gravity = Gravity.END
            setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
            background = GradientDrawable().apply {
                setColor(0xCC000000.toInt())
                cornerRadius = 8 * d
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.END
        lp.x = (6 * d).toInt()
        val res = ctx.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        lp.y = if (id > 0) res.getDimensionPixelSize(id) else (24 * d).toInt()
        try {
            w.addView(tv, lp)
            view = tv
            wm = w
            shownText = text
        } catch (_: Exception) {}
    }

    fun hide() {
        view?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
        view = null
        wm = null
        shownText = ""
    }
}
