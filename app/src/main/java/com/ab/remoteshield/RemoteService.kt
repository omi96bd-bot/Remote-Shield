package com.ab.remoteshield

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.ServiceCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

class RemoteService : Service() {
    companion object {
        const val ACTION_STOP = "stop"
        const val ACTION_SHIELD_OFF = "shield_off"
        const val ACTION_KICK = "kick"
        const val PORT = 8080
        @Volatile var running = false
    }

    var screenW = 0
    var screenH = 0
    @Volatile var jpegQ = 55
    @Volatile var minGap = 83L
    lateinit var shield: TouchShield

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var vd: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    private var server: RemoteServer? = null
    private var tg: TgBot? = null
    private var lastFrame = 0L
    private var projCallback: MediaProjection.Callback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_SHIELD_OFF -> { if (running) setShield(false); return START_NOT_STICKY }
            ACTION_KICK -> { if (running) kickAll(); return START_NOT_STICKY }
        }
        if (running) return START_NOT_STICKY
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("rs", "Remote Shield", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(
            NotificationChannel("rs2", "Remote Shield status", NotificationManager.IMPORTANCE_LOW)
                .apply { lockscreenVisibility = Notification.VISIBILITY_PUBLIC }
        )
        nm.createNotificationChannel(NotificationChannel("al", "Alerts", NotificationManager.IMPORTANCE_DEFAULT))
        ServiceCompat.startForeground(this, 1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        shield = TouchShield(this)
        shield.onUserExit = { shieldWanted = false }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projection = mpm.getMediaProjection(code, data)
        projCallback = object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopSelf() } }
        }
        projection!!.registerCallback(projCallback!!, main)
        startCapture()
        try {
            server = RemoteServer(this, PORT).also { it.start(5000, false) }
        } catch (e: Exception) {
            stopSelf(); return START_NOT_STICKY
        }
        val tk = Prefs.get(this, "tg_token")
        val ch = Prefs.get(this, "tg_chat")
        if (tk.isNotBlank() && ch.isNotBlank()) tg = TgBot(this, tk, ch).also { it.start() }
        label = AddressLabel(this)
        running = true
        main.post(tick)
        return START_NOT_STICKY
    }

    // ---- helpers used by the web server / bot ----
    // Shield is only really active while a browser is connected.
    @Volatile var lastSeen = 0L
    @Volatile var shieldWanted = false
    @Volatile var browserConnected = false
    private var label: AddressLabel? = null
    private var notifKey = ""
    private val tick = object : Runnable {
        override fun run() { evaluate(); main.postDelayed(this, 1000) }
    }

    /** Called by the web server on every authenticated request. */
    fun seen() { lastSeen = SystemClock.uptimeMillis() }

    private fun evaluate() {
        browserConnected = lastSeen != 0L && SystemClock.uptimeMillis() - lastSeen < 8000
        val wantActive = shieldWanted && browserConnected
        if (wantActive && !shield.active) shield.enable()
        else if (!wantActive && shield.active) shield.disable()
        val ip = Net.localIp()
        val addr = if (ip == "?") "No network" else "http://$ip:$PORT"
        if (browserConnected) label?.hide() else label?.show("Remote Shield\n$addr")
        val key = "$browserConnected|$addr|$shieldWanted"
        if (key != notifKey) {
            notifKey = key
            getSystemService(NotificationManager::class.java).notify(1, buildNotification())
        }
    }

    fun setShield(on: Boolean) { shieldWanted = on; main.post { evaluate() } }
    fun kickAll() { server?.kickAll(); lastSeen = 0L; main.post { evaluate() } }

    fun setClip(s: String) {
        main.post {
            val cm = getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("remote", s))
        }
    }

    @Suppress("DEPRECATION")
    fun wake() {
        val pm = getSystemService(PowerManager::class.java)
        pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "rs:wake").acquire(3000)
    }

    fun loginNotice(ip: String) {
        val n = Notification.Builder(this, "al")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Browser connected")
            .setContentText("IP: $ip")
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(2, n)
    }

    fun deviceInfo(): JSONObject {
        val bm = getSystemService(BatteryManager::class.java)
        val lvl = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val st = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val chg = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val free = StatFs(Environment.getDataDirectory().path).availableBytes / 1_000_000_000.0
        return JSONObject().put("bat", lvl).put("chg", chg)
            .put("free", Math.round(free * 10) / 10.0).put("model", Build.MODEL)
    }

    fun apps(): JSONArray {
        val pm = packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(i, 0)
            .map { Pair(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("n", it.first).put("p", it.second)) }
        return a
    }

    fun saveUpload(name: String, tmp: File) {
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/RemoteShield")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
            contentResolver.openOutputStream(uri)!!.use { o -> tmp.inputStream().use { it.copyTo(o) } }
        } else {
            val d = File(getExternalFilesDir(null), "uploads").apply { mkdirs() }
            tmp.copyTo(File(d, name), true)
        }
    }

    private fun buildNotification(): Notification {
        val off = PendingIntent.getService(
            this, 1, Intent(this, RemoteService::class.java).setAction(ACTION_SHIELD_OFF),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val kick = PendingIntent.getService(
            this, 2, Intent(this, RemoteService::class.java).setAction(ACTION_KICK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val ip = Net.localIp()
        val addr = if (ip == "?") "No network" else "http://$ip:$PORT"
        @Suppress("DEPRECATION")
        return Notification.Builder(this, "rs2")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(if (browserConnected) "Remote Shield - browser connected" else "Remote Shield - ready")
            .setContentText("Connect: $addr")
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_lock_lock, "Shield OFF", off)
            .addAction(android.R.drawable.ic_delete, "Disconnect all", kick)
            .build()
    }

    private var dpi = 0
    private var capW = 0
    private var reuse: Bitmap? = null

    private fun startCapture() {
        val wm = getSystemService(WindowManager::class.java)
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = dm.widthPixels
        screenH = dm.heightPixels
        dpi = dm.densityDpi
        thread = HandlerThread("cap", android.os.Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
        buildReader(576)
    }

    /** Called from the browser quality controls. */
    @Synchronized
    fun setQuality(w: Int, q: Int, fps: Int) {
        jpegQ = q.coerceIn(20, 95)
        minGap = 1000L / fps.coerceIn(2, 30)
        val nw = (w.coerceIn(240, 720) / 16) * 16
        if (nw != capW && vd != null) buildReader(nw)
    }

    private fun buildReader(w: Int) {
        val h = (screenH * w.toFloat() / screenW).toInt()
        val old = reader
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener(frameListener(w, h), Handler(thread!!.looper))
        if (vd == null) {
            vd = projection!!.createVirtualDisplay(
                "rs", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
            )
        } else {
            vd!!.resize(w, h, dpi)
            vd!!.surface = r.surface
        }
        reader = r
        capW = w
        old?.close()
    }

    private fun frameListener(w: Int, h: Int) = ImageReader.OnImageAvailableListener { r ->
        try {
            val img = r.acquireLatestImage() ?: return@OnImageAvailableListener
            try {
                val now = SystemClock.uptimeMillis()
                if (now - lastFrame < minGap) return@OnImageAvailableListener
                lastFrame = now
                val pl = img.planes[0]
                val bw = pl.rowStride / pl.pixelStride
                var bmp = reuse
                if (bmp == null || bmp.width != bw || bmp.height != h) {
                    bmp?.recycle()
                    bmp = Bitmap.createBitmap(bw, h, Bitmap.Config.ARGB_8888)
                    reuse = bmp
                }
                bmp.copyPixelsFromBuffer(pl.buffer)
                val out = ByteArrayOutputStream(32 * 1024)
                if (bw == w) {
                    bmp.compress(Bitmap.CompressFormat.JPEG, jpegQ, out)
                } else {
                    val crop = Bitmap.createBitmap(bmp, 0, 0, w, h)
                    crop.compress(Bitmap.CompressFormat.JPEG, jpegQ, out)
                    crop.recycle()
                }
                FrameHub.publish(out.toByteArray())
            } finally {
                img.close()
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        running = false
        main.removeCallbacks(tick)
        label?.hide()
        tg?.stop()
        if (::shield.isInitialized) shield.disable()
        server?.stop()
        vd?.release()
        reader?.close()
        projCallback?.let { projection?.unregisterCallback(it) }
        projection?.stop()
        thread?.quitSafely()
        FrameHub.clear()
        super.onDestroy()
    }
}
