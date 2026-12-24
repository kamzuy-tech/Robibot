package com.robi.bot

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Klien Gemini (REST, tier gratis Google AI Studio). Tanpa library tambahan.
 * Model dipilih otomatis dari daftar model milik kunci API (ListModels), jadi tidak
 * tergantung nama model yang bisa dihentikan Google. Jika satu model 404/429, coba berikutnya.
 */
class GeminiClient(private val st: Settings) {

    data class Reply(
        val say: String,
        val action: String = "none",
        val emotion: String = "neutral",
        val ok: Boolean = true
    )

    @Volatile var lastStatus: String = "belum dipakai"
        private set
    @Volatile var lastModel: String = ""
        private set

    private val history = ArrayList<Pair<String, String>>() // (role, teks)
    @Volatile private var discovered: List<String> = emptyList()
    @Volatile private var working: String? = null

    private class Http(val code: Int, val body: String) {
        val message: String
            get() = try {
                JSONObject(body).getJSONObject("error").getString("message")
            } catch (e: Exception) {
                body.take(120)
            }
    }

    private fun systemPrompt() = """
Kamu ${st.robotName}, robot kecil beroda yang lucu, cerdas, dan ramah milik ${st.ownerName}.
Bicara bahasa Indonesia santai dan singkat (maksimal 2 kalimat) karena akan diucapkan lewat speaker.
Balas HANYA dengan satu objek JSON: {"say":"...","action":"...","emotion":"..."}
action salah satu: none, follow, stop, forward, backward, left, right, spin, surveillance_on, surveillance_off.
Isi action selain none hanya jika pemilik jelas menyuruh gerakan atau mode itu.
emotion salah satu: neutral, happy, sad, angry, surprised, love, sleepy, thinking.
Jika ada gambar, itu adalah apa yang dilihat kameramu; jelaskan singkat dan jujur.
Kamu tidak mengenali identitas orang dari wajah; jangan menebak nama orang dari gambar.
""".trimIndent()

