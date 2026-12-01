package com.ab.remoteshield

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Tiny Telegram long-poll bot: /shield_on /shield_off /status /kick */
class TgBot(private val svc: RemoteService, private val token: String, private val chat: String) {
    @Volatile private var run = true
    private val t = Thread { loop() }.apply { isDaemon = true }

    fun start() = t.start()
    fun stop() { run = false; t.interrupt() }

    private fun api(method: String, q: String, timeoutMs: Int): String {
        val c = URL("https://api.telegram.org/bot$token/$method?$q").openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = timeoutMs
        return try { c.inputStream.bufferedReader().use { it.readText() } } finally { c.disconnect() }
    }

    private fun say(s: String) {
        try { api("sendMessage", "chat_id=$chat&text=" + URLEncoder.encode(s, "UTF-8"), 15000) } catch (_: Exception) {}
    }

    private fun loop() {
        var off = 0L
        try { // skip old pending commands
            val a = JSONObject(api("getUpdates", "offset=-1&timeout=0", 15000)).optJSONArray("result")
            if (a != null && a.length() > 0) off = a.getJSONObject(a.length() - 1).getLong("update_id") + 1
        } catch (_: Exception) {}
        say("Remote Shield online. /shield_on /shield_off /status /kick")
        while (run) {
            try {
                val arr = JSONObject(api("getUpdates", "timeout=25&offset=$off", 35000)).optJSONArray("result")
                if (arr != null) for (i in 0 until arr.length()) {
                    val u = arr.getJSONObject(i)
                    off = u.getLong("update_id") + 1
                    val m = u.optJSONObject("message") ?: continue
                    if (m.getJSONObject("chat").getLong("id").toString() != chat) continue
                    when (m.optString("text").trim().lowercase().substringBefore("@")) {
                        "/shield_on" -> { svc.setShield(true); say("Shield ON (active while a browser is connected)") }
                        "/shield_off" -> { svc.setShield(false); say("Shield OFF") }
                        "/kick" -> { svc.kickAll(); say("All browsers disconnected") }
                        "/status" -> {
                            val d = svc.deviceInfo()
                            say("Shield: ${if (svc.shieldWanted) "ON" else "OFF"} (active now: ${svc.shield.active})\nBrowser connected: ${svc.browserConnected}\nBattery: ${d.optInt("bat")}%\nFree: ${d.optDouble("free")} GB\nAccessibility: ${ControlAccessibilityService.instance != null}")
                        }
                    }
                }
            } catch (_: InterruptedException) {
                return
            } catch (_: Exception) {
                try { Thread.sleep(3000) } catch (_: InterruptedException) { return }
            }
        }
    }
}
