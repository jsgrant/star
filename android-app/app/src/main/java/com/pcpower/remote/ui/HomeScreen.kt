package com.pcpower.remote.ui

import android.content.Context
import android.os.BatteryManager
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.ui.text.input.KeyboardType
import com.pcpower.remote.Phase
import com.pcpower.remote.UiState
import com.pcpower.remote.formatDuration
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun HomeScreen(
    state: UiState,
    onWake: () -> Unit,
    onShutdown: () -> Unit,
    onRestart: (delaySeconds: Int) -> Unit,
    onSchedule: (delaySeconds: Int) -> Unit,
    onSleep: () -> Unit,
    onLock: () -> Unit,
    onCancelShutdown: () -> Unit,
    onOpenSettings: () -> Unit,
    shutdownConfirmRequested: Boolean = false,
    onShutdownConfirmShown: () -> Unit = {},
) {
    var confirmShutdown by remember { mutableStateOf(false) }
    var confirmRestart by remember { mutableStateOf(false) }
    var confirmSleep by remember { mutableStateOf(false) }
    var showSchedule by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current

    // 위젯/빠른 설정 타일의 '끄기'로 앱이 열린 경우 확인 창을 바로 띄움
    LaunchedEffect(shutdownConfirmRequested) {
        if (shutdownConfirmRequested) {
            confirmShutdown = true
            onShutdownConfirmShown()
        }
    }
    val remaining = rememberRemainingSeconds(state.shutdownAtMs)

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    listOf(Color(0xFF0D1F1A), Palette.Bg),
                    radius = 1400f,
                )
            )
            .statusBarsPadding()
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            TopBar(state, onOpenSettings)
            Spacer(Modifier.height(20.dp))
            Clock()
            Spacer(Modifier.height(28.dp))

            StatusCard(state, remaining, onCancelShutdown)
            Spacer(Modifier.height(16.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val canWake = state.phase == Phase.OFF && !state.busy
                val canOff = state.phase == Phase.ON && !state.busy
                BigPowerButton(
                    label = "전원 켜기",
                    sub = if (state.phase == Phase.WAKING) "켜는 중…" else "Wake-on-LAN",
                    color = Palette.Green,
                    enabled = canWake,
                    pulsing = state.phase == Phase.WAKING,
                    modifier = Modifier.weight(1f),
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onWake()
                }
                BigPowerButton(
                    label = "전원 끄기",
                    sub = if (state.phase == Phase.SHUTTING_DOWN) "끄는 중…" else "Windows 종료",
                    color = Palette.Red,
                    enabled = canOff,
                    pulsing = state.phase == Phase.SHUTTING_DOWN,
                    modifier = Modifier.weight(1f),
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    confirmShutdown = true
                }
            }

            Spacer(Modifier.height(14.dp))
            val canAct = state.phase == Phase.ON && state.agentRunning && !state.busy
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SmallAction("⟳", "다시 시작", canAct, Modifier.weight(1f)) { confirmRestart = true }
                SmallAction("☾", "절전", canAct, Modifier.weight(1f)) { confirmSleep = true }
                SmallAction("🔒", "잠금", canAct, Modifier.weight(1f)) { onLock() }
                SmallAction("⏱", "예약 종료", canAct, Modifier.weight(1f)) { showSchedule = true }
            }

            Spacer(Modifier.height(16.dp))
            StatGrid(state)
            Spacer(Modifier.height(16.dp))
        }
    }

    if (confirmRestart) {
        ConfirmDialog(
            title = "PC를 다시 시작할까요?",
            text = "${state.settings.shutdownDelaySeconds}초 뒤에 Windows가 다시 시작됩니다. 저장하지 않은 작업은 사라질 수 있습니다.",
            confirm = "다시 시작",
            enabled = state.phase == Phase.ON,
            onDismiss = { confirmRestart = false },
        ) { onRestart(state.settings.shutdownDelaySeconds) }
    }
    if (confirmSleep) {
        ConfirmDialog(
            title = "PC를 절전 모드로 전환할까요?",
            text = "절전 중에도 ‘전원 켜기’로 다시 깨울 수 있습니다 (랜카드의 Wake-on-LAN 설정이 켜져 있어야 합니다).",
            confirm = "절전",
            enabled = state.phase == Phase.ON,
            onDismiss = { confirmSleep = false },
        ) { onSleep() }
    }
    if (showSchedule) {
        ScheduleDialog(onDismiss = { showSchedule = false }) { seconds ->
            showSchedule = false
            onSchedule(seconds)
        }
    }

    if (confirmShutdown) {
        AlertDialog(
            onDismissRequest = { confirmShutdown = false },
            containerColor = Palette.Card,
            title = { Text("PC를 끌까요?", color = Palette.Text) },
            text = {
                Text(
                    "${state.settings.shutdownDelaySeconds}초 뒤에 Windows가 종료됩니다.\n" +
                        "저장하지 않은 작업은 사라질 수 있습니다. 그 전에는 취소할 수 있습니다.",
                    color = Palette.Sub,
                )
            },
            confirmButton = {
                // 확인 창이 떠 있는 동안 PC 상태가 바뀌면 누를 수 없게 함
                val enabled = state.phase == Phase.ON && !state.busy
                TextButton(enabled = enabled, onClick = { confirmShutdown = false; onShutdown() }) {
                    Text("끄기", color = if (enabled) Palette.Red else Palette.Dim, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmShutdown = false }) {
                    Text("취소", color = Palette.Sub, fontSize = 16.sp)
                }
            },
        )
    }
}

