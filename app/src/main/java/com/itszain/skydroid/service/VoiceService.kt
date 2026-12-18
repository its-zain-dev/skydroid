package com.itszain.skydroid.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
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
import com.itszain.skydroid.core.AgentPhase
import com.itszain.skydroid.core.Prefs
import com.itszain.skydroid.core.SkyCore
import com.itszain.skydroid.ui.VoiceInput

/**
 * Always-on voice conversation for SkyDroid.
 *
 * A foreground service (type microphone) owns the SpeechRecognizer so listening survives
 * switching apps, starting a task and closing the panel. The flow is modeled after Freefall:
 *
 *  - partial transcripts arrive while the user is still speaking;
 *  - [EagerVoiceGate] looks for a safe, complete app-opening clause ("open Twitter" out of
 *    "open Twitter and post a new message") and starts the agent immediately;
 *  - the final transcript's remainder ("and post a new message") is handed to the running
 *    task as guidance via `finishEagerListening`;
 *  - stop words ("stop", "توقف", "خلاص") stop the task locally, with no model call;
 *  - if the user starts talking while SkyDroid is speaking, TTS is interrupted (barge-in);
 *  - recognizer errors from silence are retried quietly, and listening resumes after every
 *    command unless hands-free mode is turned off.
 */
class VoiceService : Service(), VoiceInput.Listener {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var input: VoiceInput
    private lateinit var appRegistry: AppRegistry
    private val gate = EagerVoiceGate { target -> appRegistry.resolve(target) != null }

