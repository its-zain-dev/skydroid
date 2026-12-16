package com.itszain.skydroid.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process bridge between the accessibility service (overlays + agent engine),
 * the home activity and the floating panel activity.
 */
object SkyCore {
    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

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
