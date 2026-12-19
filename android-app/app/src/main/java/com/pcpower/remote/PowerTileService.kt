package com.pcpower.remote

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 알림창 빠른 설정 타일: PC가 꺼져 있으면 누르면 켜고,
 * 켜져 있으면 앱을 열어 끄기 확인 창을 띄웁니다.
 */
class PowerTileService : TileService() {
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var power: Power? = null

    override fun onStartListening() {
        super.onStartListening()
        update(Tile.STATE_UNAVAILABLE, "확인 중…")
        job?.cancel()
        job = scope.launch {
            val s = SettingsStore(this@PowerTileService).load()
            if (!s.isConfigured) {
                update(Tile.STATE_INACTIVE, "설정 필요")
                return@launch
            }
            try {
                val st = RelayClient(s.relayUrl, s.token).status()
                power = st.power
                if (st.power == Power.ON) update(Tile.STATE_ACTIVE, "켜짐 · 누르면 끄기")
                else update(Tile.STATE_INACTIVE, "꺼짐 · 누르면 켜기")
            } catch (e: RelayException) {
                power = null
                update(Tile.STATE_INACTIVE, "NAS 연결 안 됨")
            }
        }
    }

    override fun onStopListening() {
        job?.cancel()
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        when (power) {
            Power.OFF -> {
                update(Tile.STATE_ACTIVE, "켜는 중…")
                scope.launch {
                    val s = SettingsStore(this@PowerTileService).load()
                    try {
                        RelayClient(s.relayUrl, s.token).wake()
                        update(Tile.STATE_ACTIVE, "켜기 신호 보냄")
                    } catch (e: RelayException) {
                        update(Tile.STATE_INACTIVE, "실패")
                    }
                }
            }
            else -> openApp(confirmShutdown = power == Power.ON)
        }
    }

    private fun openApp(confirmShutdown: Boolean) {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_CONFIRM_SHUTDOWN, confirmShutdown)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 10, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun update(state: Int, subtitle: String) {
        val tile = qsTile ?: return
        tile.state = state
        tile.label = getString(R.string.tile_label)
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = subtitle else tile.label = "PC $subtitle"
        tile.updateTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
