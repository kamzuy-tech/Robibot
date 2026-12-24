package com.robi.bot

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var face: RobotFaceView
    private lateinit var ctl: RobotController
    private val ui = Handler(Looper.getMainLooper())
    private var started = false

    private val hudTick = object : Runnable {
        override fun run() {
            face.hud = ctl.hud()
            ui.postDelayed(this, 500)
        }
    }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startRobot() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()

        face = RobotFaceView(this)
        setContentView(face)
        ctl = RobotController(this, face, this)

        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                ctl.listenOnce()
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                showMenu()
            }
        })
        face.setOnTouchListener { _, e -> gd.onTouchEvent(e) }

        val need = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isEmpty()) startRobot() else permLauncher.launch(need.toTypedArray())
    }

    private fun startRobot() {
        if (started) return
        started = true
        ctl.start(
            granted(Manifest.permission.CAMERA),
            granted(Manifest.permission.RECORD_AUDIO)
        )
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        ui.post(hudTick)
    }

    override fun onPause() {
        ui.removeCallbacks(hudTick)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (started) ctl.onUsbAttached()
    }

    override fun onDestroy() {
        ctl.shutdown()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    private fun showMenu() {
        val st = ctl.st
        val items = arrayOf(
            if (ctl.follow) "Berhenti mengikuti" else "Ikuti aku",
            if (ctl.surveillance) "Pengawasan: matikan" else "Pengawasan: nyalakan",
            if (st.alwaysListen) "Dengar terus: matikan" else "Dengar terus (panggil \"${st.wakeWord}\"): nyalakan",
            "Tes motor",
            "Tes AI (Gemini)",
            "Tes suara",
            "Alamat web & PIN",
            "Pengaturan",
            "Keluar"
        )
        AlertDialog.Builder(this)
            .setTitle(st.robotName)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> ctl.toggleFollow()
                    1 -> ctl.toggleSurveillance()
                    2 -> ctl.setAlwaysListen(!st.alwaysListen)
                    3 -> ctl.testMotors()
                    4 -> ctl.testAi { msg ->
                        AlertDialog.Builder(this)
                            .setTitle("Tes AI")
                            .setMessage(msg)
                            .setPositiveButton("OK", null)
                            .show()
                    }
                    5 -> ctl.testVoice()
                    6 -> showWebInfo()
                    7 -> showSettings()
                    8 -> finishAndRemoveTask()
                }
            }
            .show()
    }

    private fun showWebInfo() {
        AlertDialog.Builder(this)
            .setTitle("Telepresence & pengawasan")
            .setMessage(
                "Buka di browser (HP/laptop di WiFi yang sama):\n\n" +
                        ctl.serverAddress() + "/?k=" + ctl.st.webPin +
                        "\n\nPIN: " + ctl.st.webPin +
                        if (ctl.serverRunning) "" else "\n\n(Server web sedang mati, nyalakan di Pengaturan)"
            )
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showSettings() {
        val st = ctl.st
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        fun field(label: String, value: String, numeric: Boolean = false): EditText {
            box.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(0xFF00E5FF.toInt())
            })
            val e = EditText(this).apply {
                setText(value)
                setSingleLine()
                if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
            }
            box.addView(e)
            return e
        }

        fun check(label: String, v: Boolean): CheckBox {
            val c = CheckBox(this).apply { text = label; isChecked = v }
            box.addView(c)
            return c
        }

        val key = field("Gemini API key (gratis di aistudio.google.com)", st.apiKey)
        val model = field("Model Gemini (kosongkan = otomatis, disarankan)", st.model)
        val owner = field("Nama pemilik", st.ownerName)
        val robot = field("Nama robot", st.robotName)
        val wake = field("Kata panggil (wake word)", st.wakeWord)
        val speed = field("Kecepatan maksimum (60-255)", st.maxSpeed.toString(), true)
        val minPwm = field("PWM minimum motor (0-200)", st.minPwm.toString(), true)
        val swap = check("Tukar roda kiri/kanan", st.swapSides)
        val inv = check("Balik arah maju/mundur", st.invertDir)
        val greet = check("Sapa saat melihat wajah", st.greet)
        val server = check("Server web (telepresence/pengawasan)", st.serverOn)
        val back = check("Pakai kamera belakang (restart app)", st.useBackCamera)

        AlertDialog.Builder(this)
            .setTitle("Pengaturan")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Simpan") { _, _ ->
                st.apiKey = key.text.toString()
                st.model = model.text.toString()
                st.ownerName = owner.text.toString()
                st.robotName = robot.text.toString()
                st.wakeWord = wake.text.toString()
                st.maxSpeed = speed.text.toString().toIntOrNull() ?: st.maxSpeed
                st.minPwm = minPwm.text.toString().toIntOrNull() ?: st.minPwm
                st.swapSides = swap.isChecked
                st.invertDir = inv.isChecked
                st.greet = greet.isChecked
                st.useBackCamera = back.isChecked
                val serverChanged = st.serverOn != server.isChecked
                st.serverOn = server.isChecked
                if (serverChanged) ctl.restartServer()
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
