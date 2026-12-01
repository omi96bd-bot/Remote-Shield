package com.ab.remoteshield

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class ControlAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: ControlAccessibilityService? = null
    }

    private val h = Handler(Looper.getMainLooper())

    private fun dispatch(g: GestureDescription, dur: Long) {
        val sh = TouchShield.current
        if (sh != null && sh.active) {
            sh.pass(dur)
            h.postDelayed({ dispatchGesture(g, null, null) }, 70)
        } else {
            dispatchGesture(g, null, null)
        }
    }

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** Same point = tap / long-press (by duration). Different points = swipe. */
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, dur: Long) {
        val path = Path().apply {
            moveTo(x1, y1)
            if (x1 != x2 || y1 != y2) lineTo(x2, y2)
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, dur.coerceAtLeast(1)))
            .build()
        dispatch(g, dur)
    }

    fun pinch(w: Float, h: Float, zoomIn: Boolean) {
        val cx = w / 2; val cy = h / 2
        val s = h * 0.04f; val e = h * 0.2f
        val a = if (zoomIn) s else e
        val b = if (zoomIn) e else s
        val p1 = Path().apply { moveTo(cx - a, cy - a); lineTo(cx - b, cy - b) }
        val p2 = Path().apply { moveTo(cx + a, cy + a); lineTo(cx + b, cy + b) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0, 400))
            .addStroke(GestureDescription.StrokeDescription(p2, 0, 400))
            .build()
        dispatch(g, 400)
    }

    fun key(k: String) {
        when (k) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "power" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            "lock" -> if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            "enter" -> if (Build.VERSION.SDK_INT >= 30) {
                findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        }
    }

    fun typeText(s: String) = editFocused { it + s }
    fun backspace() = editFocused { it.dropLast(1) }
    fun paste() { findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.performAction(AccessibilityNodeInfo.ACTION_PASTE) }

    fun launch(pkg: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    private fun editFocused(f: (String) -> String) {
        val n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        val cur = if (n.isShowingHintText) "" else (n.text?.toString() ?: "")
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, f(cur))
        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }
}
