package com.itszain.skydroid.core

enum class AgentPhase {
    IDLE,
    THINKING,
    ACTING,
    WAITING_CONFIRM,
    PAUSED,
    WAITING_USER,
    COMPLETED,
    ERROR,
    CANCELLED,
    REFUSED;

    val isActive: Boolean
        get() = this == THINKING || this == ACTING || this == WAITING_CONFIRM || this == PAUSED || this == WAITING_USER

    val isTerminal: Boolean
        get() = this == COMPLETED || this == ERROR || this == CANCELLED || this == REFUSED
}

data class StepRecord(
    val index: Int,
    val actionCode: String,
    val label: String,
    val detail: String? = null,
    val outcome: String = "تم",
    val changed: Boolean? = null,
    val apiMs: Long = 0L,
    val totalMs: Long = 0L
)

data class PendingConfirmation(
    val summary: String,
    val detail: String,
    val targetLabel: String = "",
    val typedText: String? = null,
    val everyStep: Boolean = false,
    val risk: String = "confirm"
)

data class AgentUiState(
    val phase: AgentPhase = AgentPhase.IDLE,
    val goal: String = "",
    val guidance: String = "",
    val step: Int = 0,
    val maxSteps: Int = 25,
    val statusLine: String = "جاهز",
    val lastLatencyMs: Long? = null,
    val decisionModel: String = Prefs.MODEL_DECISION_2,
    val speedMode: String = Prefs.SPEED_DEFAULT,
    val steps: List<StepRecord> = emptyList(),
    val pending: PendingConfirmation? = null,
    val noticeTitle: String? = null,
    val noticeMessage: String? = null,
    val errorMessage: String? = null,
    val startedAtMs: Long = 0L,
    val elapsedMs: Long = 0L,
    val noChangeStreak: Int = 0
)

/** Live state of the always-on voice conversation, shared by the service and the UI. */
data class VoiceUiState(
    val listening: Boolean = false,
    val partial: String = "",
    val error: String? = null,
    /** True while the agent is already executing the first clause of a sentence still being spoken. */
    val eagerActive: Boolean = false,
    val lastHeard: String = "",
    /** Timestamp when [lastHeard] was captured so the bottom orb can briefly display then clear it. */
    val lastHeardAtMs: Long = 0L,
    /** Normalized microphone level (0..1) used to animate the floating bottom circle. */
    val micLevel: Float = 0f,
    /** Short label of the active STT backend (e.g. "Gemini Live", "Gemini Flash VAD", "Android"). */
    val backend: String = ""
)

interface SkyController {
    /**
     * Starts a task. [eager] means the goal is only the first complete clause of a sentence
     * the user is still speaking; the agent starts immediately and listens for the rest.
     */
    fun startTask(goal: String, initialDelayMs: Long = 650L, eager: Boolean = false)
    fun stopTask(userMessage: String = "تم إيقاف المهمة")
    fun togglePause()
    fun addGuidance(text: String)
    fun confirmPending(allow: Boolean)
    fun continueAfterUser(reply: String? = null)
    fun retry()
    fun dismissResult()
    fun openPanel(mode: String = "panel")
    fun onPanelVisibilityChanged(visible: Boolean)
    fun onPanelDestroyed()

    /** Called with the final transcript of a sentence whose first clause already started a task. */
    fun finishEagerListening(finalText: String) {}
    /** Stops any spoken reply immediately (barge-in). */
    fun stopSpeaking() {}
    /** Shows a brief status toast/caption on the floating bottom voice orb without opening a panel. */
    fun flashOrbStatus(text: String, isError: Boolean = false) {}
    /** Executes a local Freefall-style instant command with no model call. Returns true if handled. */
    fun runInstantCommand(text: String): Boolean = false
}
