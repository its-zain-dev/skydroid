package com.itszain.skydroid.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.itszain.skydroid.MainActivity
import com.itszain.skydroid.R
import com.itszain.skydroid.agent.AppRegistry
import com.itszain.skydroid.agent.EagerCommand
import com.itszain.skydroid.agent.EagerVoiceGate
import com.itszain.skydroid.agent.InstantCommands
import com.itszain.skydroid.audio.GeminiFlashTranscriber
import com.itszain.skydroid.audio.GeminiLiveTranscriber
import com.itszain.skydroid.audio.SttSessionListener
import com.itszain.skydroid.core.AgentPhase
import com.itszain.skydroid.core.Prefs
import com.itszain.skydroid.core.SkyCore
import com.itszain.skydroid.ui.VoiceInput

/**
 * Always-on, click-free voice conversation service for SkyDroid.
 *
 * STT backends (chosen automatically when `sttEngine == auto`):
 *  1. `GeminiLiveTranscriber` (`gemini-transcribe-live-1` over WebSocket): sub-second live
 *     interim transcripts and ~450 ms turn finalization;
 *  2. `GeminiFlashTranscriber` (`gemini-3.5-flash-lite` + Freefall `EnergyVad` +
 *     `EarlySpeechDetector`): zero/minimal thinking, starts transcribing during the trailing pause;
 *  3. Tuned Android `SpeechRecognizer` with fast silence thresholds and a 1.15 s local
 *     partial-finalize watchdog (fallback when no API key is configured).
 *
 * Also drives:
 *  - live mic-level updates to the floating bottom circle (`SkyCore.voice`);
 *  - hands-free voice confirmation ("نعم/موافق" or "لا/إلغاء");
 *  - Freefall-style local instant commands (scroll, pages, repeat, back/home/recents, URLs,
 *    system settings, volume, flashlight, ANY installed app) with zero model call;
 *  - eager app/option opening on partial transcripts while the user is still talking;
 *  - barge-in TTS interruption with echo rejection.
 */
class VoiceService : Service(), VoiceInput.Listener, SttSessionListener {

    private enum class ActiveBackend { NONE, GEMINI_LIVE, GEMINI_FLASH, ANDROID }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var input: VoiceInput
    private lateinit var appRegistry: AppRegistry
    private val gate = EagerVoiceGate { target ->
        appRegistry.resolve(target) != null || InstantCommands.matchSystemOption(target) != null
    }

    private var liveStt: GeminiLiveTranscriber? = null
    private var flashStt: GeminiFlashTranscriber? = null
    private var activeBackend = ActiveBackend.NONE
    private var liveDisabledForSession = false
    private var flashDisabledForSession = false

