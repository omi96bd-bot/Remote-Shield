package com.ab.remoteshield

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/** Collects recent notifications (incl. SMS previews / OTP codes) so the browser can show them. */
class NotifListener : NotificationListenerService() {
    companion object {
        @Volatile var connected = false
        private val items = ArrayList<JSONObject>()

        fun snapshot(): JSONArray = synchronized(items) {
            val a = JSONArray(); items.forEach { a.put(it) }; a
        }
    }

    override fun onListenerConnected() { connected = true }
    override fun onListenerDisconnected() { connected = false }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        if (title.isEmpty() && text.isEmpty()) return
        val o = JSONObject().put("p", sbn.packageName).put("t", title).put("x", text).put("ts", sbn.postTime)
        synchronized(items) {
            items.add(0, o)
            while (items.size > 40) items.removeAt(items.size - 1)
        }
    }
}
