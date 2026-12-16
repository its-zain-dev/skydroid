package com.itszain.skydroid.audio

import android.content.Context
import android.speech.tts.TextToSpeech
import com.itszain.skydroid.core.Prefs
import java.util.Locale

/** Short spoken status updates (Arabic when available), like Skydive's voice feedback. */
class TtsSpeaker(context: Context) {
    private var ready = false
    private var tts: TextToSpeech? = null
    private val pending = ArrayDeque<String>()

    init {
        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    try {
                        val res = tts?.setLanguage(Locale("ar"))
                        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                            tts?.setLanguage(Locale.getDefault())
                        }
                        tts?.setSpeechRate(1.08f)
                    } catch (_: Throwable) {
                        // keep default language
                    }
                    while (pending.isNotEmpty()) speakNow(pending.removeFirst())
                }
            }
        } catch (_: Throwable) {
            tts = null
        }
    }

    fun speak(prefs: Prefs, text: String) {
        if (!prefs.voiceReplies || text.isBlank()) return
        if (ready) speakNow(text) else {
            if (pending.size < 3) pending.addLast(text)
        }
    }

    private fun speakNow(text: String) {
        try {
            tts?.stop()
            tts?.speak(text.take(220), TextToSpeech.QUEUE_FLUSH, null, "skydroid-tts")
        } catch (_: Throwable) {
            // ignore TTS failures
        }
    }

    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Throwable) {
            // ignore
        }
        tts = null
        ready = false
    }
}
