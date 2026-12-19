package com.itszain.skydroid.audio

import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.itszain.skydroid.api.GeminiThinking
import com.itszain.skydroid.api.SkyHttp
import com.itszain.skydroid.api.SkyJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Common event interface emitted by both Gemini streaming STT backends to [VoiceService].
 * All callbacks are delivered on the main thread.
 */
interface SttSessionListener {
    fun onReady(backendLabel: String)
    fun onMicLevel(level: Float)
    fun onPartial(text: String)
    fun onFinal(text: String)
    /**
     * Called when the backend fails. If [fatalForModel] is true, the caller should fall back
     * to a different STT engine immediately (e.g. Live -> Flash -> Android).
     */
    fun onError(message: String, transient: Boolean, fatalForModel: Boolean = false)
}

/**
 * Ultra-low-latency streaming speech-to-text backed by `gemini-transcribe-live-1` over the
 * Gemini Live `BidiGenerateContent` WebSocket (same bidirectional protocol as Freefall's
 * `providers/gemini_live.py`).
 *
 * Emits sub-second interim transcripts while the user is still speaking and closes turns in
 * ~450 ms of silence instead of Android SpeechRecognizer's multi-second stalls.
 */
class GeminiLiveTranscriber(
    private val apiKey: String,
    private val model: String,
    private val languageCode: String,
    private val customVocabulary: List<String>,
    private val listener: SttSessionListener
) {
    private val main = Handler(Looper.getMainLooper())
    private val active = AtomicBoolean(false)
    private val setupDone = AtomicBoolean(false)
    private val receivedAnyTranscript = AtomicBoolean(false)

    private var socket: WebSocket? = null
    private var recorder: PcmMicRecorder? = null
    private var reconnectRunnable: Runnable? = null
    @Volatile
    private var setupTimeout: Runnable? = null
    private var lastInterim = ""
    private var turnText = StringBuilder()
    private var reconnectAttempts = 0
    private var lastLevelSentAt = 0L
    /** Raw PCM accumulated on the recorder thread until ~100 ms is ready to send. */
    @Volatile
    private var pendingAudio = ByteArray(0)

    private val wsClient by lazy {
        SkyHttp.client.newBuilder()
            // The inherited 70s call timeout would kill the long-lived Live WebSocket.
            .callTimeout(0L, TimeUnit.MILLISECONDS)
            .readTimeout(0L, TimeUnit.MILLISECONDS)
            .pingInterval(20L, TimeUnit.SECONDS)
            .build()
    }

    fun start() {
        if (!active.compareAndSet(false, true)) return
        reconnectAttempts = 0
        connectSocket()
        if (recorder == null) {
            recorder = PcmMicRecorder(
                onChunk = { chunk -> handleMicChunk(chunk) },
                onError = { msg -> main.post { if (active.get()) listener.onError(msg, transient = false) } }
            )
            if (recorder?.start() != true) {
                active.set(false)
                closeSocket()
            }
        }
    }

    fun stop() {
        active.set(false)
        setupDone.set(false)
        disarmSetupTimeout()
        reconnectRunnable?.let { main.removeCallbacks(it) }
        reconnectRunnable = null
        pendingAudio = ByteArray(0)
        recorder?.stop()
        recorder = null
        closeSocket()
    }

    private fun connectSocket() {
        if (!active.get()) return
        setupDone.set(false)
        pendingAudio = ByteArray(0)
        lastInterim = ""
        turnText.clear()
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$encodedKey"
        val request = Request.Builder().url(url).build()
        val ws = wsClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!active.get() || socket !== webSocket) {
                    webSocket.close(1000, "stale")
                    return
                }
                webSocket.send(buildSetupPayload())
                armSetupTimeout(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!active.get() || socket !== webSocket) return
                handleServerMessage(text)
            }

            // The Live API sends most server messages as binary WebSocket frames containing
            // UTF-8 JSON. OkHttp routes those to the ByteString overload, not String.
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!active.get() || socket !== webSocket) return
                handleServerMessage(bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!active.get() || socket !== webSocket) return
                disarmSetupTimeout()
                setupDone.set(false)
                // Flush any interim text that never got a final event before close.
                flushInterimIfNeeded()
                val modelUnsupported = !receivedAnyTranscript.get() && (code == 1007 || code == 1008 || code == 1003)
                if (modelUnsupported) {
                    main.post {
                        if (active.get()) {
                            stop()
                            listener.onError(
                                "نموذج البث المباشر غير متاح — جارٍ التحويل للوضع السريع.",
                                transient = true,
                                fatalForModel = true
                            )
                        }
                    }
                    return
                }
                scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!active.get() || socket !== webSocket) return
                disarmSetupTimeout()
                setupDone.set(false)
                flushInterimIfNeeded()
                val code = response?.code ?: 0
                val fatalForModel = code == 400 || code == 404 || (!receivedAnyTranscript.get() && reconnectAttempts >= 1)
                if (fatalForModel) {
                    main.post {
                        if (active.get()) {
                            stop()
                            listener.onError(
                                "تعذّر استخدام Gemini Live STT — جارٍ التبديل للبديل السريع.",
                                transient = true,
                                fatalForModel = true
                            )
                        }
                    }
                    return
                }
                if (code == 401 || code == 403) {
                    main.post {
                        if (active.get()) {
                            stop()
                            listener.onError(
                                "مفتاح Gemini API لا يملك صلاحية للبث المباشر.",
                                transient = true,
                                fatalForModel = true
                            )
                        }
                    }
                    return
                }
                scheduleReconnect()
            }
        })
        socket = ws
    }

    private fun closeSocket() {
        disarmSetupTimeout()
        val ws = socket ?: return
        socket = null
        try {
            ws.close(1000, "done")
        } catch (_: Throwable) {
            try { ws.cancel() } catch (_: Throwable) {}
        }
    }

    private fun armSetupTimeout(webSocket: WebSocket) {
        disarmSetupTimeout()
        val r = Runnable {
            setupTimeout = null
            if (active.get() && socket === webSocket && !setupDone.get()) {
                // No setupComplete: cancel the socket so onFailure retries/falls back quickly
                // instead of sitting silent until the server's 120-second idle timeout.
                try { webSocket.cancel() } catch (_: Throwable) {}
            }
        }
        setupTimeout = r
        main.postDelayed(r, SETUP_TIMEOUT_MS)
    }

    private fun disarmSetupTimeout() {
        setupTimeout?.let { main.removeCallbacks(it) }
        setupTimeout = null
    }

    private fun scheduleReconnect() {
        if (!active.get()) return
        reconnectAttempts++
        if (reconnectAttempts > 4) {
            main.post {
                if (active.get()) {
                    stop()
                    listener.onError(
                        "انقطع اتصال الصوت المباشر — جارٍ التحويل للوضع البديل.",
                        transient = true,
                        fatalForModel = true
                    )
                }
            }
            return
        }
        val delayMs = minOf(3000L, 450L * reconnectAttempts)
        reconnectRunnable?.let { main.removeCallbacks(it) }
        val r = Runnable {
            reconnectRunnable = null
            if (active.get()) connectSocket()
        }
        reconnectRunnable = r
        main.postDelayed(r, delayMs)
    }

    private fun handleMicChunk(chunk: ByteArray) {
        if (!active.get()) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastLevelSentAt >= 55L) {
            lastLevelSentAt = now
            val level = SpeechAudio.micLevelFromDbfs(SpeechAudio.rmsDbfs(chunk))
            main.post { if (active.get()) listener.onMicLevel(level) }
        }
        val ws = socket
        if (ws == null || !setupDone.get()) {
            pendingAudio = ByteArray(0)
            return
        }
        if (chunk.isNotEmpty()) pendingAudio += chunk
        // ~100 ms PCM batches are the Live API's recommended input cadence.
        if (pendingAudio.size < AUDIO_BATCH_BYTES) return
        val pcm = pendingAudio
        pendingAudio = ByteArray(0)
        val b64 = Base64.encodeToString(pcm, Base64.NO_WRAP)
        val msg = GeminiSttWire.liveAudioPayload(b64)
        try {
            ws.send(msg)
        } catch (_: Throwable) {
            // onFailure / onClosed will reconnect or fall back.
        }
    }

    private fun buildSetupPayload(): String =
        GeminiSttWire.liveSetupPayload(model, languageCode, customVocabulary)

    private fun handleServerMessage(raw: String) {
        val root = try {
            SkyJson.parseToJsonElement(raw).jsonObject
        } catch (_: Throwable) {
            return
        }
        if (root.containsKey("setupComplete")) {
            disarmSetupTimeout()
            setupDone.set(true)
            reconnectAttempts = 0
            main.post { if (active.get()) listener.onReady("Gemini Live") }
            return
        }
        if (root.containsKey("goAway")) {
            // Proactive reconnect before the server closes the 10-minute session.
            closeSocket()
            scheduleReconnect()
            return
        }
        (root["error"] as? JsonObject)?.let { err ->
            val msg = (err["message"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val status = (err["status"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val fatal = !receivedAnyTranscript.get() ||
                status.contains("NOT_FOUND", true) ||
                status.contains("INVALID_ARGUMENT", true) ||
                msg.contains("model", true)
            main.post {
                if (active.get()) {
                    if (fatal) stop()
                    listener.onError("خطأ Gemini Live STT", transient = true, fatalForModel = fatal)
                }
            }
            return
        }

        val sc = root["serverContent"] as? JsonObject ?: return

        // 1. Interim partial transcript while user is speaking.
        val interim = (sc["interimInputTranscription"] as? JsonObject)
            ?.get("text")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        if (interim.isNotBlank()) {
            val cleaned = SpeechAudio.cleanTranscript(interim)
            if (cleaned.isNotEmpty()) {
                receivedAnyTranscript.set(true)
                lastInterim = cleaned
                main.post { if (active.get()) listener.onPartial(cleaned) }
            }
        }

        // 2. Finalized input transcription chunk.
        val inputTx = sc["inputTranscription"] as? JsonObject
        val inputText = inputTx?.get("text")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        if (inputText.isNotBlank()) {
            val cleaned = SpeechAudio.cleanTranscript(inputText)
            if (cleaned.isNotEmpty()) {
                receivedAnyTranscript.set(true)
                lastInterim = ""
                turnText.clear()
                main.post { if (active.get()) listener.onFinal(cleaned) }
            }
            return
        }

        // 3. Fallback: some versions emit text deltas in modelTurn.parts on turnComplete.
        val parts = ((sc["modelTurn"] as? JsonObject)?.get("parts") as? JsonArray)
        if (parts != null) {
            for (el in parts) {
                val obj = el as? JsonObject ?: continue
                if ((obj["thought"] as? JsonPrimitive)?.contentOrNull == "true") continue
                val t = (obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (t.isNotEmpty()) turnText.append(t)
            }
            val current = SpeechAudio.cleanTranscript(turnText.toString())
            if (current.isNotEmpty()) {
                receivedAnyTranscript.set(true)
                lastInterim = current
                main.post { if (active.get()) listener.onPartial(current) }
            }
        }

        val turnComplete = (sc["turnComplete"] as? JsonPrimitive)?.contentOrNull == "true"
        if (turnComplete && turnText.isNotEmpty()) {
            val finalCleaned = SpeechAudio.cleanTranscript(turnText.toString())
            turnText.clear()
            lastInterim = ""
            if (finalCleaned.isNotEmpty()) {
                main.post { if (active.get()) listener.onFinal(finalCleaned) }
            }
        }
    }

    private fun flushInterimIfNeeded() {
        val pending = lastInterim
        lastInterim = ""
        turnText.clear()
        if (pending.isNotBlank()) {
            main.post { if (active.get()) listener.onFinal(pending) }
        }
    }

    private companion object {
        const val SETUP_TIMEOUT_MS = 8000L
        const val AUDIO_BATCH_BYTES = (SpeechAudio.DEFAULT_RATE * 2) / 10
    }
}

/**
 * Freefall-style fast VAD + early-pause transcription backed by `generateContent` with inline
 * 16 kHz mono WAV audio (`src/freefall/audio/vad.py` + `early.py` + `stt.py`).
 *
 * Uses [GeminiThinking] for zero/minimal thinking latency and starts transcribing during the
 * trailing 250 ms pause before the 500 ms VAD hangover ends. Only one transcription call runs
 * per utterance (the early snapshot is cancelled on the fly if speech resumes), avoiding the
 * slow pile-up of full growing-utterance requests while the user is still talking.
 */
class GeminiFlashTranscriber(
    private val apiKey: String,
    private val model: String,
    private val languageCode: String,
    private val listener: SttSessionListener
) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicBoolean(false)
    // Sensitive enough for normal/quiet phone speech and never cut speech mid-sentence:
    // the Freefall steady-noise escape is disabled for STT (it truncated softer words
    // after a loud first word). A loud sustained noise still closes via maxUtteranceS.
    private val vad = EnergyVad(
        marginDb = 8.0,
        minDb = -55.0,
        startMs = 90,
        hangoverMs = 500,
        noiseEscapeMs = 0,
        maxUtteranceS = 20.0,
        initialNoiseDb = -65.0
    )
    private val early = EarlySpeechDetector(
        pauseMs = 250,
        marginDb = 8.0,
        minDb = -55.0,
        afterMarginDb = 5.0,
        afterMinDb = -62.0,
        initialNoiseDb = -65.0
    )

    private class EarlySlot {
        @Volatile var valid: Boolean = true
        @Volatile var result: String? = null
        @Volatile var job: Job? = null
        @Volatile var call: Call? = null
    }

    private var recorder: PcmMicRecorder? = null
    @Volatile
    private var currentEarly: EarlySlot? = null
    private var lastLevelSentAt = 0L
    @Volatile
    private var thinkingUnsupported = false

    fun start() {
        if (!active.compareAndSet(false, true)) return
        vad.reset()
        early.reset()
        recorder = PcmMicRecorder(
            onChunk = { chunk -> handleChunk(chunk) },
            onError = { msg -> main.post { if (active.get()) listener.onError(msg, transient = false) } }
        )
        if (recorder?.start() == true) {
            main.post { if (active.get()) listener.onReady("Gemini Flash VAD") }
        } else {
            active.set(false)
        }
    }

    fun stop() {
        active.set(false)
        cancelEarly()
        recorder?.stop()
        recorder = null
        scope.cancel()
    }

    private fun handleChunk(chunk: ByteArray) {
        if (!active.get()) return
        val now = android.os.SystemClock.elapsedRealtime()

        // No partial API calls during speech: they re-upload the whole growing utterance,
        // compete with the early/final call and made Flash VAD feel slow. emitSpeech=false
        // also avoids copying the entire VAD buffer on every 30 ms chunk.
        val events = synchronized(vad) { vad.feed(chunk, emitSpeech = false) }

        if (now - lastLevelSentAt >= 55L) {
            lastLevelSentAt = now
            val level = SpeechAudio.micLevelFromDbfs(vad.lastDbfs)
            main.post { if (active.get()) listener.onMicLevel(level) }
        }

        for (ev in events) {
            when (ev) {
                is VadEvent.Start -> {
                    cancelEarly()
                    early.reset(vad.noiseDb)
                }
                is VadEvent.End -> finalizeUtterance(ev.pcm)
                is VadEvent.Speech -> Unit
            }
        }
        if (vad.isActive) processEarly(chunk)
    }

    private fun processEarly(chunk: ByteArray) {
        when (early.feed(chunk)) {
            EarlySpeechDetector.Action.START_EARLY -> {
                if (currentEarly?.valid == true) return
                val snap = synchronized(vad) { vad.utteranceBytes() }
                if (snap.size < MIN_UTTERANCE_BYTES) return
                cancelEarly()
                val slot = EarlySlot()
                currentEarly = slot
                slot.job = scope.launch {
                    val tx = transcribeSafely(snap) { call ->
                        if (slot.valid) slot.call = call else call.cancel()
                    }
                    if (slot.valid && !tx.isNullOrBlank()) {
                        slot.result = tx
                    }
                }
            }
            EarlySpeechDetector.Action.DISCARD -> cancelEarly()
            EarlySpeechDetector.Action.NONE -> Unit
        }
    }

    private fun cancelEarly() {
        val slot = currentEarly ?: return
        currentEarly = null
        slot.valid = false
        slot.result = null
        slot.job?.cancel()
        slot.call?.cancel()
    }

    private fun finalizeUtterance(pcm: ByteArray) {
        val slot = currentEarly
        currentEarly = null

        if (!SpeechAudio.heardSpeech(pcm)) {
            slot?.let {
                it.valid = false
                it.job?.cancel()
                it.call?.cancel()
            }
            return
        }
        scope.launch {
            var text: String? = null
            if (slot != null && slot.valid) {
                val cached = slot.result
                if (!cached.isNullOrBlank()) {
                    text = cached
                } else {
                    // The early snapshot has had a head start; wait briefly for it instead
                    // of launching a duplicate request, then fall back to the full audio.
                    withTimeoutOrNull(EARLY_WAIT_MS) { slot.job?.join() }
                    if (slot.valid) text = slot.result
                }
            }
            if (text.isNullOrBlank()) {
                slot?.let {
                    it.valid = false
                    it.job?.cancel()
                    it.call?.cancel()
                }
                text = transcribeOrReport(pcm)
            }
            val cleaned = SpeechAudio.cleanTranscript(text.orEmpty())
            if (cleaned.isNotEmpty() && active.get()) {
                main.post { if (active.get()) listener.onFinal(cleaned) }
            }
        }
    }

    private suspend fun transcribeSafely(
        pcm: ByteArray,
        onCall: ((Call) -> Unit)? = null
    ): String? = try {
        val raw = callGeminiStt(pcm, onCall)
        SpeechAudio.cleanTranscript(raw).ifBlank { null }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        null
    }

    private suspend fun transcribeOrReport(pcm: ByteArray): String? = try {
        callGeminiStt(pcm, null)
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: com.itszain.skydroid.api.SkyApiException) {
        val modelProblem = e.statusCode == 404 || e.statusCode == 400
        main.post {
            if (active.get()) listener.onError(e.friendly, transient = true, fatalForModel = modelProblem)
        }
        null
    } catch (_: Throwable) {
        main.post {
            if (active.get()) listener.onError("تعذّر تحويل الصوت لنص. تحقق من الإنترنت.", transient = true)
        }
        null
    }

    private fun callGeminiStt(pcm: ByteArray, onCall: ((Call) -> Unit)?): String {
        val wav = SpeechAudio.pcmToWav(pcm, SpeechAudio.DEFAULT_RATE)
        val b64 = Base64.encodeToString(wav, Base64.NO_WRAP)
        val prompt = GeminiSttWire.flashPrompt(languageCode)
        val thinking = if (thinkingUnsupported) null else GeminiThinking.configFor(model)
        val raw = try {
            SkyHttp.postJson(
                "${SkyHttp.BASE_URL}/models/$model:generateContent",
                apiKey,
                buildRequestBody(b64, prompt, thinking),
                callTimeoutSeconds = STT_TIMEOUT_SECONDS,
                onCall = onCall
            )
        } catch (e: com.itszain.skydroid.api.SkyApiException) {
            if (e.statusCode == 400 && thinking != null) {
                thinkingUnsupported = true
                SkyHttp.postJson(
                    "${SkyHttp.BASE_URL}/models/$model:generateContent",
                    apiKey,
                    buildRequestBody(b64, prompt, null),
                    callTimeoutSeconds = STT_TIMEOUT_SECONDS,
                    onCall = onCall
                )
            } else {
                throw e
            }
        }
        return extractText(raw)
    }

    private fun buildRequestBody(audioB64: String, prompt: String, thinking: JsonObject?): String =
        buildJsonObject {
            putJsonArray("contents") {
                add(buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        add(buildJsonObject {
                            putJsonObject("inlineData") {
                                put("mimeType", "audio/wav")
                                put("data", audioB64)
                            }
                        })
                        add(buildJsonObject { put("text", prompt) })
                    }
                })
            }
            putJsonObject("generationConfig") {
                put("temperature", 0.0)
                put("maxOutputTokens", GeminiThinking.outputBudget(256, thinking))
                if (thinking != null) put("thinkingConfig", thinking)
            }
        }.toString()

    private fun extractText(raw: String): String {
        val root = SkyJson.parseToJsonElement(raw).jsonObject
        val candidates = root["candidates"] as? JsonArray ?: return ""
        val parts = candidates.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts") as? JsonArray ?: return ""
        return parts.joinToString("") { part ->
            val obj = part.jsonObject
            val isThought = (obj["thought"] as? JsonPrimitive)?.contentOrNull == "true"
            if (isThought) "" else (obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        }.trim()
    }

    private companion object {
        const val MIN_UTTERANCE_BYTES = SpeechAudio.DEFAULT_RATE / 5
        const val EARLY_WAIT_MS = 3500L
        const val STT_TIMEOUT_SECONDS = 15L
    }
}
