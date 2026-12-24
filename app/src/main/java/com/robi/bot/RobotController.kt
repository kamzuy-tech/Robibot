package com.robi.bot

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.SystemClock
import androidx.lifecycle.LifecycleOwner
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

data class Event(val time: String, val file: String, val score: Float)

/** Otak robot: menggabungkan kamera, suara, Gemini, USB, dan server web. */
class RobotController(
    private val ctx: Context,
    private val face: RobotFaceView,
    owner: LifecycleOwner
) {
    val st = Settings(ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val gemini = GeminiClient(st)
    val vision = VisionPipeline(ctx, owner, st)
    private val usb = UsbBridge(ctx, { line -> onSerialLine(line) }, { ok -> usbOk = ok })
    private val voice = VoiceController(
        ctx,
        { t -> scope.launch { onHeard(t) } },
        { on -> scope.launch { onListening(on) } }
    )
    private var server: RobiServer? = null

    @Volatile var distanceCm = -1
    @Volatile var usbOk = false
    @Volatile var follow = false
    @Volatile var surveillance = false
    @Volatile private var listening = false

    // perintah gerak
    @Volatile private var manualL = 0
    @Volatile private var manualR = 0
    @Volatile private var manualUntil = 0L
    @Volatile private var webL = 0
    @Volatile private var webR = 0
    @Volatile private var webUntil = 0L
    @Volatile private var lastMoveCmd = 0L

    // status ikuti
    private var lostSince = 0L
    private var lostAnnounced = false
    private var lastSide = 0
    private var lastSeenFace = 0L
    private var lastGreet = 0L

    // suara
    private var noWakeNext = false
    private var convoUntil = 0L
    private var lastMotionEvent = 0L

    val events = CopyOnWriteArrayList<Event>()
    val eventsDir: File = File(ctx.filesDir, "events").also { it.mkdirs() }
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    // ---------------------------------------------------------------- siklus hidup

    fun start(cameraGranted: Boolean, micGranted: Boolean) {
        usb.start()
        voice.init()
        if (cameraGranted) {
            vision.onFace = { f -> onFace(f) }
            vision.onMotion = { s -> onMotion(s) }
            vision.start()
        }
        if (micGranted && st.alwaysListen) {
            voice.continuous = true
            voice.startListening(1500)
        }
        scope.launch(Dispatchers.IO) { controlLoop() }
        scope.launch {
            while (true) {
                delay(3000)
                if (!usb.connected) usb.connect()
            }
        }
        if (st.serverOn) startServer()
        scope.launch {
            delay(1800) // beri waktu TextToSpeech siap
            say("Halo, aku ${st.robotName}!", Emotion.HAPPY)
        }
    }

    fun shutdown() {
        usb.stopMotors()
        scope.cancel()
        voice.shutdown()
        usb.stop()
        server?.stop()
    }

    fun onUsbAttached() = usb.connect()

    // ---------------------------------------------------------------- loop gerak

    private suspend fun controlLoop() {
        var lastL = 999
        var lastR = 999
        var lastSend = 0L
        while (true) {
            val now = SystemClock.elapsedRealtime()
            var (l, r) = when {
                now < webUntil -> webL to webR
                now < manualUntil -> manualL to manualR
                follow -> followCommand(now)
                else -> 0 to 0
            }
            if (distanceCm in 1..19 && l > 0 && r > 0) { l = 0; r = 0 }
            l = shape(l)
            r = shape(r)
            if (l != 0 || r != 0) lastMoveCmd = now
            if (st.swapSides) { val t = l; l = r; r = t }
            if (st.invertDir) { l = -l; r = -r }
            if (l != lastL || r != lastR || now - lastSend > 200) {
                usb.drive(l, r)
                lastL = l; lastR = r; lastSend = now
            }
            delay(80)
        }
    }

    private fun shape(v: Int): Int {
        if (v == 0) return 0
        val a = abs(v).coerceIn(st.minPwm, 255)
        return if (v > 0) a else -a
    }

    private fun followCommand(now: Long): Pair<Int, Int> {
        val f = vision.currentFace(now)
        if (f == null) {
            if (lostSince == 0L) lostSince = now
            val lost = now - lostSince
            if (lost in 800..3500 && lastSide != 0) return (lastSide * 85) to (-lastSide * 85)
            if (lost > 3500 && !lostAnnounced) {
                lostAnnounced = true
                scope.launch { say("Kamu di mana? Aku tidak melihatmu.", Emotion.SAD) }
            }
            return 0 to 0
        }
        lostSince = 0L
        lostAnnounced = false
        lastSide = if (f.cx > 0.5f) 1 else -1

        val sp = st.maxSpeed
        val err = f.cx - 0.5f
        val turn = if (abs(err) < 0.06f) 0 else (err * 2f * sp * 0.8f).toInt()

        val dErr = 0.26f - f.h               // positif = terlalu jauh
        var fwd = 0
        if (dErr > 0.04f) fwd = (dErr * 4f * sp).toInt().coerceAtMost((sp * 0.8f).toInt())
        else if (dErr < -0.12f) fwd = (dErr * 3f * sp).toInt().coerceAtLeast(-(sp * 0.5f).toInt())

        return (fwd + turn).coerceIn(-255, 255) to (fwd - turn).coerceIn(-255, 255)
    }

    private fun pulse(l: Float, r: Float, ms: Long) {
        follow = false
        val sp = st.maxSpeed * 0.8f
        manualL = (l * sp).toInt()
        manualR = (r * sp).toInt()
        manualUntil = SystemClock.elapsedRealtime() + ms
    }

    // ---------------------------------------------------------------- kamera

    private fun onFace(f: VisionPipeline.Face?) {
        scope.launch {
            val now = SystemClock.elapsedRealtime()
            if (f == null) return@launch
            if (st.greet && now - lastSeenFace > 10_000 && now - lastGreet > 30_000 && !face.talking) {
                lastGreet = now
                say("Halo ${st.ownerName}!", Emotion.HAPPY)
            }
            lastSeenFace = now
            face.look((f.cx - 0.5f) * 2f, (f.cy - 0.5f) * 2f)
            if (f.smile > 0.75f && !face.talking && face.emotion == Emotion.NEUTRAL) {
                face.emotion = Emotion.HAPPY
                revertLater(2500)
            }
        }
    }

    private fun onMotion(score: Float) {
        if (!surveillance) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastMoveCmd < 2500) return          // gerakan dari robot sendiri
        if (now - lastMotionEvent < 10_000) return
        lastMotionEvent = now
        val jpeg = vision.snapshot()
        scope.launch {
            face.emotion = Emotion.SURPRISED
            revertLater(1500)
            val name = "ev_" + System.currentTimeMillis() + ".jpg"
            withContext(Dispatchers.IO) {
                if (jpeg != null) File(eventsDir, name).writeBytes(jpeg)
                prune()
            }
            events.add(0, Event(timeFmt.format(Date()), name, score))
            while (events.size > 50) events.removeAt(events.size - 1)
        }
    }

    private fun prune() {
        val files = eventsDir.listFiles()?.sortedBy { it.lastModified() } ?: return
        if (files.size > 60) files.take(files.size - 60).forEach { it.delete() }
    }

    // ---------------------------------------------------------------- suara & AI

    private fun onListening(on: Boolean) {
        listening = on
        if (on) face.emotion = Emotion.LISTENING
        else if (face.emotion == Emotion.LISTENING) face.emotion = Emotion.NEUTRAL
    }

    fun listenOnce() {
        noWakeNext = true
        voice.startListening()
    }

    fun setAlwaysListen(on: Boolean) {
        st.alwaysListen = on
        voice.continuous = on
        if (on) voice.startListening(300) else voice.stopListening()
        say(if (on) "Aku dengarkan terus. Panggil namaku ya." else "Mode dengar terus dimatikan.", Emotion.NEUTRAL)
    }

    private fun containsWake(t: String): Boolean {
        val words = listOf(st.wakeWord, "robbie", "robby", "roby", "robin")
        return words.any { t.contains(it) }
    }

    private fun stripWake(t: String): String {
        var out = t
        for (w in listOf(st.wakeWord, "robbie", "robby", "roby", "robin")) out = out.replace(w, " ")
        return out.replace(Regex("^[\\s,.!?]+|[\\s,.!?]+$"), "").trim()
    }

    private fun onHeard(raw: String) {
        val now = SystemClock.elapsedRealtime()
        var t = raw.lowercase(Locale("id", "ID")).trim()
        val needWake = voice.continuous && !noWakeNext && now > convoUntil
        noWakeNext = false
        if (needWake) {
            if (!containsWake(t)) return
            t = stripWake(t)
            if (t.isEmpty()) {
                convoUntil = now + 8000
                say("Ya?", Emotion.LISTENING)
                return
            }
        }
        convoUntil = now + 10_000
        face.showCaption("“$raw”", 3000)
        if (handleLocal(t)) return
        askGemini(t)
    }

    private fun askGemini(t: String) {
        scope.launch {
            face.emotion = Emotion.THINKING
            face.showCaption("Berpikir\u2026", 20_000)
            val needsEyes = Regex("lihat|apa ini|apa itu|baca|warna|di depan|ada apa|kamera").containsMatchIn(t)
            val r = gemini.ask(t, if (needsEyes) vision.snapshot() else null)
            say(r.say, emotionOf(r.emotion))
            doAction(r.action)
        }
    }

    private fun handleLocal(c: String): Boolean {
        fun has(vararg w: String) = w.any { c.contains(it) }
        when {
            has("matikan pengawasan", "hentikan pengawasan", "berhenti jaga", "pengawasan mati") ->
                applySurveillance(false)
            has("aktifkan pengawasan", "nyalakan pengawasan", "mode jaga", "jaga rumah", "awasi", "patroli") ->
                applySurveillance(true)
            has("ikuti", "ikut aku", "ikut saya", "follow", "kemari", "ke sini") -> startFollow()
            has("berhenti", "stop", "setop", "diam") -> stopAll()
            has("maju") -> { say("Siap, maju!", Emotion.HAPPY); pulse(1f, 1f, 900) }
            has("mundur") -> { say("Oke, mundur.", Emotion.NEUTRAL); pulse(-1f, -1f, 700) }
            has("kiri") -> { say("Belok kiri.", Emotion.NEUTRAL); pulse(-1f, 1f, 450) }
            has("kanan") -> { say("Belok kanan.", Emotion.NEUTRAL); pulse(1f, -1f, 450) }
            has("putar", "muter", "berputar") -> { say("Wiii!", Emotion.HAPPY); pulse(1f, -1f, 1800) }
            has("siapa aku", "siapa saya", "aku siapa") -> {
                if (vision.currentFace(SystemClock.elapsedRealtime()) != null)
                    say("Kamu ${st.ownerName}, pemilikku!", Emotion.LOVE)
                else
                    say("Aku belum melihat wajahmu. Menghadap kameraku dulu ya.", Emotion.THINKING)
            }
            else -> {
                val m = Regex("nama(?:ku| saya) (?:adalah )?([\\p{L}]+)").find(c)
                if (m != null) {
                    st.ownerName = m.groupValues[1].replaceFirstChar { it.uppercase() }
                    say("Senang berkenalan, ${st.ownerName}!", Emotion.HAPPY)
                } else return false
            }
        }
        return true
    }

    private fun doAction(a: String) {
        when (a) {
            "follow" -> startFollow()
            "stop" -> stopAll()
            "forward" -> pulse(1f, 1f, 900)
            "backward" -> pulse(-1f, -1f, 700)
            "left" -> pulse(-1f, 1f, 450)
            "right" -> pulse(1f, -1f, 450)
            "spin" -> pulse(1f, -1f, 1800)
            "surveillance_on" -> { surveillance = true }
            "surveillance_off" -> { surveillance = false }
        }
    }

    private fun emotionOf(s: String) = when (s.lowercase()) {
        "happy" -> Emotion.HAPPY
        "sad" -> Emotion.SAD
        "angry" -> Emotion.ANGRY
        "surprised" -> Emotion.SURPRISED
        "love" -> Emotion.LOVE
        "sleepy" -> Emotion.SLEEPY
        "thinking" -> Emotion.THINKING
        else -> Emotion.NEUTRAL
    }

    private fun say(text: String, e: Emotion) {
        face.emotion = e
        face.talking = true
        face.showCaption(text, 7000)
        voice.speak(text) {
            face.talking = false
            revertLater(1200)
        }
    }

    private fun revertLater(ms: Long) {
        scope.launch {
            delay(ms)
            if (!face.talking) face.emotion = if (listening) Emotion.LISTENING else Emotion.NEUTRAL
        }
    }

    // ---------------------------------------------------------------- mode

    fun startFollow() {
        if (!vision.running) {
            say("Kameraku belum aktif, jadi aku belum bisa mengikuti.", Emotion.SAD)
            return
        }
        follow = true
        lostSince = 0L
        lostAnnounced = false
        say("Siap, aku ikuti kamu!", Emotion.HAPPY)
    }

    fun stopAll() {
        follow = false
        manualUntil = 0L
        webUntil = 0L
        usb.stopMotors()
        say("Oke, berhenti.", Emotion.NEUTRAL)
    }

    fun toggleFollow() = if (follow) stopAll() else startFollow()

    fun applySurveillance(on: Boolean) {
        surveillance = on
        if (on) follow = false
        say(if (on) "Mode pengawasan aktif. Aku akan melapor kalau ada gerakan." else "Pengawasan dimatikan.",
            if (on) Emotion.ANGRY else Emotion.NEUTRAL)
    }

    fun toggleSurveillance() = applySurveillance(!surveillance)

    /** Uji Gemini langsung dan tampilkan status asli (model yang dipakai atau kode error). */
    fun testAi(show: (String) -> Unit) {
        scope.launch {
            face.showCaption("Menguji Gemini\u2026", 20_000)
            val r = gemini.ask("Halo, perkenalkan dirimu dalam satu kalimat.")
            show("Status: ${gemini.lastStatus}\n\nBalasan: ${r.say}")
            say(r.say, emotionOf(r.emotion))
        }
    }

    fun testVoice() {
        say("Halo, ini tes suara. Kalau kamu mendengar ini, speaker berfungsi.", Emotion.HAPPY)
    }

    fun testMotors() {
        scope.launch {
            say("Tes motor.", Emotion.THINKING)
            pulse(1f, 1f, 600); delay(900)
            pulse(-1f, -1f, 600); delay(900)
            pulse(-1f, 1f, 500); delay(800)
            pulse(1f, -1f, 500)
        }
    }

    // ---------------------------------------------------------------- server web

    fun startServer() {
        if (server != null) return
        val s = RobiServer(Settings.PORT, this)
        try {
            s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            server = s
        } catch (e: Exception) {
            server = null
        }
    }

    fun stopServer() {
        server?.stop()
        server = null
    }

    fun restartServer() {
        stopServer()
        if (st.serverOn) startServer()
    }

    val serverRunning: Boolean get() = server != null

    fun serverAddress(): String {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        val ip = wm.connectionInfo?.ipAddress ?: 0
        if (ip == 0) return "(belum terhubung WiFi)"
        return "http://${ip and 0xff}.${(ip shr 8) and 0xff}.${(ip shr 16) and 0xff}.${(ip shr 24) and 0xff}:${Settings.PORT}"
    }

    /** joystick web: l, r = -100..100 */
    fun webDrive(l: Int, r: Int) {
        val sp = st.maxSpeed
        webL = (l * sp / 100).coerceIn(-255, 255)
        webR = (r * sp / 100).coerceIn(-255, 255)
        webUntil = SystemClock.elapsedRealtime() + 400
        if (l != 0 || r != 0) follow = false
    }

    fun webSay(text: String) {
        scope.launch { say(text.take(200), Emotion.HAPPY) }
    }

    fun webEmotion(name: String) {
        scope.launch {
            face.emotion = emotionOf(name)
            revertLater(4000)
        }
    }

    fun webCommand(c: String) {
        scope.launch {
            when (c) {
                "follow" -> startFollow()
                "stop" -> stopAll()
                "watch_on" -> applySurveillance(true)
                "watch_off" -> applySurveillance(false)
            }
        }
    }

    fun mode(): String = when {
        follow -> "FOLLOW"
        surveillance -> "WATCH"
        else -> "IDLE"
    }

    private fun batteryPct(): Int {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (level < 0) -1 else level * 100 / scale
    }

    fun statusJson(): JSONObject {
        val ev = JSONArray()
        for (e in events.take(10)) ev.put(JSONObject().put("t", e.time).put("f", e.file))
        return JSONObject()
            .put("usb", usbOk)
            .put("dist", distanceCm)
            .put("bat", batteryPct())
            .put("mode", mode())
            .put("follow", follow)
            .put("watch", surveillance)
            .put("viewers", vision.viewers.get())
            .put("events", ev)
    }

    fun hud(): String {
        val d = if (distanceCm in 0..400) "$distanceCm cm" else "--"
        val sb = StringBuilder()
        sb.append("USB ").append(if (usbOk) "●" else "○")
        sb.append("  AI ").append(if (st.apiKey.isNotBlank()) "●" else "○")
        sb.append("  CAM ").append(if (vision.running) "●" else "○")
        sb.append("\nJARAK ").append(d).append("  BAT ").append(batteryPct()).append("%")
        sb.append("\nMODE ").append(mode())
        sb.append("\nAI: ").append(gemini.lastStatus.take(44))
        sb.append("\nSUARA: ").append(voice.ttsNote)
        if (serverRunning) sb.append("\nWEB ").append(serverAddress())
        return sb.toString()
    }

    private fun onSerialLine(line: String) {
        if (line.startsWith("D ")) {
            line.substring(2).trim().toIntOrNull()?.let { distanceCm = it }
        }
    }
}
