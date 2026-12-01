package com.ab.remoteshield

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.net.NetworkInterface

class MainActivity : Activity() {
    private lateinit var info: TextView
    private lateinit var qr: ImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        info = TextView(this).apply { textSize = 16f }
        root.addView(info)
        qr = ImageView(this).apply { layoutParams = LinearLayout.LayoutParams(pad * 14, pad * 14) }
        root.addView(qr)

        fun btn(t: String, f: () -> Unit) {
            root.addView(Button(this).apply { text = t; setOnClickListener { f(); refresh() } })
        }
        btn("1. Overlay permission") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        btn("2. Turn ON Accessibility (Remote Shield)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        btn("3. Notification access (for OTP view)") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        btn("4. Start") { start() }
        btn("Stop") { startService(Intent(this, RemoteService::class.java).setAction(RemoteService.ACTION_STOP)) }
        btn("Disconnect all browsers") { startService(Intent(this, RemoteService::class.java).setAction(RemoteService.ACTION_KICK)) }
        btn("New PIN") { Prefs.resetPin(this) }

        root.addView(TextView(this).apply { text = "\nTelegram control (optional, set before Start):" })
        val tok = EditText(this).apply { hint = "Bot token"; setText(Prefs.get(this@MainActivity, "tg_token")); setSingleLine() }
        val chat = EditText(this).apply { hint = "Your chat id"; setText(Prefs.get(this@MainActivity, "tg_chat")); setSingleLine() }
        root.addView(tok); root.addView(chat)
        btn("Save Telegram") {
            Prefs.set(this, "tg_token", tok.text.toString())
            Prefs.set(this, "tg_chat", chat.text.toString())
            toast("Saved. Stop + Start to apply.")
        }

        setContentView(ScrollView(this).apply { addView(root) })
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() {
        info.postDelayed({
            val ip = localIp()
            val url = "http://$ip:${RemoteService.PORT}"
            info.text = "Address:  $url\n" +
                "PIN:  ${Prefs.pin(this)}\n\n" +
                "Overlay: ${if (Settings.canDrawOverlays(this)) "OK" else "MISSING"}\n" +
                "Accessibility: ${if (ControlAccessibilityService.instance != null) "ON" else "OFF"}\n" +
                "Notification access: ${if (NotifListener.connected) "ON" else "OFF"}\n" +
                "Server: ${if (RemoteService.running) "RUNNING" else "stopped"}\n\n" +
                "Scan QR with the computer's camera/phone to open + auto-login.\n" +
                "Touch-protection emergency exit: tap 5 times in the top-left corner."
            if (ip != "?") qr.setImageBitmap(makeQr("$url/?pin=${Prefs.pin(this)}"))
        }, 300)
    }

    private fun makeQr(s: String): Bitmap {
        val n = 400
        val m = QRCodeWriter().encode(s, BarcodeFormat.QR_CODE, n, n)
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.RGB_565)
        for (x in 0 until n) for (y in 0 until n) bmp.setPixel(x, y, if (m.get(x, y)) Color.BLACK else Color.WHITE)
        return bmp
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) { toast("Give overlay permission first"); return }
        if (ControlAccessibilityService.instance == null) { toast("Turn ON accessibility first"); return }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), 100)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100 && resultCode == RESULT_OK && data != null) {
            startForegroundService(
                Intent(this, RemoteService::class.java).putExtra("code", resultCode).putExtra("data", data)
            )
            refresh()
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun localIp(): String = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it.address.size == 4 && it.isSiteLocalAddress }
            ?.hostAddress ?: "?"
    } catch (e: Exception) { "?" }
}