@Composable
private fun TopBar(state: UiState, onOpenSettings: () -> Unit) {
    val (dot, text) = statusLine(state)
    val battery = rememberBattery()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(8.dp))
        Text(
            text + if (battery != null) "  ·  🔋 $battery%" else "",
            color = Palette.Sub,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        IconButton(onClick = onOpenSettings) {
            Icon(Icons.Filled.Settings, contentDescription = "설정", tint = Palette.Sub)
        }
    }
}

private fun statusLine(s: UiState): Pair<Color, String> = when (s.phase) {
    Phase.ON -> Palette.Green to "PC 켜짐" + (s.hostname?.let { " · $it" } ?: "")
    Phase.WAKING -> Palette.Amber to "PC를 켜는 중"
    Phase.SHUTTING_DOWN -> Palette.Amber to if (s.pendingAction == "restart") "PC를 다시 시작하는 중" else "PC를 끄는 중"
    Phase.OFF -> Palette.Red to "PC 꺼짐"
    Phase.UNREACHABLE -> Palette.Red to "NAS에 연결되지 않았습니다"
    Phase.UNKNOWN -> Palette.Dim to if (s.settings.isConfigured) "확인 중…" else "설정이 필요합니다"
}

@Composable
private fun rememberBattery(): Int? {
    val ctx = LocalContext.current
    val level by produceState<Int?>(null) {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        while (true) {
            value = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
            delay(60_000)
        }
    }
    return level
}

@Composable
private fun Clock() {
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            value = LocalDateTime.now()
            delay(1000L - System.currentTimeMillis() % 1000L)
        }
    }
    Row(verticalAlignment = Alignment.Top) {
        Text(
            now.format(DateTimeFormatter.ofPattern("HH:mm")),
            color = Palette.Text,
            fontSize = 96.sp,
            fontWeight = FontWeight.Thin,
            lineHeight = 96.sp,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            now.format(DateTimeFormatter.ofPattern("ss")),
            color = Palette.Sub,
            fontSize = 24.sp,
            fontWeight = FontWeight.Light,
            modifier = Modifier.padding(top = 14.dp),
        )
    }
    Text(
        now.format(DateTimeFormatter.ofPattern("M월 d일 EEEE", Locale.KOREAN)),
        color = Palette.Text,
        fontSize = 22.sp,
        fontWeight = FontWeight.Normal,
    )
}

