package com.itszain.skydroid.agent

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import com.itszain.skydroid.api.DecisionAnswers
import com.itszain.skydroid.api.DecisionClient
import com.itszain.skydroid.api.DecisionProtocol
import com.itszain.skydroid.api.DecisionStepInput
import com.itszain.skydroid.api.GridSpec
import com.itszain.skydroid.api.ScribeClient
import com.itszain.skydroid.api.ScribeResult
import com.itszain.skydroid.api.SkyApiException
import com.itszain.skydroid.audio.TtsSpeaker
import com.itszain.skydroid.core.AgentPhase
import com.itszain.skydroid.core.AgentUiState
import com.itszain.skydroid.core.PendingConfirmation
import com.itszain.skydroid.core.Prefs
import com.itszain.skydroid.core.SkyController
import com.itszain.skydroid.core.SkyCore
import com.itszain.skydroid.core.StepRecord
import com.itszain.skydroid.overlay.EffectCanvasView
import com.itszain.skydroid.overlay.OverlayController
import com.itszain.skydroid.service.SkyAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The SkyDroid agent loop.
 *
 * Each step:
 *   1. capture one downscaled screenshot + accessibility tree
 *   2. ask Gemini Decisions (a single /v1beta/decisions call with closed-ended questions)
 *   3. apply safety rules and (when needed) ask the user to confirm
 *   4. optionally ask the typing module (Scribe) for text when the action is type_text
 *   5. animate the cursor to the target and execute the action
 *   6. loop, detecting "no visible change" and asking the user when stuck
 *
 * Lives inside the accessibility service; the whole loop runs on the main dispatcher while
 * networking and bitmap work happen on IO/Default dispatchers.
 */