    private var listening = false
    private var wantListening = false
    private var foreground = false
    private var bargedIn = false
    private var restart: Runnable? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            Prefs.KEY_STT_ENGINE,
            Prefs.KEY_STT_LIVE_MODEL,
            Prefs.KEY_STT_FLASH_MODEL,
            Prefs.KEY_STT_LANGUAGE,
            Prefs.KEY_API_KEY_ENC -> {
                if (wantListening) {
                    liveDisabledForSession = false
                    flashDisabledForSession = false
                    restartCurrentBackend()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        appRegistry = AppRegistry(this)
        input = VoiceInput(this, this) { prefs.sttLanguage }
        prefs.sp.registerOnSharedPreferenceChangeListener(prefsListener)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                prefs.voiceEnabled = false
                shutdown()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                prefs = Prefs(this)
                if (!startInForeground()) return START_NOT_STICKY
                wantListening = true
                bargedIn = false
                if (!listening && activeBackend == ActiveBackend.NONE) beginListening()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------- foreground

    private fun ensureChannel() {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "المحادثة الصوتية",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "استماع SkyDroid المستمر للأوامر الصوتية"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        } catch (_: Throwable) {
            // ignore
        }
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            ),
            flags
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, VoiceService::class.java).setAction(ACTION_STOP),
            flags
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sky_mark)
            .setContentTitle("SkyDroid يستمع")
            .setContentText("تحدّث بحرية بدون نقر — الدائرة السفلية تعرض كلامك فوراً.")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(R.drawable.ic_hud_stop, "إيقاف الاستماع", stop)
            .build()
    }

    private fun startInForeground(): Boolean {
        if (foreground) return true
        val entered = try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
            foreground = true
            true
        } catch (t: Throwable) {
            SkyCore.updateVoice {
                it.copy(
                    listening = false,
                    micLevel = 0f,
                    error = "تعذّر تشغيل الاستماع في الخلفية: ${t.message?.take(80) ?: "خطأ"}"
                )
            }
            false
        }
        if (!entered) {
            stopSelf()
            return false
        }
        if (SkyCore.controller == null) {
            SkyCore.updateVoice {
                it.copy(listening = false, micLevel = 0f, error = "فعّل خدمة SkyDroid من إعدادات إمكانية الوصول أولاً.")
            }
            shutdown()
            return false
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            SkyCore.updateVoice {
                it.copy(listening = false, micLevel = 0f, error = "إذن الميكروفون مطلوب للأوامر الصوتية.")
            }
            shutdown()
            return false
        }
        return true
    }

    // --------------------------------------------------------------- backend selection

    private fun chooseBackend(): ActiveBackend {
        val apiKey = prefs.apiKey
        val pref = prefs.sttEngine
        if (pref == Prefs.STT_ANDROID || apiKey.isBlank()) return ActiveBackend.ANDROID
        if (pref == Prefs.STT_GEMINI_FLASH) {
            return if (!flashDisabledForSession) ActiveBackend.GEMINI_FLASH else ActiveBackend.ANDROID
        }
        // auto: Live WS -> Flash VAD -> tuned Android SpeechRecognizer
        return when {
            !liveDisabledForSession -> ActiveBackend.GEMINI_LIVE
            !flashDisabledForSession -> ActiveBackend.GEMINI_FLASH
            else -> ActiveBackend.ANDROID
        }
    }

    private fun sttLanguageForGemini(): String = when (prefs.sttLanguage) {
        Prefs.STT_LANG_EN -> "en-US"
        Prefs.STT_LANG_AR -> "ar-SA"
        else -> ""
    }

    private fun stopAllBackends() {
        restart?.let { handler.removeCallbacks(it) }
        restart = null
        liveStt?.stop()
        liveStt = null
        flashStt?.stop()
        flashStt = null
        try { input.stop() } catch (_: Throwable) {}
        activeBackend = ActiveBackend.NONE
        listening = false
    }

    private fun restartCurrentBackend() {
        stopAllBackends()
        if (wantListening) {
            handler.postDelayed({
                if (wantListening && activeBackend == ActiveBackend.NONE) beginListening()
            }, 180L)
        }
    }

    private fun beginListening() {
        if (!wantListening) return
        val backend = chooseBackend()
        when (backend) {
            ActiveBackend.GEMINI_LIVE -> {
                activeBackend = ActiveBackend.GEMINI_LIVE
                listening = true
                bargedIn = false
                SkyCore.updateVoice {
                    it.copy(
                        listening = true,
                        partial = "",
                        error = null,
                        eagerActive = gate.goal != null,
                        backend = "Gemini Live"
                    )
                }
                val vocab = try { appRegistry.vocabularyHints() } catch (_: Throwable) { emptyList() }
                val live = GeminiLiveTranscriber(
                    apiKey = prefs.apiKey,
                    model = prefs.sttLiveModel,
                    languageCode = sttLanguageForGemini(),
                    customVocabulary = vocab,
                    listener = this
                )
                liveStt = live
                live.start()
            }
            ActiveBackend.GEMINI_FLASH -> {
                activeBackend = ActiveBackend.GEMINI_FLASH
                listening = true
                bargedIn = false
                SkyCore.updateVoice {
                    it.copy(
                        listening = true,
                        partial = "",
                        error = null,
                        eagerActive = gate.goal != null,
                        backend = "Gemini Flash VAD"
                    )
                }
                val flash = GeminiFlashTranscriber(
                    apiKey = prefs.apiKey,
                    model = prefs.sttFlashModel,
                    languageCode = sttLanguageForGemini(),
                    listener = this
                )
                flashStt = flash
                flash.start()
            }
            ActiveBackend.ANDROID -> beginAndroidListening()
            ActiveBackend.NONE -> Unit
        }
    }

    private fun beginAndroidListening() {
        if (!wantListening) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            SkyCore.updateVoice {
                it.copy(
                    listening = false,
                    micLevel = 0f,
                    error = "خدمة التعرف على الصوت غير متاحة. أضف مفتاح Gemini API لاستخدام الوضع السريع."
                )
            }
            shutdown()
            return
        }
        activeBackend = ActiveBackend.ANDROID
        listening = true
        bargedIn = false
        SkyCore.updateVoice {
            it.copy(
                listening = true,
                partial = "",
                error = null,
                eagerActive = gate.goal != null,
                backend = "Android"
            )
        }
        try {
            input.start()
        } catch (_: Throwable) {
            listening = false
            activeBackend = ActiveBackend.NONE
            SkyCore.updateVoice { it.copy(listening = false, partial = "", micLevel = 0f) }
            scheduleAndroidRestart(450L, continuingListen = true)
        }
    }

    private fun scheduleAndroidRestart(delayMs: Long, continuingListen: Boolean = false) {
        restart?.let { handler.removeCallbacks(it) }
        restart = null
        if (!wantListening) return
        if (!prefs.handsFreeVoice && !continuingListen) {
            shutdown()
            return
        }
        val runnable = Runnable {
            restart = null
            if (wantListening && activeBackend != ActiveBackend.GEMINI_LIVE && activeBackend != ActiveBackend.GEMINI_FLASH) {
                beginListening()
            }
        }
        restart = runnable
        handler.postDelayed(runnable, delayMs.coerceAtLeast(120L))
    }

    // --------------------------------------------------------- SttSessionListener (Gemini Live / Flash)

    override fun onReady(backendLabel: String) {
        listening = true
        SkyCore.updateVoice { it.copy(listening = true, error = null, backend = backendLabel) }
    }

    override fun onMicLevel(level: Float) {
        SkyCore.updateVoice { it.copy(micLevel = level) }
    }

    override fun onFinal(text: String) {
        onResult(text)
    }

    override fun onError(message: String, transient: Boolean, fatalForModel: Boolean) {
        if (fatalForModel) {
            when (activeBackend) {
                ActiveBackend.GEMINI_LIVE -> liveDisabledForSession = true
                ActiveBackend.GEMINI_FLASH -> flashDisabledForSession = true
                else -> Unit
            }
            SkyCore.controller?.flashOrbStatus(message, isError = false)
            restartCurrentBackend()
            return
        }
        if (!transient) {
            stopAllBackends()
            SkyCore.updateVoice {
                it.copy(listening = false, partial = "", micLevel = 0f, error = message)
            }
            shutdown()
            return
        }
        SkyCore.updateVoice { it.copy(error = message) }
    }

    // --------------------------------------------------------- VoiceInput.Listener (Android + shared)

    override fun onListeningChanged(listening: Boolean) {
        if (activeBackend == ActiveBackend.ANDROID) {
            this.listening = listening
            SkyCore.updateVoice { it.copy(listening = listening, micLevel = if (listening) it.micLevel else 0f) }
        }
    }

    override fun onSpeechStarted() = Unit

    override fun onPartial(text: String) {
        SkyCore.updateVoice { it.copy(partial = text, error = null) }
        if (text.isBlank()) return

        // Barge-in: any real user speech while the agent is talking interrupts TTS.
        val speaking = SkyCore.agentSpeaking.value || SkyCore.msSinceAgentSpeech() < 900L
        if (speaking && !isEcho(text)) {
            bargedIn = true
            SkyCore.controller?.stopSpeaking()
        }

        val st = SkyCore.state.value
        if (st.phase.isActive) return
        if (!prefs.eagerVoice) return
        val controller = SkyCore.controller ?: return

        val clause = gate.onPartial(text) ?: return
        SkyCore.updateVoice { it.copy(eagerActive = true) }
        controller.startTask(clause, initialDelayMs = 0L, eager = true)
    }

    override fun onResult(text: String) {
        val speaking = SkyCore.agentSpeaking.value || SkyCore.msSinceAgentSpeech() < 900L
        val echo = !bargedIn && speaking && isEcho(text)
        // Flash VAD only emits finalized transcripts (no competing partial calls), so
        // barge-in must also happen here when no partial arrived first.
        val newBargeIn = text.isNotBlank() && speaking && !echo
        val interrupted = bargedIn || newBargeIn
        if (newBargeIn) SkyCore.controller?.stopSpeaking()
        bargedIn = false
        val isStreaming = activeBackend == ActiveBackend.GEMINI_LIVE || activeBackend == ActiveBackend.GEMINI_FLASH
        if (!isStreaming) {
            listening = false
            activeBackend = ActiveBackend.NONE
        }
        if (echo) {
            SkyCore.updateVoice { it.copy(listening = isStreaming, partial = "") }
            if (!isStreaming) scheduleAndroidRestart(200L, continuingListen = true)
            return
        }
        val now = System.currentTimeMillis()
        SkyCore.updateVoice {
            it.copy(
                listening = isStreaming,
                partial = "",
                lastHeard = text,
                lastHeardAtMs = now,
                error = null
            )
        }
        handleFinal(text.trim(), interrupted)
        if (!isStreaming) scheduleAndroidRestart(220L)
    }

    private fun handleFinal(text: String, interrupted: Boolean = false) {
        if (text.isBlank()) return
        val controller = SkyCore.controller ?: return

        if (EagerCommand.isStop(text)) {
            controller.stopSpeaking()
            controller.stopTask("توقفت")
            controller.flashOrbStatus("توقفت")
            gate.reset()
            SkyCore.updateVoice { it.copy(eagerActive = false) }
            return
        }

        val st = SkyCore.state.value

        // Hands-free confirmation: no tap needed to approve or cancel a sensitive action!
        if (st.phase == AgentPhase.WAITING_CONFIRM) {
            when {
                InstantCommands.isYes(text) -> {
                    controller.confirmPending(true)
                    controller.flashOrbStatus("تم التأكيد")
                    return
                }
                InstantCommands.isNo(text) -> {
                    controller.confirmPending(false)
                    controller.flashOrbStatus("أُلغي الإجراء")
                    return
                }
            }
        }

        val eagerGoal = gate.goal
        if (eagerGoal != null) {
            controller.finishEagerListening(text)
            gate.reset()
            SkyCore.updateVoice { it.copy(eagerActive = false) }
            return
        }

        when {
            st.phase == AgentPhase.WAITING_USER -> controller.continueAfterUser(text)
            st.phase.isActive -> if (interrupted || EagerCommand.looksLikeGuidance(text)) {
                controller.addGuidance(text)
                controller.flashOrbStatus("أضفت توجيهك")
            }
            else -> {
                // Freefall-style local instant command (scroll, page, repeat, back/home, URL,
                // system settings, volume, flashlight, ANY installed app) — zero model call!
                if (controller.runInstantCommand(text)) return
                if (EagerCommand.looksLikeCommand(text)) {
                    controller.startTask(text, initialDelayMs = 120L)
                }
            }
        }
    }

    override fun onVoiceError(message: String, transient: Boolean) {
        if (activeBackend != ActiveBackend.ANDROID) return
        listening = false
        activeBackend = ActiveBackend.NONE
        if (!transient) {
            releaseEager()
            gate.reset()
            SkyCore.updateVoice {
                it.copy(listening = false, partial = "", micLevel = 0f, eagerActive = false, error = message)
            }
            shutdown()
            return
        }
        val network = message.contains("الإنترنت") || message.contains("الاتصال")
        SkyCore.updateVoice {
            it.copy(
                listening = false,
                partial = "",
                micLevel = 0f,
                eagerActive = gate.goal != null,
                error = if (network) message else null
            )
        }
        scheduleAndroidRestart(if (network) 1400L else 220L, continuingListen = true)
    }

    private fun releaseEager() {
        if (gate.goal != null) {
            SkyCore.controller?.finishEagerListening("")
            gate.reset()
            SkyCore.updateVoice { it.copy(eagerActive = false) }
        }
    }

    private fun isEcho(text: String): Boolean {
        val spoken = SkyCore.lastAgentSpeech
        if (spoken.isBlank()) return false
        val heard = words(text)
        if (heard.isEmpty()) return false
        val said = words(spoken)
        if (said.isEmpty()) return false
        val compactHeard = heard.joinToString("")
        val compactSaid = said.joinToString("")
        if (compactHeard.length >= 6 && compactSaid.contains(compactHeard)) return true
        var matched = 0
        for (w in heard) {
            val hit = said.any { s ->
                s == w || (w.length >= 4 && s.contains(w)) || (s.length >= 4 && w.contains(s))
            }
            if (hit) matched++
        }
        return matched == heard.size || (heard.size >= 5 && matched * 5 >= heard.size * 4)
    }

    private fun words(raw: String): List<String> =
        EagerCommand.normalize(raw).split(NON_WORD).filter { it.isNotBlank() }

    // ---------------------------------------------------------------- lifecycle

    private fun shutdown() {
        wantListening = false
        stopAllBackends()
        releaseEager()
        try { input.destroy() } catch (_: Throwable) {}
        gate.reset()
        SkyCore.updateVoice { it.copy(listening = false, partial = "", micLevel = 0f, eagerActive = false) }
        if (foreground) {
            try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
            foreground = false
        }
        stopSelf()
    }

    override fun onDestroy() {
        wantListening = false
        try { prefs.sp.unregisterOnSharedPreferenceChangeListener(prefsListener) } catch (_: Throwable) {}
        stopAllBackends()
        releaseEager()
        try { input.destroy() } catch (_: Throwable) {}
        gate.reset()
        SkyCore.updateVoice { it.copy(listening = false, partial = "", micLevel = 0f, eagerActive = false) }
        foreground = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.itszain.skydroid.action.START_VOICE"
        const val ACTION_STOP = "com.itszain.skydroid.action.STOP_VOICE"

        private const val CHANNEL_ID = "skydroid_voice"
        private const val NOTIFICATION_ID = 4401

        private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

        fun start(context: Context) {
            val intent = Intent(context, VoiceService::class.java).setAction(ACTION_START)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
                // Background start restrictions on Android 14/15; MainActivity will start it on open.
            }
        }

        fun stop(context: Context) {
            try {
                context.startService(Intent(context, VoiceService::class.java).setAction(ACTION_STOP))
            } catch (_: Throwable) {
                try { context.stopService(Intent(context, VoiceService::class.java)) } catch (_: Throwable) {}
            }
        }
    }
}
