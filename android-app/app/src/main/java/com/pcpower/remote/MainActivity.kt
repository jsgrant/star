package com.pcpower.remote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pcpower.remote.ui.AppTheme
import com.pcpower.remote.ui.HomeScreen
import com.pcpower.remote.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    private val vm: PowerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                var showSettings by remember { mutableStateOf(!state.settings.isConfigured) }
                if (showSettings) {
                    BackHandler(enabled = state.settings.isConfigured) { showSettings = false }
                    SettingsScreen(
                        initial = state.settings,
                        canGoBack = state.settings.isConfigured,
                        onBack = { showSettings = false },
                        onTest = vm::testConnection,
                        onSave = { vm.saveSettings(it); showSettings = false },
                    )
                } else {
                    HomeScreen(
                        state = state,
                        onWake = vm::wake,
                        onShutdown = vm::shutdown,
                        onCancelShutdown = vm::cancelShutdown,
                        onOpenSettings = { showSettings = true },
                        onMessageShown = vm::clearMessage,
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.startPolling()
    }

    override fun onStop() {
        vm.stopPolling()
        super.onStop()
    }
}
