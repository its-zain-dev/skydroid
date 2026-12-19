package com.itszain.skydroid.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.itszain.skydroid.audio.SpeechAudio
import com.itszain.skydroid.core.Prefs
import com.itszain.skydroid.core.SkyCore
import com.itszain.skydroid.service.VoiceService

/**
 * Tuned wrapper around Android's SpeechRecognizer (partial results on, aggressive silence
 * thresholds, plus a local partial-finalize watchdog so Google Speech Services never stalls
 * for 15-20 seconds before emitting a result).
 *
 * Used as the fallback / optional offline-friendly engine inside [VoiceService].
 * Must be created and driven from the main thread.
 */
class VoiceInput(
    private val context: Context,
    private val listener: Listener,
    private val languageProvider: () -> String = { Prefs.STT_LANG_AUTO }
) : RecognitionListener {

    interface Listener {
        fun onListeningChanged(listening: Boolean)
        fun onSpeechStarted()
        fun onMicLevel(level: Float) {}
        fun onPartial(text: String)
        fun onResult(text: String)
        fun onVoiceError(message: String, transient: Boolean)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var destroyed = false
    private var ignoreClientError = false
    private var lastPartial = ""
    private var resultDelivered = false

    private val partialFinalize = Runnable {
        if (destroyed || resultDelivered) return@Runnable
        val text = lastPartial.trim()
        if (text.isEmpty()) return@Runnable
        resultDelivered = true
        lastPartial = ""
        cancelInternal()
        listener.onResult(text)
    }

    fun isAvailable(): Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(context)
    } catch (_: Throwable) {
        false
    }

    fun start() {
        clearFinalizeTimer()
        lastPartial = ""
        resultDelivered = false
        cancelInternal()
        destroyed = false
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
            it.setRecognitionListener(this)
            recognizer = it
        }
        val lang = languageProvider().trim()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            if (lang.isNotBlank() && !lang.equals(Prefs.STT_LANG_AUTO, ignoreCase = true)) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            // Shorten trailing-silence wait to avoid multi-second end-of-speech hangs.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 700L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 650L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 850L)
        }
        active = true
        try {
            r.startListening(intent)
            listener.onListeningChanged(true)
        } catch (_: Throwable) {
            active = false
            listener.onListeningChanged(false)
            listener.onVoiceError("تعذّر بدء الاستماع للميكروفون.", true)
        }
    }

    fun stop() {
        clearFinalizeTimer()
        if (!active) return
        try {
            recognizer?.stopListening()
        } catch (_: Throwable) {
            cancelInternal()
        }
    }

    fun destroy() {
        destroyed = true
        ignoreClientError = false
        clearFinalizeTimer()
        lastPartial = ""
        cancelInternal()
        try {
            recognizer?.destroy()
        } catch (_: Throwable) {
            // ignore
        }
        recognizer = null
    }

    private fun clearFinalizeTimer() {
        handler.removeCallbacks(partialFinalize)
    }

    private fun cancelInternal() {
        if (active) {
            active = false
            // cancel() may deliver a late ERROR_CLIENT; ignore it unless a fresh session
            // has already reported ready.
            ignoreClientError = true
            try {
                recognizer?.cancel()
            } catch (_: Throwable) {
                // ignore
            }
            listener.onListeningChanged(false)
        }
    }

    override fun onReadyForSpeech(params: Bundle?) {
        ignoreClientError = false
    }

    override fun onBeginningOfSpeech() {
        if (destroyed) return
        listener.onSpeechStarted()
    }

    override fun onRmsChanged(rmsdB: Float) {
        if (destroyed) return
        val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        listener.onMicLevel(level)
    }

    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    override fun onEndOfSpeech() {
        if (destroyed) return
        if (active) {
            active = false
            listener.onListeningChanged(false)
        }
        // If Google hangs after end-of-speech, flush the latest partial promptly instead of waiting 20 s.
        if (!resultDelivered && lastPartial.isNotBlank()) {
            clearFinalizeTimer()
            handler.postDelayed(partialFinalize, 650L)
        }
    }

    override fun onError(error: Int) {
        if (destroyed) return
        clearFinalizeTimer()
        if (error == SpeechRecognizer.ERROR_CLIENT && ignoreClientError) {
            ignoreClientError = false
            return
        }
        if (resultDelivered) return
        // If we already captured clear partial speech and only timed out waiting for final, deliver it!
        if ((error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) && lastPartial.isNotBlank()
        ) {
            val text = lastPartial.trim()
            lastPartial = ""
            resultDelivered = true
            active = false
            listener.onListeningChanged(false)
            listener.onResult(text)
            return
        }
        val wasActive = active
        active = false
        if (wasActive) listener.onListeningChanged(false)
        val transient = error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
        listener.onVoiceError(mapError(error), transient)
    }

    override fun onResults(results: Bundle?) {
        if (destroyed || resultDelivered) return
        clearFinalizeTimer()
        val wasActive = active
        active = false
        if (wasActive) listener.onListeningChanged(false)
        val raw = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()
        val text = SpeechAudio.cleanTranscript(raw).ifBlank { lastPartial.trim() }
        lastPartial = ""
        if (text.isNotEmpty()) {
            resultDelivered = true
            listener.onResult(text)
        } else {
            listener.onVoiceError("لم أفهم الكلام، حاول مرة أخرى.", true)
        }
    }

    override fun onPartialResults(partialResults: Bundle?) {
        if (destroyed || resultDelivered) return
        val raw = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()
        val text = SpeechAudio.cleanTranscript(raw)
        if (text.isNotEmpty()) {
            lastPartial = text
            listener.onPartial(text)
            // Fast local finalizer: if no new partial arrives for 1.15 s, treat the utterance
            // as done so the user never waits 15-20 s for Android's recognizer to close it.
            clearFinalizeTimer()
            handler.postDelayed(partialFinalize, PARTIAL_IDLE_FINALIZE_MS)
        }
    }

    private fun mapError(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "لم أفهم الكلام، حاول مرة أخرى."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "إذن الميكروفون مطلوب للأوامر الصوتية."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS ->
            "تعذّر الاتصال بخدمة التعرف على الصوت. تحقق من الإنترنت."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            "خدمة التعرف على الصوت مشغولة، حاول بعد لحظة."
        SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_CLIENT ->
            "تعذّر تشغيل الميكروفون. حاول مرة أخرى."
        else -> "التعرف على الصوت غير متاح حالياً. استخدم الكتابة."
    }

    companion object {
        private const val PARTIAL_IDLE_FINALIZE_MS = 1150L
    }
}

