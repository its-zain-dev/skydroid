package com.itszain.skydroid.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.itszain.skydroid.core.Prefs
import com.itszain.skydroid.core.SkyCore
import com.itszain.skydroid.service.VoiceService

/**
 * Thin wrapper around Android's SpeechRecognizer (Arabic first, partial results on).
 * Used by the foreground [VoiceService] so the conversation keeps listening while the
 * user is in other apps. Must be created and driven from the main thread.
 */
class VoiceInput(
    private val context: Context,
    private val listener: Listener
) : RecognitionListener {

    interface Listener {
        fun onListeningChanged(listening: Boolean)
        fun onSpeechStarted()
        fun onPartial(text: String)
        fun onResult(text: String)
        fun onVoiceError(message: String, transient: Boolean)
    }

    private var recognizer: SpeechRecognizer? = null
    private var active = false
    private var destroyed = false
    private var ignoreClientError = false

    fun isAvailable(): Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(context)
    } catch (_: Throwable) {
        false
    }

    fun start() {
        cancelInternal()
        destroyed = false
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
            it.setRecognitionListener(this)
            recognizer = it
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-SA")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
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
        cancelInternal()
        try {
            recognizer?.destroy()
        } catch (_: Throwable) {
            // ignore
        }
        recognizer = null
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
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    override fun onEndOfSpeech() {
        if (destroyed) return
        if (active) {
            active = false
            listener.onListeningChanged(false)
        }
    }

    override fun onError(error: Int) {
        if (destroyed) return
        if (error == SpeechRecognizer.ERROR_CLIENT && ignoreClientError) {
            ignoreClientError = false
            return
        }
        val wasActive = active
        active = false
        if (wasActive) listener.onListeningChanged(false)
        val transient = error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
        listener.onVoiceError(mapError(error), transient)
    }

    override fun onResults(results: Bundle?) {
        if (destroyed) return
        val wasActive = active
        active = false
        if (wasActive) listener.onListeningChanged(false)
        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            listener.onResult(text)
        } else {
            listener.onVoiceError("لم أفهم الكلام، حاول مرة أخرى.", true)
        }
    }

    override fun onPartialResults(partialResults: Bundle?) {
        if (destroyed) return
        val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()
        if (text.isNotEmpty()) listener.onPartial(text)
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
        if (!isAvailable()) {
            fail("خدمة التعرف على الصوت غير متاحة على هذا الجهاز. استخدم الكتابة.")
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
