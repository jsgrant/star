package com.pcpower.remote.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcpower.remote.RelayClient
import com.pcpower.remote.RelayException
import com.pcpower.remote.clampPan
import com.pcpower.remote.toScreenFraction
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONObject

private enum class Quality(val label: String, val jpeg: Int, val maxWidth: Int) {
    LOW("저화질", 40, 1024), MID("보통", 60, 1600), HIGH("고화질", 80, 2560)
}

/**
 * PC 화면 보기 + 손가락으로 조작.
 *  - 탭: 왼쪽 클릭 / 두 번 탭: 더블 클릭 / 길게 누르기: 오른쪽 클릭
 *  - 한 손가락 끌기: 마우스 끌기 (창 옮기기, 선택)
 *  - 두 손가락: 화면 확대/이동 (PC에는 아무것도 보내지 않음)
 */
@Composable
fun RemoteScreen(
    client: () -> RelayClient,
    pcOn: Boolean,
    available: Boolean,
    onMessage: (String) -> Unit,
) {
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var screenW by remember { mutableIntStateOf(0) }
    var screenH by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    var quality by remember { mutableStateOf(Quality.MID) }
    var showKeyboard by remember { mutableStateOf(false) }
    // 창 이동 모드: 한 손가락으로 끌면 손가락 아래의 창 자체가 움직임
    var moveWindowMode by remember { mutableStateOf(false) }
    var fps by remember { mutableFloatStateOf(0f) }
    val haptic = LocalHapticFeedback.current
    val currentClient by rememberUpdatedState(client)
    val currentOnMessage by rememberUpdatedState(onMessage)

    // 입력 이벤트는 순서대로 하나씩 보내고, 마우스 이동은 최신 것만 보냄
    val events = remember { Channel<JSONObject>(Channel.UNLIMITED) }
    LaunchedEffect(Unit) {
        for (first in events) {
            var ev = first
            if (ev.optString("type") == "move") {
                while (true) {
                    val next = events.tryReceive().getOrNull() ?: break
                    if (next.optString("type") != "move") {
                        runCatching { currentClient().input(ev) }
                        ev = next
                        break
                    }
                    ev = next
                }
            }
            try {
                currentClient().input(ev)
            } catch (e: RelayException) {
                currentOnMessage(e.message ?: "입력을 보내지 못했습니다")
            }
        }
    }

    // 화면 가져오기 (이 탭이 보일 때만)
    LaunchedEffect(pcOn, available, quality, box.width) {
        if (!pcOn || box.width == 0) return@LaunchedEffect
        var count = 0
        var since = System.currentTimeMillis()
        while (isActive) {
            val started = System.currentTimeMillis()
            try {
                val width = box.width.coerceIn(640, quality.maxWidth)
                val f = currentClient().screen(width, quality.jpeg)
                val bmp = BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size)
                if (bmp != null) {
                    frame = bmp.asImageBitmap()
                    screenW = f.screenWidth.takeIf { it > 0 } ?: bmp.width
                    screenH = f.screenHeight.takeIf { it > 0 } ?: bmp.height
                    error = null
                }
                count++
                val now = System.currentTimeMillis()
                if (now - since >= 2000) {
                    fps = count * 1000f / (now - since)
                    count = 0
                    since = now
                }
            } catch (e: RelayException) {
                error = e.message
                delay(2000)
            }
            // 최대 초당 10장
            val wait = 100 - (System.currentTimeMillis() - started)
            if (wait > 0) delay(wait)
        }
    }

    fun send(json: JSONObject) { events.trySend(json) }
    fun fraction(o: Offset): Pair<Double, Double>? {
        val img = frame ?: return null
        return toScreenFraction(
            o.x, o.y, box.width.toFloat(), box.height.toFloat(),
            img.width.toFloat(), img.height.toFloat(), zoom, panX, panY,
        )
    }
    fun point(type: String, o: Offset, button: String = "left"): Boolean {
        val p = fraction(o) ?: return false
        send(JSONObject().put("type", type).put("x", p.first).put("y", p.second).put("button", button))
        return true
    }
    fun moveWindow(at: Pair<Double, Double>, dx: Double, dy: Double) {
        send(
            JSONObject().put("type", "movewindow").put("x", at.first).put("y", at.second)
                .put("dx", dx).put("dy", dy)
        )
    }
    fun key(k: String) = send(JSONObject().put("type", "key").put("key", k))
    fun scroll(delta: Int) = send(JSONObject().put("type", "scroll").put("delta", delta))

    Column(Modifier.fillMaxSize().background(Palette.Bg).imePadding()) {
        // 상단 정보줄
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("PC 화면", color = Palette.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Text(
                when {
                    !pcOn -> "PC가 꺼져 있습니다"
                    frame == null && error == null -> "불러오는 중…"
                    screenW > 0 -> "${screenW}×${screenH} · ${"%.1f".format(fps)}fps"
                    else -> ""
                },
                color = Palette.Sub, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1,
            )
            Chip(quality.label) { quality = Quality.entries[(quality.ordinal + 1) % Quality.entries.size] }
        }

        // 화면 + 손가락 조작
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(0.dp))
                .background(androidx.compose.ui.graphics.Color.Black)
                .onSizeChanged { box = it }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { point("click", it) },
                        onDoubleTap = { point("doubleclick", it) },
                        onLongPress = {
                            if (point("click", it, "right")) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                    )
                }
                .pointerInput(Unit) {
                    // 한 손가락 끌기 = 마우스 끌기 (창 이동 모드에서는 창 옮기기), 두 손가락 = 확대/이동
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var mode = 0 // 0: 아직 모름, 1: 마우스 끌기, 2: 확대/이동, 3: 창 옮기기
                        var last = down.position
                        var anchor: Pair<Double, Double>? = null // 창을 잡은 지점 (화면 비율)
                        var pendX = 0.0
                        var pendY = 0.0
                        var lastSent = 0L
                        fun flushMove() {
                            val a = anchor ?: return
                            if (pendX == 0.0 && pendY == 0.0) return
                            moveWindow(a, pendX, pendY)
                            // 창이 손가락을 따라 움직였으므로, 다음에는 옮긴 위치에서 창을 잡음
                            anchor = (a.first + pendX).coerceIn(0.0, 1.0) to (a.second + pendY).coerceIn(0.0, 1.0)
                            pendX = 0.0
                            pendY = 0.0
                            lastSent = System.currentTimeMillis()
                        }
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                if (mode == 1) point("up", last)
                                if (mode == 3) flushMove()
                                mode = 2
                                val newZoom = (zoom * event.calculateZoom()).coerceIn(1f, 5f)
                                val pan = event.calculatePan()
                                zoom = newZoom
                                panX = clampPan(panX + pan.x, box.width.toFloat(), zoom)
                                panY = clampPan(panY + pan.y, box.height.toFloat(), zoom)
                                event.changes.forEach { it.consume() }
                            } else if (mode != 2) {
                                val ch = pressed.first()
                                if (mode == 0 && (ch.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                    if (moveWindowMode) {
                                        mode = 3
                                        anchor = fraction(down.position)
                                        last = down.position
                                    } else {
                                        mode = 1
                                        point("down", down.position)
                                    }
                                }
                                if (mode == 3) {
                                    val from = fraction(last)
                                    val to = fraction(ch.position)
                                    if (from != null && to != null) {
                                        pendX += to.first - from.first
                                        pendY += to.second - from.second
                                    }
                                    last = ch.position
                                    if (System.currentTimeMillis() - lastSent >= 50) flushMove()
                                    ch.consume()
                                }
                                if (mode == 1) {
                                    last = ch.position
                                    point("move", last)
                                    ch.consume()
                                }
                            }
                        }
                        if (mode == 1) point("up", last)
                        if (mode == 3) flushMove()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val img = frame
            if (img != null) {
                Image(
                    img,
                    contentDescription = "PC 화면",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = zoom
                            scaleY = zoom
                            translationX = panX
                            translationY = panY
                        },
                )
            }
            val msg = when {
                !pcOn -> "PC가 꺼져 있습니다.\n홈에서 ‘전원 켜기’를 누르세요."
                error != null && img == null -> error
                img == null && !available -> "화면 도우미를 기다리는 중…\n(PC 에이전트를 2단계 버전으로 다시 설치했는지 확인하세요)"
                else -> null
            }
            if (msg != null) {
                Text(msg, color = Palette.Sub, fontSize = 15.sp, modifier = Modifier.padding(24.dp))
            }
        }

        // 작업 표시줄: 열린 창 아이콘을 누르면 그 창으로 전환
        Taskbar(client = currentClient, pcOn = pcOn, onMessage = currentOnMessage)

        // 도구 모음
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Chip(if (moveWindowMode) "✥ 창 이동 켜짐" else "✥ 창 이동", selected = moveWindowMode) {
                moveWindowMode = !moveWindowMode
                currentOnMessage(
                    if (moveWindowMode) "창 이동: 창을 손가락으로 끌면 창이 움직입니다" else "창 이동을 껐습니다"
                )
            }
            Chip("⌨ 키보드") { showKeyboard = !showKeyboard }
            Chip("▲ 스크롤") { scroll(3) }
            Chip("▼ 스크롤") { scroll(-3) }
            Chip("Enter") { key("enter") }
            Chip("⌫") { key("backspace") }
            Chip("Esc") { key("esc") }
            Chip("⊞ 시작") { key("win") }
            Chip("한/영") { key("hangul") }
            Chip("Tab") { key("tab") }
            Chip("Alt+Tab") { key("alt+tab") }
            Chip("복사") { key("ctrl+c") }
            Chip("붙여넣기") { key("ctrl+v") }
            Chip("창 닫기") { key("alt+f4") }
            Chip("⬜ 최대화") { key("win+up") }
            Chip("▁ 최소화") { key("win+down") }
            Chip("🔊+") { key("volup") }
            Chip("🔉−") { key("voldown") }
            Chip("⏯") { key("playpause") }
            Chip("원래 크기") { zoom = 1f; panX = 0f; panY = 0f }
        }

        if (showKeyboard) {
            var text by remember { mutableStateOf("") }
            fun submit() {
                if (text.isNotEmpty()) {
                    send(JSONObject().put("type", "text").put("text", text))
                    text = ""
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("PC에 입력할 글자", color = Palette.Dim) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submit() }),
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Palette.Text, unfocusedTextColor = Palette.Text,
                        focusedBorderColor = Palette.Green, unfocusedBorderColor = Palette.CardBorder,
                        cursorColor = Palette.Green,
                    ),
                )
                Spacer(Modifier.width(8.dp))
                Chip("보내기") { submit() }
            }
        }
        Text(
            if (moveWindowMode) "창 이동 모드: 창을 끌어서 옮기세요 · 두 손가락: 확대/이동"
            else "탭: 클릭 · 두 번 탭: 더블클릭 · 길게: 오른쪽 클릭 · 끌기: 마우스 끌기 · 두 손가락: 확대/이동",
            color = Palette.Dim, fontSize = 11.sp,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
        )
    }
}

@Composable
private fun Chip(text: String, selected: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        color = if (selected) Palette.Bg else Palette.Text,
        fontSize = 14.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Palette.Green else Palette.Card)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}