    private fun http(method: String, url: String, body: JSONObject?, readMs: Int): Http {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = readMs
            conn.setRequestProperty("x-goog-api-key", st.apiKey)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            return Http(code, text)
        } finally {
            conn.disconnect()
        }
    }

    /** Model flash / flash-lite stabil yang mendukung generateContent; flash-lite didahulukan (kuota gratis lebih longgar). */
    private fun discover(): List<String> {
        val fallback = listOf("gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-3.5-flash")
        return try {
            val r = http("GET", "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200", null, 15_000)
            if (r.code !in 200..299) return fallback
            val arr = JSONObject(r.body).optJSONArray("models") ?: return fallback
            val re = Regex("^models/gemini-(\\d+(?:\\.\\d+)?)-flash(-lite)?$")
            val found = ArrayList<Triple<Boolean, Double, String>>()
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                val name = m.optString("name")
                val mt = re.find(name) ?: continue
                val methods = m.optJSONArray("supportedGenerationMethods")
                var ok = false
                if (methods != null) {
                    for (j in 0 until methods.length()) if (methods.getString(j) == "generateContent") ok = true
                }
                if (!ok) continue
                found.add(
                    Triple(
                        mt.groupValues[2].isNotEmpty(),
                        mt.groupValues[1].toDoubleOrNull() ?: 0.0,
                        name.removePrefix("models/")
                    )
                )
            }
            if (found.isEmpty()) return fallback
            found.sortedWith(
                compareByDescending<Triple<Boolean, Double, String>> { it.first }.thenByDescending { it.second }
            ).map { it.third }
        } catch (e: Exception) {
            fallback
        }
    }

    private fun candidates(): List<String> {
        val list = LinkedHashSet<String>()
        if (st.model.isNotBlank()) list.add(st.model)
        working?.let { list.add(it) }
        if (discovered.isEmpty()) discovered = discover()
        list.addAll(discovered)
        return list.toList()
    }

    private fun buildContents(text: String, jpeg: ByteArray?): JSONArray {
        val contents = JSONArray()
        for ((role, t) in history.takeLast(6)) {
            contents.put(
                JSONObject().put("role", role)
                    .put("parts", JSONArray().put(JSONObject().put("text", t)))
            )
        }
        val parts = JSONArray().put(JSONObject().put("text", text))
        if (jpeg != null) {
            parts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject().put("mime_type", "image/jpeg")
                        .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                )
            )
        }
        contents.put(JSONObject().put("role", "user").put("parts", parts))
        return contents
    }

    private fun bodyFor(model: String, contents: JSONArray): JSONObject {
        val gen = JSONObject()
            .put("responseMimeType", "application/json")
            .put("temperature", 0.8)
            .put("maxOutputTokens", 1024)
        if (model.contains("2.5") && model.contains("flash") && !model.contains("lite")) {
            gen.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
        }
        return JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt())))
            )
            .put("contents", contents)
            .put("generationConfig", gen)
    }

    private fun extractText(body: String): String? = try {
        val parts = JSONObject(body).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (!p.optBoolean("thought", false)) sb.append(p.optString("text", ""))
        }
        sb.toString().ifBlank { null }
    } catch (e: Exception) {
        null
    }

    suspend fun ask(text: String, jpeg: ByteArray? = null): Reply = withContext(Dispatchers.IO) {
        if (st.apiKey.isBlank()) {
            lastStatus = "ERR kunci API kosong"
            return@withContext Reply(
                "Kunci API Gemini belum diisi. Tahan layar lama, lalu buka pengaturan.",
                emotion = "sad", ok = false
            )
        }
        try {
            val contents = buildContents(text, jpeg)
            var last: Http? = null
            var tried = ""
            for (m in candidates().take(3)) {
                tried = m
                val r = http(
                    "POST",
                    "https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent",
                    bodyFor(m, contents), 20_000
                )
                if (r.code in 200..299) {
                    val out = extractText(r.body)
                    if (out != null) {
                        working = m
                        lastModel = m
                        lastStatus = "OK $m"
                        history.add("user" to text)
                        history.add("model" to out)
                        while (history.size > 12) history.removeAt(0)
                        return@withContext parse(out)
                    }
                    last = r
                    continue
                }
                last = r
                if (r.code == 400 || r.code == 401 || r.code == 403) break // masalah kunci/permintaan, model lain tidak membantu
            }
            failure(last, tried)
        } catch (e: Exception) {
            lastStatus = "ERR jaringan ${e.javaClass.simpleName}"
            Reply("Aku tidak bisa terhubung ke internet.", emotion = "sad", ok = false)
        }
    }

    private fun failure(r: Http?, model: String): Reply {
        val code = r?.code ?: -1
        val msg = r?.message ?: ""
        lastStatus = "ERR $code $model ${msg.take(90)}"
        val say = when {
            (code == 400 && msg.contains("API key", true)) || code == 401 || code == 403 ->
                "Kunci API Gemini ditolak. Cek kunci di pengaturan."
            code == 404 -> "Model Gemini tidak tersedia untuk kunci ini."
            code == 429 -> "Kuota Gemini gratis lagi habis. Coba lagi sebentar ya."
            code in 200..299 -> "Gemini tidak memberi jawaban, coba tanya yang lain."
            else -> "Gemini sedang error, kode $code."
        }
        return Reply(say, emotion = if (code == 429) "sleepy" else "sad", ok = false)
    }

    private fun parse(raw: String): Reply {
        val clean = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return try {
            val o = JSONObject(clean)
            Reply(
                o.optString("say", "").ifBlank { "Hmm." },
                o.optString("action", "none"),
                o.optString("emotion", "neutral")
            )
        } catch (e: Exception) {
            Reply(clean.take(200))
        }
    }
}
