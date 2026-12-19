package com.pcpower.remote

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class Phase { UNKNOWN, UNREACHABLE, OFF, WAKING, ON, SHUTTING_DOWN }

data class UiState(
    val settings: AppSettings = AppSettings(),
    val phase: Phase = Phase.UNKNOWN,
    val hostname: String? = null,
    val agentRunning: Boolean = false,
    val countdown: Int = 0,
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

class PowerViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val _state = MutableStateFlow(UiState(settings = store.load()))
    val state: StateFlow<UiState> = _state

    private var pollJob: Job? = null
    private var actionJob: Job? = null

    private fun client() = _state.value.settings.let { RelayClient(it.relayUrl, it.token) }

    fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = viewModelScope.launch {
            while (isActive) {
                refresh()
                delay(5000)
            }
        }
    }

    fun stopPolling() { pollJob?.cancel() }

    suspend fun refresh() {
        val s = _state.value
        if (!s.settings.isConfigured) {
            _state.update { it.copy(phase = Phase.UNKNOWN) }
            return
        }
        try {
            val st = client().status()
            _state.update { cur ->
                val phase = when {
                    // Keep transient phases until the PC actually changes state.
                    cur.phase == Phase.WAKING && st.power == Power.OFF -> Phase.WAKING
                    st.power == Power.ON && st.pendingShutdown -> Phase.SHUTTING_DOWN
                    st.power == Power.ON -> Phase.ON
                    else -> Phase.OFF
                }
                cur.copy(
                    phase = phase,
                    hostname = st.hostname ?: cur.hostname,
                    agentRunning = st.agent,
                    error = null,
                    message = if (cur.phase == Phase.WAKING && phase == Phase.ON) "PC가 켜졌습니다" else cur.message,
                )
            }
        } catch (e: RelayException) {
            _state.update { it.copy(phase = Phase.UNREACHABLE, error = e.message) }
        }
    }

    fun wake() {
        if (actionJob?.isActive == true) return
        actionJob = viewModelScope.launch {
            _state.update { it.copy(busy = true, message = null, error = null) }
            try {
                client().wake()
                _state.update { it.copy(phase = Phase.WAKING, message = "켜기 신호를 보냈습니다") }
                // Watch for the PC coming up for up to 2 minutes.
                repeat(40) {
                    delay(3000)
                    refresh()
                    if (_state.value.phase == Phase.ON) return@launch
                }
                _state.update {
                    it.copy(phase = Phase.OFF, error = "2분 안에 PC가 켜지지 않았습니다. BIOS·랜카드 설정을 확인하세요")
                }
            } catch (e: RelayException) {
                _state.update { it.copy(error = e.message) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun shutdown() {
        if (actionJob?.isActive == true) return
        val delaySec = _state.value.settings.shutdownDelaySeconds
        actionJob = viewModelScope.launch {
            _state.update { it.copy(busy = true, message = null, error = null) }
            try {
                client().shutdown(delaySec)
                _state.update { it.copy(phase = Phase.SHUTTING_DOWN, countdown = delaySec, busy = false) }
                var left = delaySec
                while (left > 0 && _state.value.phase == Phase.SHUTTING_DOWN) {
                    delay(1000)
                    left--
                    _state.update { it.copy(countdown = left) }
                }
                if (_state.value.phase == Phase.SHUTTING_DOWN) {
                    _state.update { it.copy(message = "PC를 끄는 중입니다") }
                    repeat(30) {
                        delay(3000)
                        refresh()
                        if (_state.value.phase == Phase.OFF) {
                            _state.update { it.copy(message = "PC가 꺼졌습니다") }
                            return@launch
                        }
                    }
                }
            } catch (e: RelayException) {
                _state.update { it.copy(error = e.message) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun cancelShutdown() {
        viewModelScope.launch {
            actionJob?.cancel()
            try {
                client().cancelShutdown()
                _state.update { it.copy(phase = Phase.ON, countdown = 0, busy = false, message = "종료를 취소했습니다") }
            } catch (e: RelayException) {
                _state.update { it.copy(error = e.message, busy = false) }
            }
        }
    }

    fun clearMessage() { _state.update { it.copy(message = null) } }

    fun saveSettings(s: AppSettings) {
        val fixed = s.copy(relayUrl = normalizeUrl(s.relayUrl))
        store.save(fixed)
        _state.update { it.copy(settings = fixed, phase = Phase.UNKNOWN, error = null) }
        viewModelScope.launch { refresh() }
    }

    /** Returns null on success, or an error message. */
    suspend fun testConnection(s: AppSettings): String? = try {
        val st = RelayClient(normalizeUrl(s.relayUrl), s.token.trim()).status()
        null.also {
            _state.update {
                it.copy(message = if (st.power == Power.ON) "연결 성공 · PC 켜짐" else "연결 성공 · PC 꺼짐")
            }
        }
    } catch (e: RelayException) {
        e.message
    }
}