/**
 * Compose-facing commands for the always-on voice conversation. The actual recognizer and
 * its live state live in [VoiceService] / [SkyCore.voice], so the conversation survives
 * switching apps and closing the panel.
 */
class VoiceBridge(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = Prefs(appContext)

    fun isAvailable(): Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(appContext)
    } catch (_: Throwable) {
        false
    }

    fun start() {
        if (SkyCore.controller == null) {
            fail("فعّل خدمة SkyDroid من إعدادات إمكانية الوصول أولاً.")
            return
        }
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail("إذن الميكروفون مطلوب للأوامر الصوتية.")
            return
        }
        val needsAndroid = prefs.sttEngine == Prefs.STT_ANDROID || prefs.apiKey.isBlank()
        if (needsAndroid && !isAvailable()) {
            fail("خدمة التعرف على الصوت غير متاحة على هذا الجهاز. أضف مفتاح Gemini API لاستخدام الوضع السريع.")
            return
        }
        prefs.voiceEnabled = true
        VoiceService.start(appContext)
    }

    fun stop() {
        prefs.voiceEnabled = false
        VoiceService.stop(appContext)
    }

    /** The service owns the recognizer and survives the activity, so there is nothing to free here. */
    fun destroy() = Unit

    fun fail(message: String) {
        SkyCore.updateVoice { it.copy(error = message) }
    }
}