class AgentEngine(
    private val service: SkyAccessibilityService,
    private val prefs: Prefs,
    private val overlays: OverlayController,
    private val appRegistry: AppRegistry,
    private val tts: TtsSpeaker
) : SkyController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val decisionClient = DecisionClient()
    private val scribeClient = ScribeClient()
    private val treeReader = UiTreeReader(service)
    private val frameGrabber = FrameGrabber(service, treeReader)
    private val executor = ActionExecutor(service)

    private var job: Job? = null
    private var confirmDeferred: CompletableDeferred<Boolean>? = null
    private var userDeferred: CompletableDeferred<String?>? = null
    private var pauseDeferred: CompletableDeferred<Unit>? = null

    // Eager voice state: the task started on the first clause of a sentence the user is
    // still speaking. The final transcript may extend the goal while the task is running.
    private var activeGoal: String = ""
    private var eagerTask = false
    private var eagerGoal: String? = null
    private var eagerPending = false
    private var eagerRevision = 0
    private var eagerGrace: CompletableDeferred<Unit>? = null
    private var lastScroll: InstantCommands.ScrollState? = null

    @Volatile
    private var pauseRequested = false

    init {
        scope.launch {
            while (isActive) {
                val st = SkyCore.state.value
                if ((st.phase == AgentPhase.THINKING || st.phase == AgentPhase.ACTING) && st.startedAtMs > 0L) {
                    val elapsed = (System.currentTimeMillis() - st.startedAtMs).coerceAtLeast(0L)
                    if (elapsed != st.elapsedMs) {
                        SkyCore.update { it.copy(elapsedMs = elapsed) }
                    }
                }
                delay(500L)
            }
        }
    }

    // ------------------------------------------------------------- lifecycle

    override fun startTask(goal: String, initialDelayMs: Long, eager: Boolean) {
        val trimmed = goal.trim()
        if (trimmed.isEmpty()) return
        val apiKey = prefs.apiKey
        if (apiKey.isBlank()) {
            job?.cancel()
            job = null
            resetWaiters()
            overlays.clearTarget()
            activeGoal = trimmed
            eagerTask = false
            eagerGoal = null
            eagerPending = false
            SkyCore.setState(
                AgentUiState(
                    phase = AgentPhase.ERROR,
                    goal = trimmed,
                    statusLine = "مفتاح API غير مُعد",
                    decisionModel = prefs.decisionModel,
                    speedMode = prefs.speedMode,
                    maxSteps = prefs.maxSteps,
                    noticeTitle = "لم يتم إعداد مفتاح Gemini API",
                    noticeMessage = "أضف مفتاح API من إعدادات SkyDroid ثم أعد المحاولة.",
                    errorMessage = "أضف مفتاح API من إعدادات SkyDroid ثم أعد المحاولة.",
                    startedAtMs = System.currentTimeMillis()
                )
            )
            tts.speak(prefs, "أضف مفتاح جيميني أولا")
            openPanel("attention")
            return
        }
        job?.cancel()
        job = null
        resetWaiters()
        pauseRequested = false
        overlays.clearTarget()

        activeGoal = trimmed
        eagerTask = eager && prefs.eagerVoice
        eagerGoal = if (eager && prefs.eagerVoice) trimmed else null
        eagerPending = eager && prefs.eagerVoice
        eagerRevision = 0

        // Local prelaunch: if the request starts with "open <app>" and the app is installed,
        // bring it up before the first model call. The agent's first screenshot is then the
        // target app instead of the user's previous screen.
        val prelaunched = prelaunchOpenApp(trimmed)

        SkyCore.setState(
            AgentUiState(
                phase = AgentPhase.THINKING,
                goal = trimmed,
                statusLine = when {
                    prelaunched != null -> "فتحت $prelaunched — أبدأ…"
                    eagerTask -> "أبدأ فوراً…"
                    else -> "أجهّز الشاشة…"
                },
                decisionModel = prefs.decisionModel,
                speedMode = prefs.speedMode,
                maxSteps = prefs.maxSteps,
                startedAtMs = System.currentTimeMillis()
            )
        )
        // No spoken "starting" line: talking over the user's sentence adds latency, hides
        // the rest of the request from the recognizer, and delays the first action.
        job = scope.launch {
            try {
                if (prelaunched != null) delay(if (eager) 80L else 160L)
                runTask(trimmed, apiKey, initialDelayMs)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                currentCoroutineContext().ensureActive()
                failTask("حدث خطأ غير متوقع", t.message?.take(200) ?: "خطأ غير معروف")
            }
        }
    }

    override fun stopTask(userMessage: String) {
        val st = SkyCore.state.value
        val wasActive = st.phase.isActive || job?.isActive == true
        job?.cancel()
        job = null
        pauseRequested = false
        resetWaiters()
        eagerTask = false
        eagerPending = false
        eagerGoal = null
        overlays.clearTarget()
        if (wasActive) {
            SkyCore.update {
                it.copy(
                    phase = AgentPhase.CANCELLED,
                    pending = null,
                    statusLine = userMessage,
                    noticeTitle = userMessage,
                    noticeMessage = "أوقفت المهمة. يمكنك بدء طلب جديد في أي وقت.",
                    errorMessage = null
                )
            }
            tts.speak(prefs, userMessage)
        }
    }

    override fun togglePause() {
        val phase = SkyCore.state.value.phase
        if (phase == AgentPhase.PAUSED) {
            pauseRequested = false
            val gate = pauseDeferred
            pauseDeferred = null
            SkyCore.update { it.copy(phase = AgentPhase.THINKING, statusLine = "أستأنف العمل…") }
            gate?.complete(Unit)
            return
        }
        if (phase == AgentPhase.THINKING || phase == AgentPhase.ACTING) {
            pauseRequested = true
            overlays.clearTarget()
            SkyCore.update { it.copy(phase = AgentPhase.PAUSED, statusLine = "متوقف مؤقتاً — اضغط متابعة") }
        }
    }

    override fun addGuidance(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val st = SkyCore.state.value
        if (st.goal.isBlank() || st.phase.isTerminal) return
        SkyCore.update { it.copy(guidance = RiskHeuristics.mergeGuidance(it.guidance, t)) }
        // Lets a GOAL_REACHED answer that was computed before this guidance arrived
        // continue for another step instead of finishing early.
        eagerRevision++
    }

    /**
     * The user finished the sentence whose first clause already started this task. The
     * remainder becomes guidance and, when it adds a new instruction, the goal is extended
     * to the full sentence so the next Decisions call plans the complete request.
     */
    override fun finishEagerListening(finalText: String) {
        val goal = eagerGoal ?: return
        eagerGoal = null
        eagerPending = false
        eagerTask = false
        val full = finalText.trim()
        val st = SkyCore.state.value
        val gate = eagerGrace
        val containsGoal = full.isNotBlank() && EagerCommand.containsClause(full, goal)
        // Only text that repeats the eager clause or reads as a command belongs to this
        // sentence; ambient chatter picked up by the open microphone is ignored.
        val related = containsGoal || (full.isNotBlank() && EagerCommand.looksLikeCommand(full))
        val remainder = if (related) EagerCommand.remainder(full, goal) else null
        if (st.phase.isTerminal) {
            if (gate != null && gate.isActive) gate.complete(Unit)
            if (!related || remainder.isNullOrBlank()) return
            // The first clause already finished before the sentence ended. A normally
            // completed task continues with the rest, and a fresh command always starts;
            // a stopped/failed/refused task is not silently restarted.
            val shouldContinue = when (st.phase) {
                AgentPhase.COMPLETED -> true
                else -> !containsGoal && EagerCommand.looksLikeCommand(full)
            }
            if (shouldContinue) {
                SkyCore.update { it.copy(goal = full) }
                startTask(full, initialDelayMs = 120L, eager = false)
            }
            return
        }
        if (related) {
            if (containsGoal) {
                activeGoal = full
                SkyCore.update { it.copy(goal = full) }
                if (!remainder.isNullOrBlank()) addGuidance(remainder)
            } else {
                // The recognizer dropped the first clause ("post a new message" only) or the
                // user gave a fresh instruction while the eager task is still running.
                addGuidance(full)
            }
            // The remainder itself answers a task that is already waiting for the user;
            // resume it now instead of leaving it blocked on a manual tap.
            if (st.phase == AgentPhase.WAITING_USER) continueAfterUser(null)
        }
        if (gate != null && gate.isActive) gate.complete(Unit)
    }

    override fun stopSpeaking() {
        tts.stop()
    }

    override fun flashOrbStatus(text: String, isError: Boolean) {
        overlays.flashOrbStatus(text, isError)
    }

    /**
     * Executes a local Freefall-style instant command with zero model call.
     * Returns true if handled locally, false if the request should go to Gemini Decisions.
     */
    override fun runInstantCommand(text: String): Boolean {
        val nowMs = SystemClock.elapsedRealtime()
        val currentPkg = service.activeWindowPackage()
        val intent = InstantCommands.match(text, lastScroll = lastScroll, nowMs = nowMs, currentApp = currentPkg)
            ?: return false
        val sw = service.screenWidth.coerceAtLeast(360)
        val sh = service.screenHeight.coerceAtLeast(640)

        return when (intent.kind) {
            InstantCommands.Kind.OPEN_URL -> {
                if (InstantCommands.linkError(intent.text) != null) {
                    overlays.flashOrbStatus("رابط غير مسموح", isError = true)
                    true
                } else {
                    val ok = appRegistry.openUrl(intent.text)
                    overlays.flashOrbStatus(if (ok) "فتحت الرابط" else "تعذّر فتح الرابط", isError = !ok)
                    true
                }
            }
            InstantCommands.Kind.OPEN_SYSTEM_OPTION -> {
                val ok = appRegistry.openSystemOption(intent.systemOption)
                val label = appRegistry.systemOptionLabel(intent.systemOption)
                overlays.flashOrbStatus(if (ok) "فتحت $label" else "تعذّر فتح $label", isError = !ok)
                true
            }
            InstantCommands.Kind.OPEN_APP -> {
                val app = appRegistry.resolve(intent.text) ?: return false
                val ok = appRegistry.launch(app.packageName)
                overlays.flashOrbStatus(if (ok) "فتحت ${app.label}" else "تعذّر فتح ${app.label}", isError = !ok)
                true
            }
            InstantCommands.Kind.SCROLL,
            InstantCommands.Kind.REPEAT_SCROLL -> {
                val (dir, fraction) = InstantCommands.scrollFraction(intent, lastScroll)
                lastScroll = InstantCommands.ScrollState(nowMs, dir, fraction)
                val label = when (dir) {
                    InstantCommands.Direction.UP -> "تمرير لأعلى"
                    InstantCommands.Direction.DOWN -> "تمرير لأسفل"
                    InstantCommands.Direction.LEFT -> "تمرير لليسار"
                    InstantCommands.Direction.RIGHT -> "تمرير لليمين"
                }
                overlays.flashOrbStatus(label)
                scope.launch {
                    val cx = sw / 2
                    val cy = sh / 2
                    val verticalSpan = (sh * fraction).toInt().coerceIn(160, (sh * 0.78).toInt())
                    val horizSpan = (sw * fraction).toInt().coerceIn(140, (sw * 0.78).toInt())
                    val margin = 36
                    val (sx, sy, ex, ey) = when (dir) {
                        InstantCommands.Direction.DOWN -> listOf(
                            cx, (cy + verticalSpan / 2).coerceAtMost(sh - margin),
                            cx, (cy - verticalSpan / 2).coerceAtLeast(margin)
                        )
                        InstantCommands.Direction.UP -> listOf(
                            cx, (cy - verticalSpan / 2).coerceAtLeast(margin),
                            cx, (cy + verticalSpan / 2).coerceAtMost(sh - margin)
                        )
                        InstantCommands.Direction.RIGHT -> listOf(
                            (cx + horizSpan / 2).coerceAtMost(sw - margin), cy,
                            (cx - horizSpan / 2).coerceAtLeast(margin), cy
                        )
                        InstantCommands.Direction.LEFT -> listOf(
                            (cx - horizSpan / 2).coerceAtLeast(margin), cy,
                            (cx + horizSpan / 2).coerceAtMost(sw - margin), cy
                        )
                    }
                    withPassThrough { executor.swipe(sx, sy, ex, ey, 220L) }
                }
                true
            }
            InstantCommands.Kind.BACK -> {
                overlays.flashOrbStatus("رجوع")
                scope.launch { executor.globalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
                true
            }
            InstantCommands.Kind.HOME -> {
                overlays.flashOrbStatus("الرئيسية")
                scope.launch { executor.globalAction(AccessibilityService.GLOBAL_ACTION_HOME) }
                true
            }
            InstantCommands.Kind.RECENTS -> {
                overlays.flashOrbStatus("التطبيقات الأخيرة")
                scope.launch { executor.globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) }
                true
            }
            InstantCommands.Kind.NOTIFICATIONS -> {
                overlays.flashOrbStatus("الإشعارات")
                scope.launch { executor.globalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) }
                true
            }
            InstantCommands.Kind.QUICK_SETTINGS -> {
                overlays.flashOrbStatus("الإعدادات السريعة")
                scope.launch { executor.globalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS) }
                true
            }
            InstantCommands.Kind.SCREENSHOT -> {
                overlays.flashOrbStatus("لقطة شاشة")
                scope.launch {
                    overlays.setCaptureHidden(true)
                    delay(60L)
                    executor.globalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
                    delay(120L)
                    overlays.setCaptureHidden(false)
                }
                true
            }
            InstantCommands.Kind.RELOAD -> {
                overlays.flashOrbStatus("تحديث الصفحة")
                scope.launch {
                    val cx = sw / 2
                    withPassThrough { executor.swipe(cx, (sh * 0.28f).toInt(), cx, (sh * 0.72f).toInt(), 260L) }
                }
                true
            }
            InstantCommands.Kind.ZOOM_IN -> {
                overlays.flashOrbStatus("تكبير")
                scope.launch { withPassThrough { executor.pinchZoom(true) } }
                true
            }
            InstantCommands.Kind.ZOOM_OUT -> {
                overlays.flashOrbStatus("تصغير")
                scope.launch { withPassThrough { executor.pinchZoom(false) } }
                true
            }
            InstantCommands.Kind.CLICK -> {
                overlays.flashOrbStatus("نقر")
                scope.launch {
                    overlays.ripple(sw / 2, sh / 2, EffectCanvasView.COLOR_CYAN)
                    withPassThrough { executor.tapPoint(sw / 2, sh / 2) }
                }
                true
            }
            InstantCommands.Kind.DOUBLE_CLICK -> {
                overlays.flashOrbStatus("نقر مزدوج")
                scope.launch {
                    overlays.ripple(sw / 2, sh / 2, EffectCanvasView.COLOR_CYAN)
                    withPassThrough { executor.doubleTapPoint(sw / 2, sh / 2) }
                }
                true
            }
            InstantCommands.Kind.LONG_PRESS -> {
                overlays.flashOrbStatus("ضغط مطوّل")
                scope.launch {
                    overlays.ripple(sw / 2, sh / 2, EffectCanvasView.COLOR_AMBER)
                    withPassThrough { executor.longPressPoint(sw / 2, sh / 2) }
                }
                true
            }
            InstantCommands.Kind.PRESS_ENTER -> {
                overlays.flashOrbStatus("إدخال ⏎")
                scope.launch { executor.pressEnter() }
                true
            }
            InstantCommands.Kind.TYPE_TEXT -> {
                val focused = executor.findFocusedInput() ?: return false
                if (focused.isPassword || RiskHeuristics.isSecretField(focused.contentDescription?.toString(), focused.viewIdResourceName, focused.text?.toString())) {
                    overlays.flashOrbStatus("حقل محمي — اكتب بنفسك", isError = true)
                    return true
                }
                val toType = intent.text
                overlays.flashOrbStatus("كتابة: ${RiskHeuristics.preview(toType, 36)}")
                scope.launch {
                    val outcome = executor.inputText(null, null, sw / 2, sh / 2, toType)
                    if (!outcome.success) {
                        overlays.flashOrbStatus(outcome.failure ?: "تعذّرت الكتابة", isError = true)
                    }
                }
                true
            }
            InstantCommands.Kind.VOLUME_UP -> adjustVolume(android.media.AudioManager.ADJUST_RAISE, "رفع الصوت")
            InstantCommands.Kind.VOLUME_DOWN -> adjustVolume(android.media.AudioManager.ADJUST_LOWER, "خفض الصوت")
            InstantCommands.Kind.VOLUME_MUTE -> adjustVolume(android.media.AudioManager.ADJUST_TOGGLE_MUTE, "كتم الصوت")
            InstantCommands.Kind.TORCH_ON -> setTorch(true)
            InstantCommands.Kind.TORCH_OFF -> setTorch(false)
            // Browser-specific desktop key chords without a global Android shortcut fall through to Gemini.
            InstantCommands.Kind.FORWARD,
            InstantCommands.Kind.NEW_TAB,
            InstantCommands.Kind.FIND,
            InstantCommands.Kind.UNDO -> false
        }
    }

    private fun adjustVolume(direction: Int, label: String): Boolean {
        return try {
            val am = service.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
            am.adjustStreamVolume(
                android.media.AudioManager.STREAM_MUSIC,
                direction,
                android.media.AudioManager.FLAG_SHOW_UI
            )
            overlays.flashOrbStatus(label)
            true
        } catch (_: Throwable) {
            overlays.flashOrbStatus("تعذّر تعديل الصوت", isError = true)
            true
        }
    }

    private fun setTorch(enabled: Boolean): Boolean {
        return try {
            val cm = service.getSystemService(android.content.Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                chars.get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            cm.setTorchMode(cameraId, enabled)
            overlays.flashOrbStatus(if (enabled) "تم تشغيل الفلاش" else "تم إطفاء الفلاش")
            true
        } catch (_: Throwable) {
            overlays.flashOrbStatus("تعذّر التحكم بالفلاش", isError = true)
            true
        }
    }

    override fun confirmPending(allow: Boolean) {
        val gate = confirmDeferred ?: return
        SkyCore.update { it.copy(pending = null, statusLine = if (allow) "تم التأكيد — أنفّذ…" else "أُلغي الإجراء") }
        gate.complete(allow)
    }

    override fun continueAfterUser(reply: String?) {
        val gate = userDeferred ?: return
        val txt = reply?.trim().orEmpty()
        if (txt.isNotEmpty()) addGuidance(txt)
        SkyCore.update { it.copy(noticeTitle = null, noticeMessage = null, errorMessage = null, statusLine = "أستأنف العمل…") }
        gate.complete(txt.ifEmpty { null })
    }

    override fun retry() {
        val goal = activeGoal.ifBlank { SkyCore.state.value.goal }
        if (goal.isNotBlank()) startTask(goal, initialDelayMs = 420L)
    }

    override fun dismissResult() {
        if (!SkyCore.state.value.phase.isTerminal) return
        overlays.clearAllEffects()
        activeGoal = ""
        eagerTask = false
        eagerPending = false
        eagerGoal = null
        SkyCore.setState(
            AgentUiState(
                decisionModel = prefs.decisionModel,
                speedMode = prefs.speedMode,
                maxSteps = prefs.maxSteps,
                statusLine = "جاهز"
            )
        )
    }

    override fun openPanel(mode: String) {
        overlays.openPanel(mode)
    }

    override fun onPanelVisibilityChanged(visible: Boolean) {
        SkyCore.setPanelVisible(visible)
    }

    override fun onPanelDestroyed() {
        SkyCore.setPanelVisible(false)
    }

    fun shutdown() {
        job?.cancel()
        job = null
        pauseRequested = false
        resetWaiters()
        eagerTask = false
        eagerPending = false
        eagerGoal = null
        scope.cancel()
    }

    private fun resetWaiters() {
        confirmDeferred?.let { if (it.isActive) it.complete(false) }
        confirmDeferred = null
        userDeferred?.let { if (it.isActive) it.cancel() }
        userDeferred = null
        pauseDeferred = null
        eagerGrace?.let { if (it.isActive) it.complete(Unit) }
        eagerGrace = null
    }

    // ----------------------------------------------------------- main loop

    private suspend fun runTask(goal: String, apiKey: String, initialDelayMs: Long) {
        if (initialDelayMs > 0L) delay(initialDelayMs)
        awaitPanelClosed(1000L)

        var step = 0
        var stepBudget = prefs.maxSteps.coerceIn(5, 60)
        var previousSignature: FrameSignature? = null
        var noChangeStreak = 0
        var lastActionKey: String? = null
        var repeatCount = 0
        var advice: String? = null
        var invalidResponses = 0
        var ownScreenAttempts = 0
        // Loop detection memory.
        val stuckKeys = ArrayList<String>()          // actions already executed on this unchanged screen
        val recentVisits = ArrayDeque<String>()      // "screenHash|loopKey" pairs within the recent window
        var duplicateBlocks = 0

        fun resetLoopMemory() {
            stuckKeys.clear()
            recentVisits.clear()
            duplicateBlocks = 0
            invalidResponses = 0
            noChangeStreak = 0
            previousSignature = null
            lastActionKey = null
            repeatCount = 0
        }

        while (currentCoroutineContext().isActive) {
            awaitPauseIfNeeded()
            step++
            if (step > stepBudget) {
                waitForUser(
                    title = "وصلت إلى الحد الأقصى من الخطوات",
                    message = "نفّذت $stepBudget خطوة دون إكمال المهمة. أضف توجيهاً أو ارفع الحد الأقصى من الإعدادات ثم اضغط «متابعة».",
                    speak = "أحتاج مساعدتك"
                )
                resetLoopMemory()
                stepBudget += prefs.maxSteps.coerceIn(5, 60)
                step--
                advice = "You reached the step limit and the user asked you to continue. Continue from the current screen."
                continue
            }

            val fastest = prefs.isFastest
            val totalStart = SystemClock.elapsedRealtime()
            SkyCore.update {
                it.copy(
                    phase = AgentPhase.THINKING,
                    step = step,
                    maxSteps = stepBudget,
                    statusLine = "أقرأ الشاشة…",
                    decisionModel = prefs.decisionModel,
                    speedMode = prefs.speedMode
                )
            }

            // 1. Capture the screen (overlays are hidden around the screenshot call).
            val capture = captureForDecision(fastest)
            val frame: CapturedFrame = when (capture) {
                is CaptureResult.Success -> capture.frame
                is CaptureResult.Failure -> {
                    if (capture.secure) {
                        waitForUser(
                            title = "الشاشة محمية",
                            message = "التطبيق الحالي يمنع التقاط الشاشة (شاشة محمية مثل تطبيقات البنوك أو المحتوى المحمي). أنجز هذه الخطوة بنفسك أو انتقل لتطبيق آخر ثم اضغط «متابعة».",
                            speak = "الشاشة محمية، أحتاج مساعدتك"
                        )
                        resetLoopMemory()
                        step--
                        advice = "The previous screenshot was blocked by a secure window. Continue from the screen the user left."
                        continue
                    } else {
                        failTask(
                            "تعذّر التقاط الشاشة",
                            "لم أستطع قراءة الشاشة الحالية. تأكد من تفعيل خدمة SkyDroid ومن إبقاء الشاشة مضاءة، ثم أعد المحاولة."
                        )
                        return
                    }
                }
            }
            if (frame.tree.packageName == service.packageName) {
                ownScreenAttempts++
                if (ownScreenAttempts > 4) {
                    failTask(
                        "لم أغادر شاشة SkyDroid",
                        "ما زالت شاشة SkyDroid ظاهرة. أغلق اللوحة أو انتقل إلى التطبيق الذي تريد التحكم به ثم أعد المحاولة."
                    )
                    return
                }
                step-- // this capture never reached Gemini; do not charge the step budget
                if (SkyCore.panelVisible.value) {
                    SkyCore.update { it.copy(phase = AgentPhase.THINKING, statusLine = "أغلق اللوحة…") }
                    awaitPanelClosed(900L)
                } else {
                    // SkyDroid's own home screen is in front (e.g. a task submitted from the
                    // floating panel over the home screen, or a retry that revealed it again).
                    // Leave through Home so the agent starts from a real app screen.
                    SkyCore.update { it.copy(phase = AgentPhase.THINKING, statusLine = "أغادر شاشة SkyDroid…") }
                    try {
                        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    } catch (_: Throwable) {
                        // ignore; the next capture will tell us whether it worked
                    }
                    delay(if (fastest) 420L else 520L)
                }
                continue
            }
            ownScreenAttempts = 0

            // 2. Detect whether the previous action changed the screen.
            val prevSig = previousSignature
            var screenChanged = true
            if (prevSig != null) {
                val changed = frame.signature.changedFrom(prevSig)
                screenChanged = changed
                if (changed) {
                    noChangeStreak = 0
                    stuckKeys.clear()
                } else {
                    noChangeStreak++
                }
                val streak = noChangeStreak
                SkyCore.update { st ->
                    val updated = st.steps.mapIndexed { idx, rec ->
                        if (idx == st.steps.lastIndex && rec.changed == null) {
                            if (changed) rec.copy(changed = true)
                            else rec.copy(changed = false, outcome = if (rec.outcome == "تم") "تم — بلا تغيير ظاهر" else rec.outcome)
                        } else {
                            rec
                        }
                    }
                    st.copy(steps = updated, noChangeStreak = streak)
                }
            }
            previousSignature = frame.signature

            if (noChangeStreak >= 3) {
                waitForUser(
                    title = "الشاشة لا تتغير",
                    message = "جرّبت عدة إجراءات دون أي تغيير ظاهر. قد يكون العنصر غير قابل للنقر أو أن التطبيق لا يستجيب. جرّب يدوياً أو اكتب توجيهاً ثم اضغط «متابعة».",
                    speak = "لا أرى تغييراً على الشاشة"
                )
                resetLoopMemory()
                SkyCore.update { it.copy(noChangeStreak = 0) }
                advice = "Several actions produced no visible change. Try a different approach: a different target, scroll, press Back, or ask the user."
            }

            // 3. Build the Decisions request for this frame.
            val tree = frame.tree
            val grid = GridSpec.forScreen(frame.width, frame.height, fastest)
            val maxNodeOptions = (255 - grid.cells.size).coerceAtLeast(16)
            val nodeOptions = UiTreeReader.nodeOptions(tree.nodes.take(maxNodeOptions), frame.width, frame.height)
            val historyLines = SkyCore.state.value.steps.takeLast(12).map { RiskHeuristics.formatHistory(it) }
            val effectiveAdvice = buildAdvice(advice, noChangeStreak, repeatCount)
            val input = DecisionStepInput(
                goal = activeGoal.ifBlank { goal },
                guidance = SkyCore.state.value.guidance,
                stepNumber = step,
                maxSteps = stepBudget,
                elapsedMs = (System.currentTimeMillis() - SkyCore.state.value.startedAtMs).coerceAtLeast(0L),
                appLabel = tree.appLabel,
                appPackage = tree.packageName,
                orientation = if (frame.width > frame.height) "landscape" else "portrait",
                screenWidth = frame.width,
                screenHeight = frame.height,
                fastest = fastest,
                imageBase64 = frame.jpegBase64,
                imageResolution = if (fastest) "low" else "medium",
                nodeOptions = nodeOptions,
                contextLines = tree.contextLines,
                grid = grid,
                apps = appRegistry.appOptions(),
                historyLines = historyLines,
                noChangeStreak = noChangeStreak,
                advice = effectiveAdvice
            )
            val request = DecisionProtocol.buildRequest(input)
            SkyCore.update {
                it.copy(
                    phase = AgentPhase.THINKING,
                    statusLine = if (fastest) "أحدد الخطوة بسرعة…" else "أحدد الخطوة…",
                    step = step
                )
            }
            val eagerRevAtCall = eagerRevision
            val decisionStart = SystemClock.elapsedRealtime()
            val answers: DecisionAnswers = try {
                decisionClient.decide(apiKey, prefs.decisionModel, request)
            } catch (e: SkyApiException) {
                currentCoroutineContext().ensureActive()
                failTask("تعذّر الاتصال بـ Gemini", e.friendly)
                return
            }
            currentCoroutineContext().ensureActive()
            val apiMs = SystemClock.elapsedRealtime() - decisionStart
            SkyCore.update {
                it.copy(
                    lastLatencyMs = apiMs,
                    decisionModel = prefs.decisionModel,
                    speedMode = prefs.speedMode
                )
            }
            awaitPauseIfNeeded()

            // 4. Interpret the answers and apply safety rules.
            val progress = answers.progress
            val action = answers.nextAction?.takeIf { it in DecisionProtocol.ALL_ACTIONS }
            val risk = answers.risk ?: DecisionProtocol.RISK_SAFE
            val targetId = answers.target
            val targetNode: UiNodeInfo? = if (targetId?.startsWith("n") == true) tree.nodes.firstOrNull { it.id == targetId } else null
            val gridCell: GridSpec.Cell? = if (targetId?.startsWith("g") == true) grid.cell(targetId) else null
            val targetRect: IntArray? = when {
                targetNode != null -> intArrayOf(
                    targetNode.bounds.left,
                    targetNode.bounds.top,
                    targetNode.bounds.right,
                    targetNode.bounds.bottom
                )
                gridCell != null -> grid.pixelRect(targetId, answers.zoom, frame.width, frame.height)
                else -> null
            }
            val targetX = (targetRect?.let { (it[0] + it[2]) / 2 } ?: (frame.width / 2)).coerceIn(2, frame.width - 3)
            val targetY = (targetRect?.let { (it[1] + it[3]) / 2 } ?: (frame.height / 2)).coerceIn(2, frame.height - 3)

            if (risk == DecisionProtocol.RISK_REFUSE) {
                overlays.clearTarget()
                SkyCore.update {
                    it.copy(
                        phase = AgentPhase.REFUSED,
                        pending = null,
                        statusLine = "إجراء محظور",
                        noticeTitle = "إجراء محظور",
                        noticeMessage = "طلب المساعد إجراءً لا يُسمح به تلقائياً (مثل إدخال كلمات المرور أو الرموز أو المدفوعات). لم أنفّذ أي شيء — أنجزه بنفسك.",
                        errorMessage = null
                    )
                }
                tts.speak(prefs, "لا أستطيع تنفيذ هذا الإجراء")
                openPanel("attention")
                return
            }
            if (progress == DecisionProtocol.PROGRESS_GOAL_REACHED) {
                overlays.clearTarget()
                // The task may have been started from the first clause of a sentence that is
                // still being spoken ("open Twitter… and post a new message"). Do not finish
                // until the final transcript either arrives or the grace window expires.
                var continueWithExtension = eagerRevision != eagerRevAtCall
                if (!continueWithExtension && eagerPending && prefs.eagerVoice) {
                    val revBefore = eagerRevision
                    SkyCore.update {
                        it.copy(
                            phase = AgentPhase.THINKING,
                            statusLine = "أكملت الجزء الأول — أستمع لباقي طلبك…",
                            step = step
                        )
                    }
                    val gate = CompletableDeferred<Unit>()
                    eagerGrace = gate
                    try {
                        withTimeoutOrNull(EAGER_GRACE_MS) { gate.await() }
                    } finally {
                        if (eagerGrace === gate) eagerGrace = null
                    }
                    currentCoroutineContext().ensureActive()
                    if (eagerRevision != revBefore) continueWithExtension = true
                }
                if (continueWithExtension) {
                    eagerTask = false
                    eagerGoal = null
                    SkyCore.update {
                        it.copy(
                            phase = AgentPhase.THINKING,
                            statusLine = "أكمل طلبك — أبدأ بالباقي…",
                            step = step
                        )
                    }
                    advice = "You already completed the first part of the user's sentence. The goal and guidance now include the rest of the request: carry it out before finishing."
                    continue
                }
                eagerTask = false
                eagerPending = false
                // If eagerGoal is still set, the user had not finished speaking when the grace
                // window expired. Finish without speaking over them; keep eagerGoal so a late
                // final transcript can still add the remainder (finishEagerListening).
                val silentFinish = eagerGoal != null
                completeTask("تمت المهمة", "أنجزت ما طلبته خلال $step خطوة.", speak = !silentFinish)
                return
            }
            if (progress == DecisionProtocol.PROGRESS_BLOCKED ||
                progress == DecisionProtocol.PROGRESS_CANNOT ||
                action == DecisionProtocol.ACTION_ASK_USER
            ) {
                overlays.clearTarget()
                val cannot = progress == DecisionProtocol.PROGRESS_CANNOT
                waitForUser(
                    title = if (cannot) "لا أستطيع إكمال المهمة" else "أحتاج مساعدتك",
                    message = if (cannot) {
                        "لا يمكن تنفيذ هذا الطلب على الجهاز (قد يكون غير ممكن أو غير مسموح). يمكنك توضيح طلبك أو إيقاف المهمة."
                    } else {
                        "توقفت لأن الخطوة التالية تحتاجك: تسجيل دخول، رمز تحقق، CAPTCHA، معلومات ناقصة، أو اختيار غير واضح. أكمل الخطوة على الشاشة أو اكتب توجيهاً ثم اضغط «متابعة»."
                    },
                    speak = if (cannot) "لا أستطيع إكمال المهمة" else "أحتاج مساعدتك لإكمال المهمة"
                )
                resetLoopMemory()
                advice = "The user may have completed the blocked step manually or added guidance. Re-evaluate the goal from the current screen."
                continue
            }
            if (action == DecisionProtocol.ACTION_DONE) {
                overlays.clearTarget()
                completeTask("انتهت المهمة", "يرى المساعد أنه لا توجد خطوة تالية مناسبة.")
                return
            }
            if (action == null) {
                invalidResponses++
                val rec = StepRecord(
                    index = step,
                    actionCode = "invalid",
                    label = "قرار غير مفهوم",
                    detail = "-",
                    outcome = "لم يُنفَّذ",
                    apiMs = apiMs,
                    totalMs = SystemClock.elapsedRealtime() - totalStart
                )
                SkyCore.update { it.copy(steps = (it.steps + rec).takeLast(80)) }
                advice = "Your previous response did not contain a valid next_action key. Pick exactly one key from the next_action criteria."
                if (invalidResponses >= 3) {
                    failTask("رد غير متوقع من Gemini", "لم يصل قرار صالح من خدمة Gemini Decisions. تحقق من اسم النموذج في الإعدادات ثم أعد المحاولة.")
                    return
                }
                continue
            }
            invalidResponses = 0

            val needsTarget = action == DecisionProtocol.ACTION_TAP ||
                action == DecisionProtocol.ACTION_LONG_PRESS ||
                action == DecisionProtocol.ACTION_TYPE_TEXT
            val hasTarget = targetNode != null || gridCell != null
            if (needsTarget && !hasTarget) {
                val rec = StepRecord(
                    index = step,
                    actionCode = action,
                    label = RiskHeuristics.actionLabel(action),
                    detail = targetId ?: "-",
                    outcome = "هدف غير صالح — لم يُنفَّذ",
                    apiMs = apiMs,
                    totalMs = SystemClock.elapsedRealtime() - totalStart
                )
                SkyCore.update { it.copy(steps = (it.steps + rec).takeLast(80)) }
                advice = "The previous target '${targetId ?: "(missing)"}' was not a valid target key. Choose an exact target from the current screen (an n... node or a g... grid cell with target_zoom when applicable)."
                continue
            }

            val targetDetail: String = when {
                targetNode != null -> "${targetNode.id} \"${targetNode.displayLabel().replace('"', '\'')}\""
                gridCell != null -> "${gridCell.id}/${answers.zoom?.takeIf { it in GridSpec.ZOOM_IDS } ?: "mc"}"
                else -> "-"
            }

            // 4a. Typing: ask the Scribe text model for the exact string.
            var typedText: String? = null
            var scribeExplanation = ""
            if (action == DecisionProtocol.ACTION_TYPE_TEXT) {
                val editableNode = if (targetNode?.editable == true) targetNode else executor.nearestEditable(tree.nodes, targetX, targetY)
                val secret = targetNode?.password == true || editableNode?.password == true ||
                    RiskHeuristics.isSecretField(
                        targetNode?.label, targetNode?.viewId, targetNode?.textValue,
                        editableNode?.label, editableNode?.viewId, editableNode?.textValue
                    )
                if (secret) {
                    overlays.clearTarget()
                    waitForUser(
                        title = "حقل محمي",
                        message = "لا يمكنني الكتابة في حقول كلمات المرور أو الرموز السرية أو أرقام البطاقات. أدخل النص بنفسك ثم اضغط «متابعة».",
                        speak = "أدخل النص بنفسك من فضلك"
                    )
                    resetLoopMemory()
                    advice = "The user was asked to fill a protected field manually. Check the screen again."
                    continue
                }
                SkyCore.update { it.copy(phase = AgentPhase.THINKING, statusLine = "أجهّز النص للكتابة…", step = step) }
                val prompt = ScribePrompt.build(
                    goal = activeGoal.ifBlank { goal },
                    guidance = SkyCore.state.value.guidance,
                    appLabel = tree.appLabel,
                    focusedFieldText = tree.focusedFieldText,
                    visibleTexts = tree.visibleTexts,
                    historyLines = SkyCore.state.value.steps.takeLast(8).map { RiskHeuristics.formatHistory(it) }
                )
                var scribeError: SkyApiException? = null
                val scribeResult: ScribeResult? = try {
                    scribeClient.composeText(apiKey, prefs.textModel, prompt)
                } catch (e: SkyApiException) {
                    scribeError = e
                    null
                }
                currentCoroutineContext().ensureActive()
                var resolved: ScribeResult? = scribeResult
                if (resolved == null) {
                    val fallback = ScribePrompt.literalFallback(activeGoal.ifBlank { goal })
                    if (fallback != null) {
                        resolved = ScribeResult(fallback, "كتابة النص المقتبس من طلبك")
                    } else {
                        failTask(
                            "تعذّر تجهيز النص",
                            scribeError?.friendly ?: "لم يستجب نموذج الكتابة (${prefs.textModel}). تحقق من اسم النموذج في الإعدادات أو أعد المحاولة."
                        )
                        return
                    }
                }
                val finalScribe = resolved!!
                val composed = finalScribe.text.trim()
                if (composed.isEmpty()) {
                    overlays.clearTarget()
                    waitForUser(
                        title = "يتطلب إدخالاً يدوياً",
                        message = finalScribe.explanation.ifBlank { "هذا الحقل يحتاج نصاً يجب أن تدخله بنفسك (مثل كلمة مرور أو رمز تحقق). أدخله ثم اضغط «متابعة»." },
                        speak = "أحتاجك لإدخال النص بنفسك"
                    )
                    resetLoopMemory()
                    advice = "The user was asked to type the sensitive text manually. Check the screen again."
                    continue
                }
                typedText = if (composed.length > 2000) composed.take(2000) else composed
                scribeExplanation = finalScribe.explanation.ifBlank { "كتابة النص" }
            }

            // 4b. Resolve the target app for open_app.
            var openAppLabel: String? = null
            var openAppPkg: String? = null
            if (action == DecisionProtocol.ACTION_OPEN_APP) {
                val app = appRegistry.appOptions().firstOrNull { it.id == answers.appChoice }
                if (app == null) {
                    val rec = StepRecord(
                        index = step,
                        actionCode = action,
                        label = RiskHeuristics.actionLabel(action),
                        detail = answers.appChoice ?: "-",
                        outcome = "تطبيق غير معروف — لم يُنفَّذ",
                        apiMs = apiMs,
                        totalMs = SystemClock.elapsedRealtime() - totalStart
                    )
                    SkyCore.update { it.copy(steps = (it.steps + rec).takeLast(80)) }
                    advice = "app_choice did not match a listed app. Choose an app option key from app_choice or pick a different action."
                    continue
                }
                openAppLabel = app.label
                openAppPkg = app.packageName
            }

            // 4c. Loop guard: never execute the same ineffective action twice on an unchanged
            // screen, and stop when the same action keeps recurring on the same screen.
            val isWaitAction = action == DecisionProtocol.ACTION_WAIT
            val loopTarget = when {
                targetNode != null -> {
                    val bx = (targetNode.centerX * 12 / frame.width.coerceAtLeast(1)).coerceIn(0, 11)
                    val by = (targetNode.centerY * 12 / frame.height.coerceAtLeast(1)).coerceIn(0, 11)
                    "node:${targetNode.displayLabel().take(24)}@$bx:$by"
                }
                targetId?.startsWith("g") == true ->
                    "grid:$targetId/${answers.zoom?.takeIf { it in GridSpec.ZOOM_IDS } ?: "mc"}"
                else -> "-"
            }
            val loopKey = "$action|$loopTarget|${openAppPkg ?: typedText?.hashCode() ?: 0}"
            val pairKey = "${frame.signature.coarseHash()}|$loopKey"
            val priorVisits = if (isWaitAction) 0 else recentVisits.count { it == pairKey }
            if (!isWaitAction) {
                if (!screenChanged && stuckKeys.contains(loopKey)) {
                    duplicateBlocks++
                    val rec = StepRecord(
                        index = step,
                        actionCode = action,
                        label = RiskHeuristics.actionLabel(action),
                        detail = targetDetail,
                        outcome = "مكرر — لم يُنفَّذ",
                        apiMs = apiMs,
                        totalMs = SystemClock.elapsedRealtime() - totalStart
                    )
                    SkyCore.update { st -> st.copy(steps = (st.steps + rec).takeLast(80)) }
                    if (duplicateBlocks >= 2) {
                        waitForUser(
                            title = "يبدو أنني أكرر نفس المحاولة",
                            message = "أحاول تنفيذ نفس الإجراء على نفس الشاشة دون أي تغيير. أخبرني بما يجب فعله، أو غيّر الشاشة بنفسك ثم اضغط «متابعة».",
                            speak = "أحتاج مساعدتك، أنا أكرر نفس المحاولة"
                        )
                        resetLoopMemory()
                        advice = "You were stuck repeating the same ineffective action on an unchanged screen and the user was asked for help. Take a genuinely different approach or follow the user's guidance."
                        continue
                    }
                    advice = "BLOCKED DUPLICATE: the ${RiskHeuristics.actionLabel(action)} action on the same target was already executed on this exact unchanged screen and produced no visible change, so it was NOT executed again. Choose a different action or target from the current screen, or ask_user."
                    // Give a pending (slow) transition one more chance to finish before re-asking.
                    delay(if (prefs.patientMode) 650L else 350L)
                    continue
                }
                if (priorVisits >= 2) {
                    val rec = StepRecord(
                        index = step,
                        actionCode = action,
                        label = RiskHeuristics.actionLabel(action),
                        detail = targetDetail,
                        outcome = "حلقة متكررة — توقفت",
                        apiMs = apiMs,
                        totalMs = SystemClock.elapsedRealtime() - totalStart
                    )
                    SkyCore.update { st -> st.copy(steps = (st.steps + rec).takeLast(80)) }
                    waitForUser(
                        title = "اكتشفت حلقة متكررة",
                        message = "أعود إلى نفس الشاشة وأنفّذ نفس الإجراء منذ عدة خطوات دون إكمال المهمة. وجّهني بطريقة مختلفة أو أغلق الشاشة الحالية ثم اضغط «متابعة».",
                        speak = "اكتشفت حلقة متكررة، أحتاج توجيهك"
                    )
                    resetLoopMemory()
                    advice = "A loop was detected: the same action was performed on the same screen repeatedly without progress. Use a completely different strategy or follow the user's guidance."
                    continue
                }
            }

            // 4d. Confirmation gate.
            val riskConfirm = risk == DecisionProtocol.RISK_CONFIRM
            val sensitiveTarget = (action == DecisionProtocol.ACTION_TAP || action == DecisionProtocol.ACTION_LONG_PRESS) &&
                RiskHeuristics.isSensitiveTarget(targetNode?.label, targetNode?.viewId, targetNode?.textValue)
            val needConfirm = prefs.reviewEveryStep || (prefs.confirmSensitive && (riskConfirm || sensitiveTarget))
            if (needConfirm) {
                val reasonKey = when {
                    prefs.reviewEveryStep -> "every_step"
                    riskConfirm -> "risk"
                    else -> "sensitive_target"
                }
                val targetName = targetNode?.displayLabel()?.takeIf { it.isNotBlank() && !it.equals("text field", ignoreCase = true) }
                val summary = buildString {
                    append(RiskHeuristics.actionLabel(action))
                    when {
                        openAppLabel != null -> append(" تطبيق «$openAppLabel»")
                        targetName != null -> append(" على «$targetName»")
                        gridCell != null -> append(" عند الموضع المحدد")
                    }
                }
                val detail = buildString {
                    append(
                        when (reasonKey) {
                            "every_step" -> "راجعتك في كل خطوة حسب إعداداتك."
                            "risk" -> "يرى المساعد أن هذا الإجراء قد يكون له أثر خارجي أو غير قابل للتراجع (إرسال، حذف، شراء، مشاركة، تغيير إعدادات...)."
                            else -> "العنصر المستهدف يبدو حساساً (إرسال / حذف / دفع / خروج...)."
                        }
                    )
                    if (typedText != null) {
                        append("\nالنص المطلوب كتابته:\n«${RiskHeuristics.preview(typedText.orEmpty())}»")
                    }
                }
                SkyCore.update {
                    it.copy(
                        phase = AgentPhase.WAITING_CONFIRM,
                        statusLine = "بانتظار تأكيدك",
                        step = step,
                        lastLatencyMs = apiMs,
                        pending = PendingConfirmation(
                            summary = summary,
                            detail = detail,
                            targetLabel = targetName.orEmpty(),
                            typedText = typedText,
                            everyStep = reasonKey == "every_step",
                            risk = risk
                        )
                    )
                }
                if (targetRect != null && action != DecisionProtocol.ACTION_OPEN_APP) {
                    overlays.moveCursorTo(targetX, targetY, prefs.cursorDurationMs.toLong(), targetRect, RiskHeuristics.actionLabel(action))
                }
                tts.speak(prefs, "أحتاج تأكيدك قبل المتابعة")
                openPanel("confirm")
                val gate = CompletableDeferred<Boolean>()
                confirmDeferred = gate
                val allowed = try {
                    gate.await()
                } finally {
                    if (confirmDeferred === gate) confirmDeferred = null
                }
                currentCoroutineContext().ensureActive()
                SkyCore.update { it.copy(pending = null) }
                overlays.clearTarget()
                if (!allowed) {
                    SkyCore.update {
                        it.copy(
                            phase = AgentPhase.CANCELLED,
                            statusLine = "أُلغي الإجراء",
                            noticeTitle = "أُلغي الإجراء",
                            noticeMessage = "لم أنفّذ «$summary» بناءً على قرارك. لم يتغيّر شيء على الشاشة."
                        )
                    }
                    tts.speak(prefs, "حسناً، ألغيت الإجراء")
                    return
                }
                awaitPanelClosed(850L)
                awaitPauseIfNeeded()
            } else {
                SkyCore.update { it.copy(pending = null) }
            }

            // 5. Execute the action with visible cursor feedback.
            SkyCore.update {
                it.copy(
                    phase = AgentPhase.ACTING,
                    statusLine = "أنفّذ: ${RiskHeuristics.actionLabel(action)}",
                    step = step
                )
            }
            val patient = prefs.patientMode
            val cursorMs = (if (fastest) minOf(prefs.cursorDurationMs, 120) else prefs.cursorDurationMs).toLong()
            var ok = true
            var failure: String? = null
            var detailForStep = targetDetail
            // Adaptive settle pacing: the screen must be quiet (no accessibility events from the
            // foreground app) before the next screenshot. Caps keep constantly animating apps
            // from blocking forever, while slow devices get generous patience.
            val quietMs = when {
                patient -> 620L
                fastest -> 260L
                else -> 340L
            }
            var settleMin = if (patient) 380L else if (fastest) 150L else 190L
            var settleMax = if (patient) 4200L else if (fastest) 2200L else 2800L
            var waitOnlyMs = 0L

            when (action) {
                DecisionProtocol.ACTION_TAP -> {
                    overlays.moveCursorTo(targetX, targetY, cursorMs, targetRect, RiskHeuristics.actionLabel(action))
                    delay(cursorMs + 25L)
                    overlays.ripple(targetX, targetY, EffectCanvasView.COLOR_CYAN)
                    ok = withPassThrough {
                        if (targetNode != null) executor.clickNode(targetNode) else executor.tapPoint(targetX, targetY)
                    }
                    if (!ok) failure = "تعذّر النقر على العنصر"
                    // A tap can open a new screen or launch an app; wait for it to settle.
                    settleMin = if (patient) 340L else if (fastest) 130L else 170L
                    settleMax = if (patient) 5200L else if (fastest) 2600L else 3200L
                }
                DecisionProtocol.ACTION_LONG_PRESS -> {
                    overlays.moveCursorTo(targetX, targetY, cursorMs, targetRect, RiskHeuristics.actionLabel(action))
                    delay(cursorMs + 25L)
                    overlays.ripple(targetX, targetY, EffectCanvasView.COLOR_AMBER)
                    ok = withPassThrough {
                        if (targetNode != null) executor.longClickNode(targetNode) else executor.longPressPoint(targetX, targetY)
                    }
                    if (!ok) failure = "تعذّر الضغط المطوّل على العنصر"
                    settleMin = if (patient) 340L else if (fastest) 140L else 180L
                    settleMax = if (patient) 3600L else 2400L
                }
                DecisionProtocol.ACTION_TYPE_TEXT -> {
                    val textToType = typedText.orEmpty()
                    val editableNode = if (targetNode?.editable == true) targetNode else executor.nearestEditable(tree.nodes, targetX, targetY)
                    val cx = (editableNode?.centerX ?: targetX).coerceIn(2, frame.width - 3)
                    val cy = (editableNode?.centerY ?: targetY).coerceIn(2, frame.height - 3)
                    val rect = editableNode?.bounds?.let { intArrayOf(it.left, it.top, it.right, it.bottom) } ?: targetRect
                    detailForStep = if (editableNode != null) {
                        "${editableNode.id} \"${editableNode.displayLabel().replace('"', '\'')}\" ← «${RiskHeuristics.preview(textToType, 60)}»"
                    } else {
                        "$targetDetail ← «${RiskHeuristics.preview(textToType, 60)}»"
                    }
                    overlays.moveCursorTo(cx, cy, cursorMs, rect, "كتابة: $scribeExplanation")
                    delay(cursorMs + 25L)
                    overlays.ripple(cx, cy, EffectCanvasView.COLOR_CYAN)
                    overlays.showLabel("«${RiskHeuristics.preview(textToType)}»", cx, cy, 1500L)
                    val outcome = withPassThrough {
                        executor.inputText(targetNode, editableNode, cx, cy, textToType)
                    }
                    ok = outcome.success
                    if (!ok) failure = outcome.failure ?: "تعذّرت الكتابة في الحقل"
                    settleMin = if (patient) 420L else if (fastest) 190L else 230L
                    settleMax = if (patient) 4000L else 2400L
                }
                DecisionProtocol.ACTION_PRESS_ENTER -> {
                    detailForStep = "-"
                    overlays.showLabel("إدخال / إرسال ⏎", frame.width / 2, (frame.height * 0.6f).toInt().coerceAtLeast(140), 1100L)
                    ok = executor.pressEnter()
                    if (!ok) failure = "لم أجد زر الإدخال/الإرسال — جرّب النقر على زر الإرسال مباشرة"
                    settleMin = if (patient) 360L else if (fastest) 150L else 180L
                    settleMax = if (patient) 4800L else if (fastest) 2600L else 3000L
                }
                DecisionProtocol.ACTION_SCROLL_DOWN,
                DecisionProtocol.ACTION_SCROLL_UP,
                DecisionProtocol.ACTION_SCROLL_LEFT,
                DecisionProtocol.ACTION_SCROLL_RIGHT -> {
                    val horizontal = action == DecisionProtocol.ACTION_SCROLL_RIGHT || action == DecisionProtocol.ACTION_SCROLL_LEFT
                    val screenW = frame.width
                    val screenH = frame.height
                    val margin = 26
                    val span = if (horizontal) {
                        (screenW * 0.28f).toInt().coerceIn(160, 520)
                    } else {
                        (screenH * 0.22f).toInt().coerceIn(200, 560)
                    }
                    var sx = targetX
                    var sy = targetY
                    var ex = targetX
                    var ey = targetY
                    when (action) {
                        DecisionProtocol.ACTION_SCROLL_DOWN -> {
                            // Swipe finger upward to reveal content further down.
                            sx = targetX
                            ex = targetX
                            sy = (targetY + span / 2).coerceAtMost(screenH - margin)
                            ey = (targetY - span / 2).coerceAtLeast(margin)
                            if (sy - ey < span / 2) {
                                sy = (screenH * 0.72f).toInt()
                                ey = (screenH * 0.30f).toInt()
                            }
                        }
                        DecisionProtocol.ACTION_SCROLL_UP -> {
                            sx = targetX
                            ex = targetX
                            sy = (targetY - span / 2).coerceAtLeast(margin)
                            ey = (targetY + span / 2).coerceAtMost(screenH - margin)
                            if (ey - sy < span / 2) {
                                sy = (screenH * 0.30f).toInt()
                                ey = (screenH * 0.72f).toInt()
                            }
                        }
                        DecisionProtocol.ACTION_SCROLL_RIGHT -> {
                            // Reveal content to the right: swipe finger leftward.
                            sy = targetY
                            ey = targetY
                            sx = (targetX + span / 2).coerceAtMost(screenW - margin)
                            ex = (targetX - span / 2).coerceAtLeast(margin)
                            if (sx - ex < span / 2) {
                                sx = (screenW * 0.76f).toInt()
                                ex = (screenW * 0.26f).toInt()
                            }
                        }
                        DecisionProtocol.ACTION_SCROLL_LEFT -> {
                            sy = targetY
                            ey = targetY
                            sx = (targetX - span / 2).coerceAtLeast(margin)
                            ex = (targetX + span / 2).coerceAtMost(screenW - margin)
                            if (ex - sx < span / 2) {
                                sx = (screenW * 0.26f).toInt()
                                ex = (screenW * 0.76f).toInt()
                            }
                        }
                    }
                    overlays.showLabel(RiskHeuristics.actionLabel(action), targetX, targetY, 900L)
                    val dur = if (fastest) 170L else 250L
                    ok = withPassThrough { executor.swipe(sx, sy, ex, ey, dur) }
                    if (!ok) failure = "تعذّر تنفيذ التمرير"
                    settleMin = if (patient) 280L else if (fastest) 90L else 120L
                    settleMax = if (patient) 3200L else if (fastest) 1400L else 1800L
                }
                DecisionProtocol.ACTION_BACK -> {
                    detailForStep = "-"
                    overlays.showLabel("رجوع", frame.width / 2, (frame.height - 170).coerceAtLeast(140), 850L)
                    ok = executor.globalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    if (!ok) failure = "تعذّر تنفيذ زر الرجوع"
                    settleMin = if (patient) 420L else if (fastest) 180L else 210L
                    settleMax = if (patient) 4200L else 2600L
                }
                DecisionProtocol.ACTION_HOME -> {
                    detailForStep = "-"
                    ok = executor.globalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    if (!ok) failure = "تعذّر الانتقال للشاشة الرئيسية"
                    settleMin = if (patient) 420L else if (fastest) 180L else 210L
                    settleMax = if (patient) 4600L else 2800L
                }
                DecisionProtocol.ACTION_RECENTS -> {
                    detailForStep = "-"
                    ok = executor.globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                    if (!ok) failure = "تعذّر فتح قائمة التطبيقات الأخيرة"
                    settleMin = if (patient) 420L else if (fastest) 180L else 210L
                    settleMax = if (patient) 4600L else 2800L
                }
                DecisionProtocol.ACTION_OPEN_APP -> {
                    val pkg = openAppPkg
                    detailForStep = openAppLabel?.let { "$it ($pkg)" } ?: "-"
                    overlays.showLabel("فتح ${openAppLabel ?: "التطبيق"}", frame.width / 2, (frame.height * 0.5f).toInt(), 1400L)
                    ok = pkg != null && appRegistry.launch(pkg)
                    if (!ok) failure = "تعذّر فتح التطبيق المحدد"
                    if (ok && pkg != null) {
                        // Cold starts on slow devices can take several seconds; wait until the
                        // requested app is actually in front instead of screenshotting the launcher.
                        SkyCore.update { it.copy(statusLine = "أنتظر فتح ${openAppLabel ?: "التطبيق"}…") }
                        awaitAppInForeground(pkg, if (patient) 8500L else 5500L)
                    }
                    settleMin = if (patient) 240L else if (fastest) 150L else 180L
                    settleMax = if (patient) 4500L else 2600L
                }
                DecisionProtocol.ACTION_WAIT -> {
                    detailForStep = "-"
                    overlays.showLabel("انتظار…", frame.width / 2, (frame.height * 0.5f).toInt(), 1000L)
                    ok = true
                    waitOnlyMs = if (patient) 1700L else if (fastest) 650L else 950L
                    settleMin = 0L
                    settleMax = 1500L
                }
                else -> {
                    ok = false
                    failure = "إجراء غير مدعوم"
                }
            }

            // 6. Record the step and settle before the next screenshot.
            val totalMs = SystemClock.elapsedRealtime() - totalStart
            val rec = StepRecord(
                index = step,
                actionCode = action,
                label = RiskHeuristics.actionLabel(action),
                detail = detailForStep,
                outcome = if (ok) "تم" else (failure ?: "فشل"),
                changed = null,
                apiMs = apiMs,
                totalMs = totalMs
            )
            SkyCore.update { st -> st.copy(steps = (st.steps + rec).takeLast(80)) }
            advice = if (!ok) {
                "The previous action failed: ${failure ?: "unknown failure"}. Inspect the screen and choose a different approach (tap the field or button directly, close the keyboard, or ask the user)."
            } else {
                when (action) {
                    DecisionProtocol.ACTION_OPEN_APP -> "Verify that the intended app actually opened. If a chooser or another screen appeared, adapt."
                    DecisionProtocol.ACTION_BACK, DecisionProtocol.ACTION_HOME -> "The screen probably changed to a previous/home screen. Re-orient yourself before acting."
                    else -> null
                }
            }
            if (loopKey == lastActionKey) repeatCount++ else {
                repeatCount = 0
                lastActionKey = loopKey
            }
            if (repeatCount >= 1) {
                advice = "You already repeated the exact same action on the same target ${repeatCount + 1} times. If nothing changes, pick a genuinely different action or target, scroll, press Back, or ask the user."
            }
            if (!isWaitAction) {
                if (!stuckKeys.contains(loopKey)) stuckKeys.add(loopKey)
                recentVisits.addLast(pairKey)
                while (recentVisits.size > 12) recentVisits.removeFirst()
                duplicateBlocks = 0
                if (priorVisits == 1) {
                    val warn = "Earlier you already performed this exact action on this same screen and came back to it. If this attempt does not change the screen, do NOT repeat it — switch to a different approach or ask the user."
                    advice = if (advice.isNullOrBlank()) warn else "$advice $warn"
                }
            }

            // 6b. Wait until the foreground app settles (or the action-specific cap is reached).
            if (waitOnlyMs > 0L) {
                SkyCore.update { it.copy(statusLine = "أنتظر قليلاً…") }
                delay(waitOnlyMs)
                awaitUiIdle(0L, quietMs, settleMax)
            } else {
                SkyCore.update { it.copy(statusLine = "أنتظر استقرار الشاشة…") }
                awaitUiIdle(settleMin, quietMs, settleMax)
            }
        }
    }

    // ------------------------------------------------------------- helpers

    /**
     * Waits [minDelayMs], then keeps waiting until the foreground app has produced no
     * accessibility events for [quietMs], or until [maxWaitMs] elapses (so a video or constant
     * animation cannot block the agent forever).
     */
    private suspend fun awaitUiIdle(minDelayMs: Long, quietMs: Long, maxWaitMs: Long) {
        if (minDelayMs > 0L) delay(minDelayMs)
        val deadline = SystemClock.uptimeMillis() + maxWaitMs.coerceAtLeast(0L)
        while (SystemClock.uptimeMillis() < deadline) {
            if (service.millisSinceLastUiEvent() >= quietMs) return
            delay(70L)
        }
    }

    /** Polls until [pkg] is the foreground app or [timeoutMs] elapses. */
    private suspend fun awaitAppInForeground(pkg: String, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs.coerceAtLeast(0L)
        while (true) {
            if (service.activeWindowPackage() == pkg) return true
            if (SystemClock.uptimeMillis() >= deadline) return false
            delay(130L)
        }
    }

    private suspend fun captureForDecision(fastest: Boolean): CaptureResult {
        var last: CaptureResult? = null
        for (attempt in 0 until 3) {
            val res = frameGrabber.capture(
                fastest = fastest,
                beforeShot = {
                    overlays.setCaptureHidden(true)
                    delay(if (fastest) 34L else 42L)
                },
                afterShot = { overlays.setCaptureHidden(false) }
            )
            last = res
            if (res is CaptureResult.Success) {
                if (res.frame.tree.packageName != service.packageName) return res
                // SkyDroid's own UI may still be fading out (panel closing…). Give it a moment;
                // if it persists, the caller leaves our UI via Home and retries.
                delay(220L)
            } else {
                return res
            }
        }
        return last ?: CaptureResult.Failure(secure = false, code = -1)
    }

    private suspend fun awaitPauseIfNeeded() {
        if (!pauseRequested) return
        val gate = CompletableDeferred<Unit>()
        pauseDeferred = gate
        overlays.clearTarget()
        SkyCore.update { it.copy(phase = AgentPhase.PAUSED, statusLine = "متوقف مؤقتاً — اضغط متابعة") }
        try {
            gate.await()
        } finally {
            if (pauseDeferred === gate) pauseDeferred = null
        }
        currentCoroutineContext().ensureActive()
        SkyCore.update { it.copy(phase = AgentPhase.THINKING, statusLine = "أستأنف العمل…") }
    }

    private suspend fun awaitPanelClosed(timeoutMs: Long) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SkyCore.panelVisible.value && SystemClock.uptimeMillis() < deadline) delay(30L)
        if (SystemClock.uptimeMillis() < deadline) delay(90L)
    }

    /**
     * Launches the app named by an "open/افتح <app>" request before any model call, when
     * the target resolves to an installed app. Returns the app label when launched.
     */
    private fun prelaunchOpenApp(goal: String): String? {
        val clause = EagerCommand.firstActionableClause(goal) ?: goal
        val target = EagerCommand.openAppTarget(clause) ?: return null
        val sysOpt = InstantCommands.matchSystemOption(target)
        if (sysOpt != null && sysOpt != "settings") {
            return if (appRegistry.openSystemOption(sysOpt)) appRegistry.systemOptionLabel(sysOpt) else null
        }
        val app = appRegistry.resolve(target) ?: return null
        return if (appRegistry.launch(app.packageName)) app.label else null
    }

    private suspend fun waitForUser(title: String, message: String, speak: String): String? {
        overlays.clearTarget()
        SkyCore.update {
            it.copy(
                phase = AgentPhase.WAITING_USER,
                statusLine = title,
                noticeTitle = title,
                noticeMessage = message,
                pending = null,
                errorMessage = null
            )
        }
        tts.speak(prefs, speak)
        openPanel("attention")
        val gate = CompletableDeferred<String?>()
        userDeferred = gate
        val reply = try {
            gate.await()
        } finally {
            if (userDeferred === gate) userDeferred = null
        }
        currentCoroutineContext().ensureActive()
        SkyCore.update {
            it.copy(
                noticeTitle = null,
                noticeMessage = null,
                errorMessage = null,
                phase = AgentPhase.THINKING,
                statusLine = "أستأنف العمل…"
            )
        }
        awaitPanelClosed(850L)
        return reply
    }

    private fun completeTask(title: String, message: String, speak: Boolean = true) {
        overlays.clearTarget()
        SkyCore.update {
            it.copy(
                phase = AgentPhase.COMPLETED,
                pending = null,
                statusLine = title,
                noticeTitle = title,
                noticeMessage = message,
                errorMessage = null
            )
        }
        if (speak) tts.speak(prefs, "تمت المهمة بنجاح")
    }

    private fun failTask(title: String, message: String) {
        overlays.clearTarget()
        SkyCore.update {
            it.copy(
                phase = AgentPhase.ERROR,
                pending = null,
                statusLine = title,
                noticeTitle = title,
                noticeMessage = message,
                errorMessage = message
            )
        }
        tts.speak(prefs, "حدث خطأ")
        openPanel("attention")
    }

    private suspend fun <T> withPassThrough(block: suspend () -> T): T {
        overlays.setActionPassThrough(true)
        delay(22L)
        return try {
            block()
        } finally {
            overlays.setActionPassThrough(false)
        }
    }

    private fun buildAdvice(base: String?, noChangeStreak: Int, repeatCount: Int): String? {
        val parts = ArrayList<String>(3)
        if (!base.isNullOrBlank()) parts.add(base)
        if (noChangeStreak >= 2) {
            parts.add("The last $noChangeStreak action(s) produced no visible change. Do not repeat the same action; try a different target, scroll, press Back, or ask the user.")
        }
        if (repeatCount >= 1) {
            parts.add("The same action was just repeated. Prefer a different action or target.")
        }
        return parts.joinToString(" ").ifBlank { null }
    }

    companion object {
        /** How long a finished first clause waits for the user's final transcript. */
        private const val EAGER_GRACE_MS = 2200L
    }
}
