package com.itszain.skydroid.ui

import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Thin wrapper around Android's SpeechRecognizer (Arabic first, partial results on).
 * Must be created and driven from the main thread.
 */
class VoiceInput(
    private val activity: ComponentActivity,
    private val listener: Listener
) : RecognitionListener {

    interface Listener {
        fun onListeningChanged(listening: Boolean)
        fun onPartial(text: String)
        fun onResult(text: String)
        fun onVoiceError(message: String)
    }

    private var recognizer: SpeechRecognizer? = null
    private var active = false

    fun isAvailable(): Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(activity)
    } catch (_: Throwable) {
        false
    }

    fun start() {
        cancelInternal()
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(activity).also {
            it.setRecognitionListener(this)
            recognizer = it
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-SA")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, activity.packageName)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
        }
        active = true
        r.startListening(intent)
        listener.onListeningChanged(true)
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
            try {
                recognizer?.cancel()
            } catch (_: Throwable) {
                // ignore
            }
            listener.onListeningChanged(false)
        }
    }

    override fun onReadyForSpeech(params: Bundle?) = Unit
    override fun onBeginningOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    override fun onEndOfSpeech() {
        if (active) {
            active = false
            listener.onListeningChanged(false)
        }
    }

    override fun onError(error: Int) {
        active = false
        listener.onListeningChanged(false)
        listener.onVoiceError(mapError(error))
    }

    override fun onResults(results: Bundle?) {
        active = false
        listener.onListeningChanged(false)
        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            listener.onResult(text)
        } else {
            listener.onVoiceError("لم أفهم الكلام، حاول مرة أخرى.")
        }
    }

    override fun onPartialResults(partialResults: Bundle?) {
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

/** Compose-friendly state holder bridging SpeechRecognizer callbacks to the UI. */
class VoiceBridge(private val activity: ComponentActivity) : VoiceInput.Listener {
    var listening by mutableStateOf(false)
        private set
    var partial by mutableStateOf("")
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** Invoked on the main thread with the final recognized text. */
    var onFinalText: (String) -> Unit = {}

    private val input = VoiceInput(activity, this)

    fun isAvailable(): Boolean = input.isAvailable()

    fun start() {
        error = null
        partial = ""
        if (!input.isAvailable()) {
            error = "خدمة التعرف على الصوت غير متاحة على هذا الجهاز. استخدم الكتابة."
            return
        }
        try {
            input.start()
        } catch (_: Throwable) {
            listening = false
            error = "تعذّر بدء الاستماع للميكروفون."
        }
    }

    fun stop() {
        input.stop()
    }

    fun destroy() {
        input.destroy()
    }

    fun setError(message: String) {
        error = message
    }

    override fun onListeningChanged(listening: Boolean) {
        this.listening = listening
        if (listening) error = null
    }

    override fun onPartial(text: String) {
        partial = text
        error = null
    }

    override fun onResult(text: String) {
        listening = false
        partial = ""
        onFinalText(text)
    }

    override fun onVoiceError(message: String) {
        listening = false
        partial = ""
        error = message
    }
}
