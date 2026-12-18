package com.itszain.skydroid.audio

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.os.SystemClock
import com.itszain.skydroid.core.Prefs
import com.itszain.skydroid.core.SkyCore
import java.util.Locale

/**
 * Short spoken status updates (Arabic when available), like Skydive's voice feedback.
 * Speaking state is mirrored into [SkyCore] so the voice service can interrupt the agent
 * when the user starts talking (barge-in) and ignore its own echo.
 */
class TtsSpeaker(context: Context) {
    private var ready = false
    private var tts: TextToSpeech? = null
    private val pending = ArrayDeque<String>()

    @Volatile
    private var currentUtteranceId: String? = null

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
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {
                                if (utteranceId != null && utteranceId == currentUtteranceId) {
                                    SkyCore.setAgentSpeaking(true)
                                }
                            }

                            override fun onDone(utteranceId: String?) = finish(utteranceId)

                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) = finish(utteranceId)
                        })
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

    private fun finish(utteranceId: String?) {
        // Ignore stale callbacks from an utterance that was already replaced or stopped.
        if (utteranceId == currentUtteranceId) {
            currentUtteranceId = null
            SkyCore.setAgentSpeaking(false)
        }
    }

    fun speak(prefs: Prefs, text: String) {
        if (!prefs.voiceReplies || text.isBlank()) return
        if (ready) speakNow(text) else {
            if (pending.size < 3) pending.addLast(text)
        }
    }

    private fun speakNow(text: String) {
        val spoken = text.take(220)
        val id = "skydroid-tts-${SystemClock.elapsedRealtime()}"
        currentUtteranceId = id
        SkyCore.setAgentSpeech(spoken)
        try {
            tts?.stop()
            val result = tts?.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, id)
            if (result != TextToSpeech.SUCCESS) {
                currentUtteranceId = null
                SkyCore.setAgentSpeaking(false)
            }
        } catch (_: Throwable) {
            currentUtteranceId = null
            SkyCore.setAgentSpeaking(false)
        }
    }

    /** Barge-in: stop talking right now and forget queued lines. */
    fun stop() {
        pending.clear()
        currentUtteranceId = null
        SkyCore.setAgentSpeaking(false)
        try {
            tts?.stop()
        } catch (_: Throwable) {
            // ignore
        }
    }

    fun shutdown() {
        pending.clear()
        currentUtteranceId = null
        SkyCore.setAgentSpeaking(false)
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
