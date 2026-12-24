package com.robi.bot

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import kotlin.math.abs

/**
 * Tampilan utama: halaman web (assets/web/index.html, WebRTC lewat PeerJS)
 * + jembatan "Robi" untuk menggerakkan motor lewat USB OTG ke Arduino.
 */
class WebActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var st: Settings
    private lateinit var usb: UsbBridge
    private var usbStarted = false
    @Volatile private var distanceCm = -1
    @Volatile private var lastMoveAt = 0L
    @Volatile private var moving = false
    private val ui = Handler(Looper.getMainLooper())

    private val host = "appassets.androidplatform.net"

    // pengaman: jika halaman berhenti mengirim perintah, motor dimatikan
    private val watchdog = object : Runnable {
        override fun run() {
            if (moving && System.currentTimeMillis() - lastMoveAt > 700) {
                moving = false
                usb.drive(0, 0)
            }
            ui.postDelayed(this, 200)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        st = Settings(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        usb = UsbBridge(this, { line ->
            if (line.startsWith("D ")) line.substring(2).trim().toIntOrNull()?.let { distanceCm = it }
        }, { ok -> pushUsb(ok) })

        val loader = WebViewAssetLoader.Builder()
            .setDomain(host)
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW // server sinyal http/ws (mis. lewat Tailscale)
            allowFileAccess = false
            allowContentAccess = false
        }
        WebView.setWebContentsDebuggingEnabled(true)
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(r.url)

            override fun onPageFinished(v: WebView, url: String) = pushUsb(usb.connected)
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(req: PermissionRequest) {
                runOnUiThread {
                    val ok = req.origin.host == host && hasPerms()
                    if (ok) req.grant(req.resources) else req.deny()
                }
            }
        }
        web.addJavascriptInterface(Bridge(), "Robi")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { /* keluar lewat Pengaturan */ }
        })

        if (!hasPerms()) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 11
            )
        }
        web.loadUrl("https://$host/assets/web/index.html")
        ui.post(watchdog)
    }

    private fun hasPerms() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun pushUsb(ok: Boolean) {
        runOnUiThread { if (::web.isInitialized) web.evaluateJavascript("window.onUsb&&window.onUsb($ok)", null) }
    }

    override fun onResume() {
        super.onResume()
        if (!usbStarted) { usb.start(); usbStarted = true }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        usb.connect()
    }

    private fun releaseUsb() {
        if (usbStarted) { usb.stopMotors(); usb.stop(); usbStarted = false }
    }

    override fun onDestroy() {
        ui.removeCallbacks(watchdog)
        releaseUsb()
        web.destroy()
        super.onDestroy()
    }

    inner class Bridge {
        /** l, r dalam -100..100 dari halaman. */
        @JavascriptInterface
        fun motor(l: Int, r: Int) {
            var a = scale(l)
            var b = scale(r)
            val d = distanceCm
            if (d in 1..19 && a > 0 && b > 0) { a = 0; b = 0 }
            if (st.swapSides) { val t = a; a = b; b = t }
            if (st.invertDir) { a = -a; b = -b }
            moving = (a != 0 || b != 0)
            lastMoveAt = System.currentTimeMillis()
            usb.drive(a, b)
        }

        private fun scale(v: Int): Int {
            if (v == 0) return 0
            val x = (v.coerceIn(-100, 100) * st.maxSpeed) / 100
            if (x == 0) return 0
            val m = abs(x).coerceIn(st.minPwm, 255)
            return if (x > 0) m else -m
        }

        @JavascriptInterface fun usbOk(): Boolean = usb.connected
        @JavascriptInterface fun distance(): Int = distanceCm

        @JavascriptInterface
        fun battery(): Int {
            val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
            return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        }

        @JavascriptInterface
        fun getCfg(): String = JSONObject()
            .put("maxSpeed", st.maxSpeed).put("minPwm", st.minPwm)
            .put("swap", st.swapSides).put("invert", st.invertDir).toString()

        @JavascriptInterface
        fun setCfg(json: String) {
            try {
                val o = JSONObject(json)
                if (o.has("maxSpeed")) st.maxSpeed = o.getInt("maxSpeed").coerceIn(60, 255)
                if (o.has("minPwm")) st.minPwm = o.getInt("minPwm").coerceIn(0, 200)
                if (o.has("swap")) st.swapSides = o.getBoolean("swap")
                if (o.has("invert")) st.invertDir = o.getBoolean("invert")
            } catch (e: Exception) { }
        }

        @JavascriptInterface fun usbConnect() { runOnUiThread { usb.connect() } }

        @JavascriptInterface
        fun openLegacy() {
            runOnUiThread {
                releaseUsb()
                startActivity(Intent(this@WebActivity, MainActivity::class.java))
            }
        }

        @JavascriptInterface fun exitApp() { runOnUiThread { finishAffinity() } }
    }
}