@Composable
private fun StatusCard(state: UiState, remaining: Int, onCancelShutdown: () -> Unit) {
    val (dot, _) = statusLine(state)
    val title: String
    val body: String
    when (state.phase) {
        Phase.ON -> {
            title = state.hostname ?: "PC 켜짐"
            body = when {
                state.agentRunning -> "원격으로 끄고, 화면을 보고, 프로그램을 실행할 수 있습니다"
                state.agentError != null -> state.agentError
                else -> "PC는 켜져 있지만 에이전트가 응답하지 않습니다. 원격 종료를 하려면 PC 에이전트를 확인하세요."
            }
        }
        Phase.OFF -> { title = "PC가 꺼져 있습니다"; body = "‘전원 켜기’를 누르면 NAS가 PC를 깨웁니다." }
        Phase.WAKING -> { title = "PC를 켜는 중"; body = "부팅이 끝나면 자동으로 표시됩니다. 보통 20~60초 걸립니다." }
        Phase.SHUTTING_DOWN -> {
            val what = if (state.pendingAction == "restart") "다시 시작" else "종료"
            title = if (remaining > 0) "${formatDuration(remaining)} 후 $what" else "PC ${what} 중"
            body = if (remaining > 0) "그 전에는 취소할 수 있습니다." else "Windows ${what}가 진행 중입니다."
        }
        Phase.UNREACHABLE -> {
            title = "NAS에 연결되지 않았습니다"
            body = (state.error ?: "") + "\n휴대폰의 Tailscale이 켜져 있는지, NAS 컨테이너가 실행 중인지 확인하세요."
        }
        Phase.UNKNOWN -> {
            title = if (state.settings.isConfigured) "상태 확인 중…" else "처음 설정이 필요합니다"
            body = if (state.settings.isConfigured) "" else "오른쪽 위 ⚙ 에서 NAS 주소와 토큰을 입력하세요."
        }
    }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(10.dp))
            Text(title, color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        if (body.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(body.trim(), color = Palette.Sub, fontSize = 14.sp, lineHeight = 20.sp)
        }
        val err = state.error
        if (err != null && state.phase != Phase.UNREACHABLE) {
            Spacer(Modifier.height(8.dp))
            Text(err, color = Palette.Red, fontSize = 14.sp)
        }
        if (state.phase == Phase.SHUTTING_DOWN && remaining > 0) {
            Spacer(Modifier.height(14.dp))
            Text(
                "종료 취소",
                color = Palette.Bg,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Palette.Amber)
                    .clickable(role = Role.Button, onClick = onCancelShutdown)
                    .padding(vertical = 14.dp),
            )
        }
    }
}