    private var listening = false
    private var wantListening = false
    private var foreground = false
    private var bargedIn = false
    private var restart: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        input = VoiceInput(this, this)
        appRegistry = AppRegistry(this)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // Stopped from the notification action: remember it so opening the app
                // does not silently re-arm the microphone.
                prefs.voiceEnabled = false
                shutdown()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                prefs = Prefs(this)
                if (!startInForeground()) return START_NOT_STICKY
                wantListening = true
                bargedIn = false
                if (!listening) beginListening()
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
            .setContentText("تحدّث مباشرة — يبدأ التنفيذ فور وضوح أول أمر.")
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
        // Enter the foreground state first. The service is started with
        // startForegroundService(); stopping before startForeground() would trip
        // ForegroundServiceDidNotStartInTimeException on Android 12+.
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
                it.copy(listening = false, error = "فعّل خدمة SkyDroid من إعدادات إمكانية الوصول أولاً.")
            }
            shutdown()
            return false
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            SkyCore.updateVoice {
                it.copy(listening = false, error = "إذن الميكروفون مطلوب للأوامر الصوتية.")
            }
            shutdown()
            return false
        }
        return true
    }

    // --------------------------------------------------------------- listening

    private fun beginListening() {
        if (!wantListening || listening) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            SkyCore.updateVoice {
                it.copy(
                    listening = false,
                    error = "خدمة التعرف على الصوت غير متاحة على هذا الجهاز. استخدم الكتابة."
                )
            }
            shutdown()
            return
        }
        listening = true
        bargedIn = false
        SkyCore.updateVoice {
            it.copy(
                listening = true,
                partial = "",
                error = null,
                eagerActive = gate.goal != null
            )
        }
        try {
            input.start()
        } catch (_: Throwable) {
            listening = false
            SkyCore.updateVoice { it.copy(listening = false, partial = "") }
            scheduleRestart(600L, continuingListen = true)
        }
    }

    /**
     * Schedules the next recognizer start. In hands-free mode listening always resumes; in
     * one-shot mode it resumes while waiting for the first command but stops after a final.
     */
    private fun scheduleRestart(delayMs: Long, continuingListen: Boolean = false) {
        restart?.let { handler.removeCallbacks(it) }
        restart = null
        if (!wantListening) return
        if (!prefs.handsFreeVoice && !continuingListen) {
            shutdown()
            return
        }
        val runnable = Runnable {
            restart = null
            if (wantListening && !listening) beginListening()
        }
        restart = runnable
        handler.postDelayed(runnable, delayMs.coerceAtLeast(120L))
    }

    override fun onListeningChanged(listening: Boolean) {
        this.listening = listening
        SkyCore.updateVoice { it.copy(listening = listening) }
    }

    override fun onSpeechStarted() = Unit

    override fun onPartial(text: String) {
        SkyCore.updateVoice { it.copy(partial = text, error = null) }
        if (text.isBlank()) return

        // Barge-in: any real user speech while the agent is talking interrupts TTS. Speech
        // that matches what SkyDroid itself just said is echo and is left alone.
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
        val interrupted = bargedIn
        listening = false
        bargedIn = false
        if (echo) {
            // Echo is not a user turn: keep listening even in one-shot mode.
            SkyCore.updateVoice { it.copy(listening = false, partial = "") }
            scheduleRestart(260L, continuingListen = true)
            return
        }
        SkyCore.updateVoice { it.copy(listening = false, partial = "", lastHeard = text) }
        handleFinal(text.trim(), interrupted)
        scheduleRestart(320L)
    }

    private fun handleFinal(text: String, interrupted: Boolean = false) {
        if (text.isBlank()) return
        if (EagerCommand.isStop(text)) {
            SkyCore.controller?.stopSpeaking()
            SkyCore.controller?.stopTask("توقفت")
            gate.reset()
            SkyCore.updateVoice { it.copy(eagerActive = false) }
            return
        }
        val st = SkyCore.state.value
        val eagerGoal = gate.goal
        if (eagerGoal != null) {
            SkyCore.controller?.finishEagerListening(text)
            gate.reset()
            SkyCore.updateVoice { it.copy(eagerActive = false) }
            return
        }
        when {
            st.phase == AgentPhase.WAITING_USER -> SkyCore.controller?.continueAfterUser(text)
            st.phase.isActive -> if (interrupted || EagerCommand.looksLikeGuidance(text)) {
                SkyCore.controller?.addGuidance(text)
            }
            EagerCommand.looksLikeCommand(text) -> SkyCore.controller?.startTask(text, initialDelayMs = 160L)
            else -> Unit // background chatter that is not a command is ignored
        }
    }

    override fun onVoiceError(message: String, transient: Boolean) {
        listening = false
        if (!transient) {
            releaseEager()
            gate.reset()
            SkyCore.updateVoice {
                it.copy(listening = false, partial = "", eagerActive = false, error = message)
            }
            shutdown()
            return
        }
        // A transient error (silence/no-match) ends the recognizer session. If an eager
        // task is waiting for the rest of the sentence, keep the gate so a later final
        // transcript can still complete it; the engine's grace window bounds the wait.
        val network = message.contains("الإنترنت") || message.contains("الاتصال")
        SkyCore.updateVoice {
            it.copy(
                listening = false,
                partial = "",
                eagerActive = gate.goal != null,
                error = if (network) message else null
            )
        }
        // Silence and busy errors retry quietly; network errors retry more slowly.
        scheduleRestart(if (network) 1800L else 300L, continuingListen = true)
    }

    /** If a sentence was started eagerly, let the engine stop waiting for its remainder. */
    private fun releaseEager() {
        if (gate.goal != null) {
            SkyCore.controller?.finishEagerListening("")
            gate.reset()
            SkyCore.updateVoice { it.copy(eagerActive = false) }
        }
    }

    /**
     * True when [text] is probably the recognizer hearing SkyDroid's own TTS output.
     * Compares normalized words, not raw substrings: a short user word such as "لا"
     * must not match inside a longer Arabic word the agent said.
     */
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
        restart?.let { handler.removeCallbacks(it) }
        restart = null
        releaseEager()
        try {
            input.destroy()
        } catch (_: Throwable) {
            // ignore
        }
        gate.reset()
        SkyCore.updateVoice { it.copy(listening = false, partial = "", eagerActive = false) }
        if (foreground) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Throwable) {
                // ignore
            }
            foreground = false
        }
        stopSelf()
    }

    override fun onDestroy() {
        wantListening = false
        restart?.let { handler.removeCallbacks(it) }
        restart = null
        releaseEager()
        try {
            input.destroy()
        } catch (_: Throwable) {
            // ignore
        }
        gate.reset()
        SkyCore.updateVoice { it.copy(listening = false, partial = "", eagerActive = false) }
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
                // The caller is an activity; if the system refuses, the UI error is set by the bridge.
            }
        }

        fun stop(context: Context) {
            try {
                context.startService(Intent(context, VoiceService::class.java).setAction(ACTION_STOP))
            } catch (_: Throwable) {
                try {
                    context.stopService(Intent(context, VoiceService::class.java))
                } catch (_: Throwable) {
                    // ignore
                }
            }
        }
    }
}
