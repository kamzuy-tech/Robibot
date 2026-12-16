package com.robi.bot

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Klien Gemini (REST, tier gratis Google AI Studio). Tanpa library tambahan. */
class GeminiClient(private val st: Settings) {

    data class Reply(val say: String, val action: String = "none", val emotion: String = "neutral")

    private val history = ArrayList<Pair<String, String>>() // (role, teks)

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

    suspend fun ask(text: String, jpeg: ByteArray? = null): Reply = withContext(Dispatchers.IO) {
        if (st.apiKey.isBlank()) {
            return@withContext Reply(
                "Kunci API Gemini belum diisi. Tahan layar lama, lalu buka pengaturan.",
                emotion = "sad"
            )
        }
        try {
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

            val gen = JSONObject()
                .put("responseMimeType", "application/json")
                .put("temperature", 0.8)
                .put("maxOutputTokens", 400)
            if (st.model.contains("2.5") && st.model.contains("flash")) {
                gen.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            }
            val body = JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt())))
                )
                .put("contents", contents)
                .put("generationConfig", gen)

            val conn = URL(
                "https://generativelanguage.googleapis.com/v1beta/models/${st.model}:generateContent"
            ).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 25_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", st.apiKey)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }

            val code = conn.responseCode
            val resp = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()

            if (code == 429) {
                return@withContext Reply("Kuota Gemini gratis lagi habis. Coba lagi sebentar ya.", emotion = "sleepy")
            }
            if (code == 400 || code == 403) {
                return@withContext Reply("Kunci atau model Gemini ditolak. Cek pengaturan.", emotion = "sad")
            }
            if (code !in 200..299) {
                return@withContext Reply("Gemini sedang error, kode $code.", emotion = "sad")
            }

            val out = JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
            val reply = parse(out)
            history.add("user" to text)
            history.add("model" to out)
            while (history.size > 12) history.removeAt(0)
            reply
        } catch (e: JSONException) {
            Reply("Aku bingung menjawabnya, coba tanya lagi.", emotion = "thinking")
        } catch (e: Exception) {
            Reply("Aku tidak bisa terhubung ke internet.", emotion = "sad")
        }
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
        } catch (e: JSONException) {
            Reply(clean.take(200))
        }
    }
}
