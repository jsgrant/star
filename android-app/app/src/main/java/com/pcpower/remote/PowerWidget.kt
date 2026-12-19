package com.pcpower.remote

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 홈 화면 위젯: '켜기'는 바로 켜기 신호를 보내고,
 * '끄기'는 실수로 끄지 않도록 앱을 열어 확인 창을 띄웁니다.
 */
class PowerWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, "PC 상태 확인 중…")
        refreshAsync(context, goAsync())
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_REFRESH -> {
                render(context, "PC 상태 확인 중…")
                refreshAsync(context, goAsync())
            }
            ACTION_WAKE -> {
                val pending = goAsync()
                render(context, "켜기 신호를 보내는 중…")
                scope.launch {
                    try {
                        val s = SettingsStore(context).load()
                        val text = if (!s.isConfigured) "앱에서 먼저 설정하세요" else try {
                            RelayClient(s.relayUrl, s.token).wake()
                            "켜기 신호를 보냈습니다 · 눌러서 새로고침"
                        } catch (e: RelayException) {
                            e.message?.lineSequence()?.first() ?: "실패"
                        }
                        render(context, text)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }

    private fun refreshAsync(context: Context, pending: PendingResult) {
        scope.launch {
            try {
                render(context, statusText(context))
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_WAKE = "com.pcpower.remote.WIDGET_WAKE"
        const val ACTION_REFRESH = "com.pcpower.remote.WIDGET_REFRESH"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        suspend fun statusText(context: Context): String {
            val s = SettingsStore(context).load()
            if (!s.isConfigured) return "앱에서 먼저 설정하세요"
            val st = withTimeoutOrNull(8000) {
                runCatching { RelayClient(s.relayUrl, s.token).status() }.getOrNull()
            } ?: return "NAS에 연결되지 않음 · 눌러서 새로고침"
            return when {
                st.power == Power.ON && st.pendingShutdown -> "● PC 끄는 중"
                st.power == Power.ON -> "● PC 켜짐" + (st.hostname?.let { " · $it" } ?: "")
                else -> "○ PC 꺼짐"
            }
        }

        /** 모든 위젯을 다시 그립니다 (앱에서 상태가 바뀌었을 때도 호출). */
        fun render(context: Context, status: String) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, PowerWidget::class.java))
            if (ids.isEmpty()) return
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            fun broadcast(action: String, code: Int) = PendingIntent.getBroadcast(
                context, code, Intent(context, PowerWidget::class.java).setAction(action), flags,
            )
            val confirmOff = PendingIntent.getActivity(
                context, 3,
                Intent(context, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_CONFIRM_SHUTDOWN, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                flags,
            )
            val views = RemoteViews(context.packageName, R.layout.widget_power).apply {
                setTextViewText(R.id.widget_status, status)
                setOnClickPendingIntent(R.id.widget_status, broadcast(ACTION_REFRESH, 1))
                setOnClickPendingIntent(R.id.widget_on, broadcast(ACTION_WAKE, 2))
                setOnClickPendingIntent(R.id.widget_off, confirmOff)
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
