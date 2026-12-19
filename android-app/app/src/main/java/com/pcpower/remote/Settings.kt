package com.pcpower.remote

import android.content.Context

data class AppSettings(
    val relayUrl: String = "",
    val token: String = "",
    val shutdownDelaySeconds: Int = 10,
) {
    val isConfigured get() = relayUrl.isNotBlank() && token.isNotBlank()
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load() = AppSettings(
        relayUrl = prefs.getString("relayUrl", "") ?: "",
        token = prefs.getString("token", "") ?: "",
        shutdownDelaySeconds = prefs.getInt("shutdownDelay", 10),
    )

    fun save(s: AppSettings) {
        prefs.edit()
            .putString("relayUrl", s.relayUrl.trim())
            .putString("token", s.token.trim())
            .putInt("shutdownDelay", s.shutdownDelaySeconds)
            .apply()
    }
}

/** "100.101.102.103:8787" -> "http://100.101.102.103:8787" */
fun normalizeUrl(input: String): String {
    val t = input.trim()
    if (t.isEmpty()) return t
    val withScheme = if (t.startsWith("http://") || t.startsWith("https://")) t else "http://$t"
    val hostPart = withScheme.substringAfter("://").substringBefore('/')
    return if (':' in hostPart) withScheme else withScheme.trimEnd('/') + ":8787"
}
