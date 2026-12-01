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
        const val CAP_W = 720
        @Volatile var running = false
    }

    var screenW = 0
    var screenH = 0
    @Volatile var outW = 540
    @Volatile var jpegQ = 60
    @Volatile var minGap = 100L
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
        nm.createNotificationChannel(NotificationChannel("al", "Alerts", NotificationManager.IMPORTANCE_DEFAULT))
        ServiceCompat.startForeground(this, 1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        shield = TouchShield(this)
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
        running = true
        return START_NOT_STICKY
    }

    // ---- helpers used by the web server / bot ----
    fun setShield(on: Boolean) { main.post { if (on) shield.enable() else shield.disable() } }
    fun kickAll() { server?.kickAll() }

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
        @Suppress("DEPRECATION")
        return Notification.Builder(this, "rs")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Remote Shield running")
            .setContentText("Port $PORT")
            .addAction(android.R.drawable.ic_lock_lock, "Shield OFF", off)
            .addAction(android.R.drawable.ic_delete, "Disconnect all", kick)
            .build()
    }

    private fun startCapture() {
        val wm = getSystemService(WindowManager::class.java)
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = dm.widthPixels
        screenH = dm.heightPixels
        val w = CAP_W
        val h = (screenH * w.toFloat() / screenW).toInt()
        thread = HandlerThread("cap").also { it.start() }
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        vd = projection!!.createVirtualDisplay(
            "rs", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface, null, null
        )
        reader!!.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.uptimeMillis()
                if (now - lastFrame < minGap) return@setOnImageAvailableListener
                lastFrame = now
                val pl = img.planes[0]
                val bmp = Bitmap.createBitmap(pl.rowStride / pl.pixelStride, h, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(pl.buffer)
                val crop = Bitmap.createBitmap(bmp, 0, 0, w, h)
                val ow = outW
                val sc = if (ow != w) Bitmap.createScaledBitmap(crop, ow, (h * ow / w.toFloat()).toInt(), true) else crop
                val out = ByteArrayOutputStream()
                sc.compress(Bitmap.CompressFormat.JPEG, jpegQ, out)
                FrameHub.publish(out.toByteArray())
                if (sc !== crop) sc.recycle()
                if (crop !== bmp) crop.recycle()
                bmp.recycle()
            } finally {
                img.close()
            }
        }, Handler(thread!!.looper))
    }

    override fun onDestroy() {
        running = false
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
