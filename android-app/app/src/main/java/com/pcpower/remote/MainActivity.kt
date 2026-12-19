package com.pcpower.remote

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pcpower.remote.ui.AppTheme
import com.pcpower.remote.ui.AppsScreen
import com.pcpower.remote.ui.HomeScreen
import com.pcpower.remote.ui.Palette
import com.pcpower.remote.ui.RemoteScreen
import com.pcpower.remote.ui.SettingsScreen
import kotlinx.coroutines.delay

private enum class Tab(val label: String, val icon: String) {
    HOME("홈", "⏻"), APPS("프로그램", "▦"), SCREEN("PC 화면", "🖥"), SETTINGS("설정", "⚙")
}

class MainActivity : ComponentActivity() {
    private val vm: PowerViewModel by viewModels()
    private var confirmShutdownRequest by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            AppTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                var tab by rememberSaveable { mutableStateOf(if (state.settings.isConfigured) Tab.HOME else Tab.SETTINGS) }
                if (confirmShutdownRequest && tab != Tab.HOME) tab = Tab.HOME
                BackHandler(enabled = tab != Tab.HOME && state.settings.isConfigured) { tab = Tab.HOME }

                LaunchedEffect(state.message) {
                    if (state.message != null) {
                        delay(3500)
                        vm.clearMessage()
                    }
                }

                Column(Modifier.fillMaxSize().background(Palette.Bg)) {
                    Box(Modifier.weight(1f)) {
                        val pcReady = state.phase == Phase.ON && state.agentRunning
                        when (tab) {
                            Tab.HOME -> HomeScreen(
                                state = state,
                                onWake = vm::wake,
                                onShutdown = vm::shutdownNow,
                                onRestart = { vm.powerOff(restart = true, delaySeconds = it) },
                                onSchedule = { vm.powerOff(restart = false, delaySeconds = it) },
                                onSleep = vm::sleep,
                                onLock = vm::lock,
                                onCancelShutdown = vm::cancelShutdown,
                                onOpenSettings = { tab = Tab.SETTINGS },
                                shutdownConfirmRequested = confirmShutdownRequest,
                                onShutdownConfirmShown = { confirmShutdownRequest = false },
                            )
                            Tab.APPS -> Box(Modifier.statusBarsPadding()) {
                                AppsScreen(
                                    apps = state.apps,
                                    error = state.appsError,
                                    pcReady = pcReady,
                                    client = vm::client,
                                    onLoad = vm::loadApps,
                                    onLaunch = vm::launch,
                                )
                            }
                            Tab.SCREEN -> Box(Modifier.statusBarsPadding()) {
                                RemoteScreen(
                                    client = vm::client,
                                    pcOn = state.phase == Phase.ON || state.phase == Phase.SHUTTING_DOWN,
                                    available = state.screenAvailable,
                                    onMessage = vm::showMessage,
                                )
                            }
                            Tab.SETTINGS -> SettingsScreen(
                                initial = state.settings,
                                canGoBack = false,
                                onBack = {},
                                onTest = vm::testConnection,
                                onSave = { vm.saveSettings(it); tab = Tab.HOME },
                            )
                        }
                        val toast = state.message
                        if (toast != null) {
                            Text(
                                toast,
                                color = Palette.Text,
                                fontSize = 15.sp,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(start = 24.dp, end = 24.dp, bottom = 16.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color(0xEE1C2624))
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                            )
                        }
                    }
                    NavigationBar(containerColor = Palette.Card, tonalElevation = 0.dp) {
                        Tab.entries.forEach { t ->
                            NavigationBarItem(
                                selected = tab == t,
                                onClick = { if (state.settings.isConfigured || t == Tab.SETTINGS) tab = t },
                                icon = { Text(t.icon, fontSize = 20.sp) },
                                label = { Text(t.label, fontSize = 12.sp) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedTextColor = Palette.Green,
                                    unselectedTextColor = Palette.Sub,
                                    indicatorColor = Palette.CardBorder,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_CONFIRM_SHUTDOWN, false) == true) {
            confirmShutdownRequest = true
            intent.removeExtra(EXTRA_CONFIRM_SHUTDOWN)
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

    companion object {
        const val EXTRA_CONFIRM_SHUTDOWN = "confirm_shutdown"
    }
}