@Composable
private fun BigPowerButton(
    label: String,
    sub: String,
    color: Color,
    enabled: Boolean,
    pulsing: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val pulse = if (pulsing) {
        rememberInfiniteTransition(label = "pulse").animateFloat(
            0.35f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "a",
        ).value
    } else 1f
    val active = enabled || pulsing
    Column(
        modifier
            .height(210.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(if (active) color.copy(alpha = 0.12f) else Palette.Card)
            .border(1.5.dp, if (active) color.copy(alpha = 0.55f) else Palette.CardBorder, RoundedCornerShape(28.dp))
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(104.dp)
                .clip(CircleShape)
                .background(if (active) color.copy(alpha = 0.18f) else Color(0xFF151D1C))
                .alpha(pulse),
            contentAlignment = Alignment.Center,
        ) {
            PowerGlyph(if (active) color else Palette.Dim, 60.dp)
        }
        Spacer(Modifier.height(14.dp))
        Text(label, color = if (active) Palette.Text else Palette.Dim, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(sub, color = if (active) Palette.Sub else Palette.Dim, fontSize = 13.sp)
    }
}

@Composable
fun PowerGlyph(color: Color, size: Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.minDimension
        val stroke = w * 0.11f
        val inset = stroke / 2 + w * 0.06f
        drawArc(
            color = color,
            startAngle = -60f,
            sweepAngle = 300f,
            useCenter = false,
            topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(w - inset * 2, w - inset * 2),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawLine(
            color = color,
            start = androidx.compose.ui.geometry.Offset(w / 2, w * 0.04f),
            end = androidx.compose.ui.geometry.Offset(w / 2, w * 0.46f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/** CPU / GPU / RAM / 네트워크 실시간 타일 */
@Composable
private fun StatGrid(state: UiState) {
    val m = state.metrics
    fun pct(v: Double?) = v?.let { "${it.roundToInt()}%" } ?: "—"
    val items = listOf(
        Triple("CPU", Palette.Cpu, pct(m?.cpu)) to m?.cpu,
        Triple("GPU", Palette.Gpu, pct(m?.gpu)) to m?.gpu,
        Triple("RAM", Palette.Ram, pct(m?.ramPercent)) to m?.ramPercent,
        Triple("네트워크", Palette.Net, m?.netDownBps?.let { "↓" + formatRate(it) } ?: "—") to null,
    )
    val subs = listOf(
        null,
        null,
        if (m?.ramUsedGb != null && m.ramTotalGb != null) "${m.ramUsedGb} / ${m.ramTotalGb} GB" else null,
        m?.netUpBps?.let { "↑" + formatRate(it) },
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.zip(subs).chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (item, sub) ->
                    val (head, percent) = item
                    val (name, c, value) = head
                    Column(
                        Modifier
                            .weight(1f)
                            .height(104.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Palette.Card)
                            .border(1.dp, Palette.CardBorder, RoundedCornerShape(22.dp))
                            .padding(16.dp),
                    ) {
                        Text(name, color = c, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(value, color = Palette.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        if (percent != null) {
                            Spacer(Modifier.height(6.dp))
                            Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(Palette.CardBorder)) {
                                Box(
                                    Modifier
                                        .fillMaxWidth((percent / 100).toFloat().coerceIn(0f, 1f))
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(c),
                                )
                            }
                        } else if (sub != null) {
                            Text(sub, color = Palette.Sub, fontSize = 13.sp, maxLines = 1)
                        }
                        if (percent != null && sub != null) {
                            Text(sub, color = Palette.Sub, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** 초당 바이트 → "12.3 Mbps" */
fun formatRate(bytesPerSec: Double): String {
    val bits = bytesPerSec * 8
    return when {
        bits >= 1e9 -> String.format(Locale.US, "%.1f Gbps", bits / 1e9)
        bits >= 1e6 -> String.format(Locale.US, "%.1f Mbps", bits / 1e6)
        bits >= 1e3 -> String.format(Locale.US, "%.0f Kbps", bits / 1e3)
        else -> String.format(Locale.US, "%.0f bps", bits)
    }
}

@Composable
private fun rememberRemainingSeconds(atMs: Long?): Int {
    val left by produceState(0, atMs) {
        while (true) {
            value = atMs?.let { ((it - System.currentTimeMillis() + 999) / 1000).toInt().coerceAtLeast(0) } ?: 0
            delay(500)
        }
    }
    return left
}

@Composable
private fun SmallAction(icon: String, label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Column(
        modifier
            .height(78.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.Card)
            .border(1.dp, Palette.CardBorder, RoundedCornerShape(20.dp))
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = label) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            }
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(icon, color = if (enabled) Palette.Text else Palette.Dim, fontSize = 22.sp)
        Spacer(Modifier.height(4.dp))
        Text(label, color = if (enabled) Palette.Sub else Palette.Dim, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Card,
        title = { Text(title, color = Palette.Text) },
        text = { Text(text, color = Palette.Sub) },
        confirmButton = {
            TextButton(enabled = enabled, onClick = { onDismiss(); onConfirm() }) {
                Text(confirm, color = if (enabled) Palette.Amber else Palette.Dim, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소", color = Palette.Sub, fontSize = 16.sp) }
        },
    )
}

/** 예약 종료: 30분 / 1시간 / 2시간 / 직접 입력(분) */
@Composable
private fun ScheduleDialog(onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    var custom by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Card,
        title = { Text("예약 종료", color = Palette.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("정한 시간이 지나면 PC가 꺼집니다. 그 전에는 언제든 취소할 수 있습니다.", color = Palette.Sub, fontSize = 14.sp)
                listOf(30 to "30분 뒤", 60 to "1시간 뒤", 90 to "1시간 30분 뒤", 120 to "2시간 뒤").chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { (min, label) ->
                            Text(
                                label,
                                color = Palette.Text,
                                fontSize = 16.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Palette.CardBorder)
                                    .clickable(role = Role.Button) { onPick(min * 60) }
                                    .padding(vertical = 14.dp),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = custom,
                    onValueChange = { custom = it.filter(Char::isDigit).take(4) },
                    label = { Text("직접 입력 (분, 최대 1440)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Palette.Text, unfocusedTextColor = Palette.Text,
                        focusedBorderColor = Palette.Amber, unfocusedBorderColor = Palette.CardBorder,
                        focusedLabelColor = Palette.Amber, unfocusedLabelColor = Palette.Sub,
                    ),
                )
            }
        },
        confirmButton = {
            val minutes = custom.toIntOrNull()?.takeIf { it in 1..1440 }
            TextButton(enabled = minutes != null, onClick = { onPick(minutes!! * 60) }) {
                Text("예약", color = if (minutes != null) Palette.Amber else Palette.Dim, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("닫기", color = Palette.Sub, fontSize = 16.sp) }
        },
    )
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(Palette.Card)
            .border(1.dp, Palette.CardBorder, RoundedCornerShape(28.dp))
            .padding(20.dp),
    ) { content() }
}
