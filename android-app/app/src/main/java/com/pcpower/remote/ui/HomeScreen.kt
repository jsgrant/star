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
import androidx.compose.foundation.layout.systemBarsPadding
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
import com.pcpower.remote.Phase
import com.pcpower.remote.UiState
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun HomeScreen(
    state: UiState,
    onWake: () -> Unit,
    onShutdown: () -> Unit,
    onCancelShutdown: () -> Unit,
    onOpenSettings: () -> Unit,
    onMessageShown: () -> Unit,
) {
    var confirmShutdown by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(state.message) {
        if (state.message != null) {
            delay(3500)
            onMessageShown()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    listOf(Color(0xFF0D1F1A), Palette.Bg),
                    radius = 1400f,
                )
            )
            .systemBarsPadding()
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

            StatusCard(state, onCancelShutdown)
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

            Spacer(Modifier.height(16.dp))
            StatGrid()
            Spacer(Modifier.height(16.dp))
        }

        val toast = state.message
        if (toast != null) {
            Text(
                toast,
                color = Palette.Text,
                fontSize = 15.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 28.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xEE1C2624))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            )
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
                TextButton(onClick = { confirmShutdown = false; onShutdown() }) {
                    Text("끄기", color = Palette.Red, fontWeight = FontWeight.Bold, fontSize = 16.sp)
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
    Phase.SHUTTING_DOWN -> Palette.Amber to "PC를 끄는 중"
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
private fun StatusCard(state: UiState, onCancelShutdown: () -> Unit) {
    val (dot, _) = statusLine(state)
    val title: String
    val body: String
    when (state.phase) {
        Phase.ON -> {
            title = state.hostname ?: "PC 켜짐"
            body = if (state.agentRunning) "원격으로 끌 수 있습니다"
            else "PC는 켜져 있지만 에이전트가 응답하지 않습니다. 원격 종료를 하려면 PC 에이전트를 확인하세요."
        }
        Phase.OFF -> { title = "PC가 꺼져 있습니다"; body = "‘전원 켜기’를 누르면 NAS가 PC를 깨웁니다." }
        Phase.WAKING -> { title = "PC를 켜는 중"; body = "부팅이 끝나면 자동으로 표시됩니다. 보통 20~60초 걸립니다." }
        Phase.SHUTTING_DOWN -> {
            title = if (state.countdown > 0) "${state.countdown}초 후 종료" else "PC를 끄는 중"
            body = "Windows 종료가 진행 중입니다."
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
        if (state.phase == Phase.SHUTTING_DOWN && state.countdown > 0) {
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

/** CPU / GPU / RAM / 네트워크 타일 — 2단계(실시간 모니터링)에서 값이 채워집니다. */
@Composable
private fun StatGrid() {
    val items = listOf("CPU" to Palette.Cpu, "GPU" to Palette.Gpu, "RAM" to Palette.Ram, "네트워크" to Palette.Net)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (name, c) ->
                    Column(
                        Modifier
                            .weight(1f)
                            .height(92.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(Palette.Card)
                            .border(1.dp, Palette.CardBorder, RoundedCornerShape(22.dp))
                            .padding(16.dp),
                    ) {
                        Text(name, color = c, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Spacer(Modifier.height(6.dp))
                        Text("—", color = Palette.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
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
