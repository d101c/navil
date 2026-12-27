package com.bandnav.android.service

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Lazy TTS wrapper that drops prompts arriving before engine initialization completes. */
class VoiceGuidanceService(context: Context) {
    private val appContext = context.applicationContext
    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var ready = false
    @Volatile
    private var initializing = false

    fun speak(text: String) {
        if (text.isBlank()) return
        ensureInitialized()
        if (!ready) return
        runCatching {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "navil_tts_${System.nanoTime()}")
        }
    }

    fun stop() {
        runCatching {
            tts?.stop()
        }
    }

    fun shutdown() {
        ready = false
        initializing = false
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }

    private fun ensureInitialized() {
        if (tts != null || initializing) return
        synchronized(this) {
            if (tts != null || initializing) return
            initializing = true
            tts = TextToSpeech(appContext) { status ->
                initializing = false
                if (status != TextToSpeech.SUCCESS) {
                    ready = false
                    return@TextToSpeech
                }
                val engine = tts ?: return@TextToSpeech
                val defaultLang = engine.setLanguage(Locale.getDefault())
                if (
                    defaultLang == TextToSpeech.LANG_MISSING_DATA ||
                    defaultLang == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    engine.setLanguage(Locale.US)
                }
                ready = true
            }
        }
    }
}
