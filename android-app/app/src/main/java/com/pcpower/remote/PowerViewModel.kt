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
    val agentError: String? = null,
    val screenAvailable: Boolean = false,
    /** "shutdown" 또는 "restart" (SHUTTING_DOWN 일 때) */
    val pendingAction: String = "shutdown",
    /** 예약된 종료 시각 (epoch ms), 없으면 null */
    val shutdownAtMs: Long? = null,
    val metrics: Metrics? = null,
    val apps: List<PcApp>? = null,
    val appsError: String? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

class PowerViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val _state = MutableStateFlow(UiState(settings = store.load()))
    val state: StateFlow<UiState> = _state

    private var pollJob: Job? = null
    private var metricsJob: Job? = null
    private var actionJob: Job? = null

    fun client() = _state.value.settings.let { RelayClient(it.relayUrl, it.token) }

    fun startPolling() {
        if (pollJob?.isActive != true) {
            pollJob = viewModelScope.launch {
                while (isActive) {
                    refresh()
                    delay(5000)
                }
            }
        }
        if (metricsJob?.isActive != true) {
            metricsJob = viewModelScope.launch {
                while (isActive) {
                    val s = _state.value
                    if (s.agentRunning && (s.phase == Phase.ON || s.phase == Phase.SHUTTING_DOWN)) {
                        runCatching { client().metrics() }.onSuccess { m -> _state.update { it.copy(metrics = m) } }
                        delay(2000)
                    } else {
                        if (s.metrics != null && s.phase == Phase.OFF) _state.update { it.copy(metrics = null) }
                        delay(1000)
                    }
                }
            }
        }
    }

    fun stopPolling() {
        pollJob?.cancel()
        metricsJob?.cancel()
    }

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
                    // 종료/다시 시작 명령 직후 PC가 아직 응답하면 '끄는 중' 유지
                    cur.phase == Phase.SHUTTING_DOWN && st.power == Power.ON && !st.agent -> Phase.SHUTTING_DOWN
                    st.power == Power.ON -> Phase.ON
                    else -> Phase.OFF
                }
                cur.copy(
                    phase = phase,
                    hostname = st.hostname ?: cur.hostname,
                    agentRunning = st.agent,
                    agentError = st.agentError,
                    screenAvailable = st.screen,
                    pendingAction = st.pendingAction ?: cur.pendingAction,
                    shutdownAtMs = if (st.pendingShutdown) st.shutdownAtMs else if (phase == Phase.SHUTTING_DOWN) cur.shutdownAtMs else null,
                    error = null,
                    message = when {
                        cur.phase == Phase.WAKING && phase == Phase.ON -> "PC가 켜졌습니다"
                        cur.phase == Phase.SHUTTING_DOWN && phase == Phase.OFF -> "PC가 꺼졌습니다"
                        else -> cur.message
                    },
                )
            }
        } catch (e: RelayException) {
            _state.update { it.copy(phase = Phase.UNREACHABLE, error = e.message) }
        }
    }

    private fun action(block: suspend () -> Unit) {
        if (actionJob?.isActive == true) return
        actionJob = viewModelScope.launch {
            _state.update { it.copy(busy = true, message = null, error = null) }
            try {
                block()
            } catch (e: RelayException) {
                _state.update { it.copy(error = e.message) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun wake() = action {
        client().wake()
        _state.update { it.copy(phase = Phase.WAKING, message = "켜기 신호를 보냈습니다", busy = false) }
        // Watch for the PC coming up for up to 2 minutes.
        repeat(40) {
            delay(3000)
            refresh()
            if (_state.value.phase == Phase.ON) return@action
        }
        _state.update {
            it.copy(phase = Phase.OFF, error = "2분 안에 PC가 켜지지 않았습니다. BIOS·랜카드 설정을 확인하세요")
        }
    }

    /** 종료 또는 다시 시작. delaySeconds 가 길면 '예약 종료'. */
    fun powerOff(restart: Boolean, delaySeconds: Int) = action {
        if (_state.value.phase != Phase.ON) throw RelayException("PC가 켜져 있을 때만 할 수 있습니다")
        if (restart) client().restart(delaySeconds) else client().shutdown(delaySeconds)
        _state.update {
            it.copy(
                phase = Phase.SHUTTING_DOWN,
                pendingAction = if (restart) "restart" else "shutdown",
                shutdownAtMs = System.currentTimeMillis() + delaySeconds * 1000L,
                message = when {
                    delaySeconds >= 60 -> "${formatDuration(delaySeconds)} 뒤에 ${if (restart) "다시 시작" else "종료"}합니다"
                    restart -> "PC를 다시 시작합니다"
                    else -> null
                },
            )
        }
    }

    fun shutdownNow() = powerOff(restart = false, delaySeconds = _state.value.settings.shutdownDelaySeconds)

    fun cancelShutdown() {
        viewModelScope.launch {
            try {
                client().cancelShutdown()
                actionJob?.cancel()
                _state.update {
                    it.copy(phase = Phase.ON, shutdownAtMs = null, busy = false, message = "종료를 취소했습니다")
                }
            } catch (e: RelayException) {
                _state.update { it.copy(error = e.message, busy = false) }
            }
        }
    }

    fun sleep() = action {
        client().sleep()
        _state.update { it.copy(message = "PC를 절전 모드로 전환합니다") }
    }

    fun lock() = action {
        client().lock()
        _state.update { it.copy(message = "PC를 잠갔습니다") }
    }

    fun loadApps() {
        viewModelScope.launch {
            try {
                val list = client().apps()
                _state.update { it.copy(apps = list, appsError = null) }
            } catch (e: RelayException) {
                _state.update { it.copy(appsError = e.message) }
            }
        }
    }

    fun launch(app: PcApp) {
        viewModelScope.launch {
            try {
                client().launch(app.id)
                _state.update { it.copy(message = "${app.name} 실행") }
            } catch (e: RelayException) {
                _state.update { it.copy(message = e.message) }
            }
        }
    }

    fun showMessage(text: String) { _state.update { it.copy(message = text) } }

    fun clearMessage() { _state.update { it.copy(message = null) } }

    fun saveSettings(s: AppSettings) {
        val fixed = s.copy(relayUrl = normalizeUrl(s.relayUrl), token = s.token.trim())
        store.save(fixed)
        _state.update { it.copy(settings = fixed, phase = Phase.UNKNOWN, error = null, apps = null) }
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
    } catch (e: Exception) {
        describe(e)
    }
}

/** 90 -> "1분 30초", 3600 -> "1시간" */
fun formatDuration(seconds: Int): String {
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    return listOfNotNull(
        h.takeIf { it > 0 }?.let { "${it}시간" },
        m.takeIf { it > 0 }?.let { "${it}분" },
        s.takeIf { it > 0 || seconds == 0 }?.let { "${it}초" },
    ).joinToString(" ")
}
