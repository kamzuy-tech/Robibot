package com.robi.bot

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Mikrofon (SpeechRecognizer) + speaker (TextToSpeech), bahasa Indonesia. Semua dipanggil di main thread. */
class VoiceController(
    private val ctx: Context,
    private val onHeard: (String) -> Unit,
    private val onState: (Boolean) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var rec: SpeechRecognizer? = null
    private var listening = false
    private var speaking = false
    private var pendingDone: (() -> Unit)? = null
    private var ttsFailed = false
    private var watchdog: Runnable? = null

    /** Status mesin suara untuk ditampilkan di HUD. */
    @Volatile var ttsNote = "memuat"

    /** true = terus mendengarkan (mode wake word) */
    var continuous = false

    fun init() {
        tts = TextToSpeech(ctx) { status ->
            if (status != TextToSpeech.SUCCESS) {
                ttsFailed = true
                ttsNote = "TTS gagal"
            } else {
                val t = tts ?: return@TextToSpeech
                val r = t.setLanguage(Locale("id", "ID"))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    ttsNote = "tanpa suara ID"
                    t.setLanguage(Locale.getDefault())
                } else {
                    ttsNote = "ok"
                }
                t.setPitch(1.2f)
                t.setSpeechRate(1.05f)
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { main.post { finishSpeaking() } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { main.post { finishSpeaking() } }
                })
                ttsReady = true
            }
        }
    }

    private fun finishSpeaking() {
        watchdog?.let { main.removeCallbacks(it) }
        watchdog = null
        speaking = false
        val d = pendingDone
        pendingDone = null
        d?.invoke()
        if (continuous) startListening(350)
    }

    fun speak(text: String, done: (() -> Unit)? = null) {
        main.post { speakNow(text, done, 0) }
    }

    private fun speakNow(text: String, done: (() -> Unit)?, tries: Int) {
        stopListeningInternal()
        val t = tts
        if (!ttsReady || t == null) {
            // mesin suara belum siap: tunggu sebentar, jangan langsung dilewati
            if (!ttsFailed && tries < 8) {
                main.postDelayed({ speakNow(text, done, tries + 1) }, 400)
                return
            }
            // tanpa suara: tetap selesaikan alur
            main.postDelayed({ done?.invoke(); if (continuous) startListening(350) }, 1200)
            return
        }
        speaking = true
        pendingDone = done
        // pengaman: jika TTS tidak pernah melapor selesai, jangan biarkan robot "bisu" selamanya
        watchdog?.let { main.removeCallbacks(it) }
        val w = Runnable { if (speaking) finishSpeaking() }
        watchdog = w
        main.postDelayed(w, 4000L + text.length * 90L)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u" + System.nanoTime())
    }

    fun startListening(delayMs: Long = 0) {
        main.postDelayed({ startNow() }, delayMs)
    }

    private fun startNow() {
        if (speaking || listening) return
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) return
        val r = rec ?: SpeechRecognizer.createSpeechRecognizer(ctx).also {
            it.setRecognitionListener(listener)
            rec = it
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        try {
            listening = true
            onState(true)
            r.startListening(i)
        } catch (e: Exception) {
            listening = false
            onState(false)
        }
    }

    private fun stopListeningInternal() {
        if (listening) {
            try { rec?.cancel() } catch (e: Exception) { }
            listening = false
            onState(false)
        }
    }

    fun stopListening() {
        continuous = false
        main.post { stopListeningInternal() }
    }

    fun shutdown() {
        continuous = false
        try { rec?.destroy() } catch (e: Exception) { }
        rec = null
        tts?.stop()
        tts?.shutdown()
        tts = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(p: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(v: Float) {}
        override fun onBufferReceived(b: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(b: Bundle?) {}
        override fun onEvent(t: Int, b: Bundle?) {}

        override fun onResults(b: Bundle?) {
            listening = false
            onState(false)
            val text = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!text.isNullOrBlank()) onHeard(text)
            if (continuous && !speaking) startListening(300)
        }

        override fun onError(code: Int) {
            listening = false
            onState(false)
            when (code) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> continuous = false
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    try { rec?.destroy() } catch (e: Exception) { }
                    rec = null
                    if (continuous) startListening(1000)
                }
                else -> if (continuous && !speaking) startListening(
                    if (code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) 200 else 1000
                )
            }
        }
    }
}
