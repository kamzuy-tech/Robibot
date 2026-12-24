package com.robi.bot

import android.content.Context
import kotlin.random.Random

class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("robi", Context.MODE_PRIVATE)

    private fun str(k: String, d: String) = p.getString(k, d) ?: d

    var apiKey: String
        get() = str("api_key", "")
        set(v) { p.edit().putString("api_key", v.trim()).apply() }

    /** Kosong = otomatis (dipilih dari daftar model milik kunci API). Kunci baru "model2" agar nilai lama terbuang. */
    var model: String
        get() = str("model2", "")
        set(v) { p.edit().putString("model2", v.trim()).apply() }

    var ownerName: String
        get() = str("owner", "Bos")
        set(v) { p.edit().putString("owner", v.trim().ifEmpty { "Bos" }).apply() }

    var robotName: String
        get() = str("robot", "Robi")
        set(v) { p.edit().putString("robot", v.trim().ifEmpty { "Robi" }).apply() }

    var wakeWord: String
        get() = str("wake", "robi")
        set(v) { p.edit().putString("wake", v.trim().lowercase().ifEmpty { "robi" }).apply() }

    /** Kecepatan maksimum PWM 60..255 */
    var maxSpeed: Int
        get() = p.getInt("max_speed", 200)
        set(v) { p.edit().putInt("max_speed", v.coerceIn(60, 255)).apply() }

    /** PWM minimum agar motor mainan RC benar-benar berputar */
    var minPwm: Int
        get() = p.getInt("min_pwm", 90)
        set(v) { p.edit().putInt("min_pwm", v.coerceIn(0, 200)).apply() }

    /** Tukar roda kiri <-> kanan jika kabel motor terbalik */
    var swapSides: Boolean
        get() = p.getBoolean("swap_sides", false)
        set(v) { p.edit().putBoolean("swap_sides", v).apply() }

    /** Balik arah maju/mundur jika kedua motor terbalik */
    var invertDir: Boolean
        get() = p.getBoolean("invert_dir", false)
        set(v) { p.edit().putBoolean("invert_dir", v).apply() }

    var alwaysListen: Boolean
        get() = p.getBoolean("always_listen", false)
        set(v) { p.edit().putBoolean("always_listen", v).apply() }

    var serverOn: Boolean
        get() = p.getBoolean("server_on", true)
        set(v) { p.edit().putBoolean("server_on", v).apply() }

    var greet: Boolean
        get() = p.getBoolean("greet", true)
        set(v) { p.edit().putBoolean("greet", v).apply() }

    /** Kamera belakang (aman untuk HP dengan kamera depan pop-up seperti Oppo F11 Pro) */
    var useBackCamera: Boolean
        get() = p.getBoolean("back_cam", false)
        set(v) { p.edit().putBoolean("back_cam", v).apply() }

    val webPin: String
        get() {
            var v = str("pin", "")
            if (v.isEmpty()) {
                v = (100000 + Random.nextInt(900000)).toString()
                p.edit().putString("pin", v).apply()
            }
            return v
        }

    companion object {
        const val PORT = 8080
    }
}
