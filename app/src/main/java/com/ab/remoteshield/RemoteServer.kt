package com.ab.remoteshield

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.Response.Status
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

class RemoteServer(private val svc: RemoteService, port: Int) : NanoHTTPD(port) {
    private val tokens = HashSet<String>()
    private var fails = 0
    private var lockUntil = 0L
    private val main = Handler(Looper.getMainLooper())

    fun kickAll() { synchronized(tokens) { tokens.clear() } }

    private fun text(st: Status, s: String): Response = newFixedLengthResponse(st, "text/plain", s)
    private fun json(s: String): Response = newFixedLengthResponse(Status.OK, "application/json", s)

    override fun serve(session: IHTTPSession): Response {
        return try {
            val files = HashMap<String, String>()
            if (session.uri == "/api/upload") session.parseBody(files)
            route(session.uri, session.parms, files, session.remoteIpAddress ?: "?")
        } catch (e: Exception) {
            text(Status.INTERNAL_ERROR, e.toString())
        }
    }

    private fun route(uri: String, p: Map<String, String>, files: Map<String, String>, ip: String): Response {
        if (uri == "/") {
            val html = svc.assets.open("index.html").bufferedReader().readText()
            return newFixedLengthResponse(Status.OK, "text/html", html)
        }
        if (uri == "/api/login") {
            val now = System.currentTimeMillis()
            if (now < lockUntil) return text(Status.FORBIDDEN, "Too many tries. Wait 1 minute.")
            return if (p["pin"] == Prefs.pin(svc)) {
                fails = 0
                val t = UUID.randomUUID().toString()
                synchronized(tokens) { tokens.add(t) }
                svc.seen()
                svc.loginNotice(ip)
                text(Status.OK, t)
            } else {
                fails++
                if (fails >= 5) { fails = 0; lockUntil = now + 60_000 }
                text(Status.FORBIDDEN, "Wrong PIN")
            }
        }
        val t = p["t"]
        if (t == null || !synchronized(tokens) { tokens.contains(t) }) return text(Status.FORBIDDEN, "No auth")

        svc.seen()
        val acc = ControlAccessibilityService.instance
        val w = svc.screenW.toFloat()
        val h = svc.screenH.toFloat()
        fun f(k: String) = p[k]!!.toFloat()

        when (uri) {
            "/api/frame" -> {
                val last = p["s"]?.toLongOrNull() ?: -1L
                val (fr, sq) = FrameHub.await(last)
                if (fr == null || sq <= last) return text(Status.NO_CONTENT, "")
                val r = newFixedLengthResponse(Status.OK, "image/jpeg", ByteArrayInputStream(fr), fr.size.toLong())
                r.addHeader("X-Seq", sq.toString())
                r.addHeader("Cache-Control", "no-store")
                return r
            }
            "/api/info" -> {
                val o = svc.deviceInfo()
                o.put("shield", svc.shieldWanted).put("acc", acc != null).put("notif", NotifListener.connected)
                return json(o.toString())
            }
            "/api/apps" -> return json(svc.apps().toString())
            "/api/notifs" -> return json(NotifListener.snapshot().toString())
            "/api/shield" -> { svc.setShield(p["on"] == "1"); return text(Status.OK, "ok") }
            "/api/kick" -> { kickAll(); return text(Status.OK, "ok") }
            "/api/wake" -> { svc.wake(); return text(Status.OK, "ok") }
            "/api/quality" -> {
                svc.setQuality(
                    p["w"]?.toIntOrNull() ?: 576,
                    p["q"]?.toIntOrNull() ?: 55,
                    p["fps"]?.toIntOrNull() ?: 12
                )
                return text(Status.OK, "ok")
            }
            "/api/vol" -> {
                val am = svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val dir = if (p["d"] == "up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                main.post { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI) }
                return text(Status.OK, "ok")
            }
            "/api/clip" -> { svc.setClip(p["s"] ?: ""); return text(Status.OK, "ok") }
            "/api/upload" -> {
                val tmp = files["file"] ?: return text(Status.BAD_REQUEST, "no file")
                val name = (p["file"] ?: "upload.bin").replace(Regex("[^A-Za-z0-9._ -]"), "_")
                svc.saveUpload(name, File(tmp))
                return text(Status.OK, "saved $name")
            }
        }

        if (acc == null) return text(Status.SERVICE_UNAVAILABLE, "Accessibility service is OFF")
        when (uri) {
            "/api/tap" -> acc.swipe(f("x") * w, f("y") * h, f("x") * w, f("y") * h, 50)
            "/api/swipe" -> acc.swipe(f("x1") * w, f("y1") * h, f("x2") * w, f("y2") * h, p["d"]?.toLong() ?: 300)
            "/api/scroll" -> {
                val up = f("dy") > 0
                acc.swipe(w * 0.5f, h * (if (up) 0.65f else 0.35f), w * 0.5f, h * (if (up) 0.35f else 0.65f), 250)
            }
            "/api/pinch" -> acc.pinch(w, h, p["in"] == "1")
            "/api/key" -> acc.key(p["k"] ?: "")
            "/api/text" -> acc.typeText(p["s"] ?: "")
            "/api/backspace" -> acc.backspace()
            "/api/paste" -> acc.paste()
            "/api/launch" -> acc.launch(p["p"] ?: "")
            else -> return text(Status.NOT_FOUND, "?")
        }
        return text(Status.OK, "ok")
    }
}
