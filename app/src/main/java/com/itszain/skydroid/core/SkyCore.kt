package com.itszain.skydroid.core

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process bridge between the accessibility service (overlays + agent engine),
 * the voice service, the home activity and the floating panel activity.
 */
object SkyCore {
    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    private val _voice = MutableStateFlow(VoiceUiState())
    val voice: StateFlow<VoiceUiState> = _voice.asStateFlow()

    /** True while SkyDroid's TTS is producing speech (used for barge-in and echo guards). */
    private val _agentSpeaking = MutableStateFlow(false)
    val agentSpeaking: StateFlow<Boolean> = _agentSpeaking.asStateFlow()

    @Volatile
    private var lastAgentSpeechAt = 0L

    @Volatile
    var lastAgentSpeech: String = ""
        private set

    private val _panelVisible = MutableStateFlow(false)
    val panelVisible: StateFlow<Boolean> = _panelVisible.asStateFlow()

    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    /** Hint for what the floating panel should emphasize when it opens: "panel", "confirm", "attention". */
    private val _panelMode = MutableStateFlow("panel")
    val panelMode: StateFlow<String> = _panelMode.asStateFlow()

    @Volatile
    var controller: SkyController? = null

    fun requestPanel(mode: String) {
        _panelMode.value = mode
    }

    fun update(transform: (AgentUiState) -> AgentUiState) {
        _state.value = transform(_state.value)
    }

    fun setState(newState: AgentUiState) {
        _state.value = newState
    }

    fun updateVoice(transform: (VoiceUiState) -> VoiceUiState) {
        _voice.value = transform(_voice.value)
    }

    fun setAgentSpeaking(speaking: Boolean) {
        _agentSpeaking.value = speaking
        // Also stamp when speech ends so the echo guard still remembers what was just said.
        lastAgentSpeechAt = SystemClock.elapsedRealtime()
    }

    fun setAgentSpeech(text: String) {
        lastAgentSpeech = text
        setAgentSpeaking(true)
    }

    /** Milliseconds since SkyDroid last spoke; large when it has never spoken. */
    fun msSinceAgentSpeech(): Long {
        val t = lastAgentSpeechAt
        if (t == 0L) return Long.MAX_VALUE / 4
        return (SystemClock.elapsedRealtime() - t).coerceAtLeast(0L)
    }

    fun setServiceConnected(connected: Boolean) {
        _serviceConnected.value = connected
        if (!connected) {
            controller = null
            _panelVisible.value = false
        }
    }

    fun setPanelVisible(visible: Boolean) {
        _panelVisible.value = visible
    }
}
