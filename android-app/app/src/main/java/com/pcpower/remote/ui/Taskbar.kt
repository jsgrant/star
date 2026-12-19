package com.pcpower.remote.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcpower.remote.PcWindow
import com.pcpower.remote.RelayClient
import com.pcpower.remote.RelayException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Windows 작업 표시줄처럼 열린 창을 아이콘으로 보여 줍니다.
 *  - 누르기: 그 창으로 전환 (최소화되어 있으면 복원)
 *  - 길게 누르기: 최대화 / 최소화 / 닫기 메뉴
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Taskbar(client: () -> RelayClient, pcOn: Boolean, onMessage: (String) -> Unit) {
    var windows by remember { mutableStateOf<List<PcWindow>>(emptyList()) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val icons = remember { mutableStateMapOf<Long, ImageBitmap?>() }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    // 창 목록은 3초마다, 창을 바꾼 직후에는 바로 새로고침
    LaunchedEffect(pcOn, refreshTick) {
        if (!pcOn) {
            windows = emptyList()
            return@LaunchedEffect
        }
        while (isActive) {
            runCatching { client().windows() }.onSuccess { list -> windows = list }
            delay(3000)
        }
    }

    fun act(w: PcWindow, action: String, done: String?) {
        scope.launch {
            try {
                client().windowAction(w.id, action)
                if (done != null) onMessage(done)
            } catch (e: RelayException) {
                onMessage(e.message ?: "창을 바꾸지 못했습니다")
            }
            delay(300)
            refreshTick++
        }
    }

    if (!pcOn || windows.isEmpty()) return
    LazyRow(
        modifier = Modifier.fillMaxWidth().background(Palette.Card).padding(vertical = 6.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(windows, key = { it.id }) { w ->
            var menu by remember { mutableStateOf(false) }
            Box {
                Column(
                    Modifier
                        .width(68.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (w.active) Palette.CardBorder else Palette.Card)
                        .border(
                            1.dp,
                            if (w.active) Palette.Green.copy(alpha = 0.7f) else Palette.Card,
                            RoundedCornerShape(12.dp),
                        )
                        .combinedClickable(
                            onClickLabel = "${w.title} 창으로 전환",
                            onLongClickLabel = "창 메뉴",
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                menu = true
                            },
                            onClick = { act(w, "activate", null) },
                        )
                        .padding(vertical = 6.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    WindowIcon(w, client, icons, Modifier.alpha(if (w.minimized) 0.5f else 1f))
                    Spacer(Modifier.height(3.dp))
                    Text(
                        w.title,
                        color = if (w.active) Palette.Text else Palette.Sub,
                        fontSize = 10.sp,
                        fontWeight = if (w.active) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("전환") }, onClick = { menu = false; act(w, "activate", null) })
                    DropdownMenuItem(text = { Text("최대화 / 원래 크기") }, onClick = { menu = false; act(w, "maximize", null) })
                    DropdownMenuItem(text = { Text("최소화") }, onClick = { menu = false; act(w, "minimize", null) })
                    DropdownMenuItem(
                        text = { Text("닫기", color = Palette.Red) },
                        onClick = { menu = false; act(w, "close", "${w.title} 닫기를 요청했습니다") },
                    )
                }
            }
        }
    }
}

@Composable
private fun WindowIcon(
    w: PcWindow,
    client: () -> RelayClient,
    cache: MutableMap<Long, ImageBitmap?>,
    modifier: Modifier,
) {
    LaunchedEffect(w.id) {
        if (!cache.containsKey(w.id)) {
            cache[w.id] = runCatching {
                val bytes = client().windowIcon(w.id)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(modifier.size(34.dp), contentAlignment = Alignment.Center) {
        val img = cache[w.id]
        if (img != null) {
            Image(img, contentDescription = null, modifier = Modifier.size(30.dp))
        } else {
            Text(
                (w.process ?: w.title).take(1).uppercase(),
                color = Palette.Text,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
