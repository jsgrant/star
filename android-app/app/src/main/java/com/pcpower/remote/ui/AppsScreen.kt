package com.pcpower.remote.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcpower.remote.PcApp
import com.pcpower.remote.RelayClient

/** PC 프로그램 실행 아이콘 (목록은 PC의 apps.json 에서 바꿀 수 있음) */
@Composable
fun AppsScreen(
    apps: List<PcApp>?,
    error: String?,
    pcReady: Boolean,
    client: () -> RelayClient,
    onLoad: () -> Unit,
    onLaunch: (PcApp) -> Unit,
) {
    LaunchedEffect(pcReady) { if (pcReady) onLoad() }
    val haptic = LocalHapticFeedback.current

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.fillMaxSize().background(Palette.Bg).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(top = 14.dp, bottom = 4.dp)) {
                Text("프로그램 실행", color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        !pcReady -> "PC가 켜져 있고 에이전트가 실행 중일 때 쓸 수 있습니다."
                        error != null -> error
                        apps == null -> "불러오는 중…"
                        apps.isEmpty() -> "등록된 프로그램이 없습니다."
                        else -> "누르면 PC에서 바로 실행됩니다. 목록은 PC의 apps.json 에서 바꿀 수 있습니다."
                    },
                    color = if (error != null) Palette.Red else Palette.Sub,
                    fontSize = 13.sp,
                )
            }
        }
        if (pcReady && apps != null) {
            items(apps, key = { it.id }) { app ->
                Column(
                    Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .background(Palette.Card)
                        .border(1.dp, Palette.CardBorder, RoundedCornerShape(22.dp))
                        .clickable(role = Role.Button, onClickLabel = "${app.name} 실행") {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLaunch(app)
                        }
                        .padding(vertical = 18.dp, horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AppIcon(app, client)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        app.name,
                        color = Palette.Text,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun AppIcon(app: PcApp, client: () -> RelayClient) {
    val icon by produceState<ImageBitmap?>(null, app.id, app.hasIcon) {
        if (app.hasIcon) {
            value = runCatching {
                val bytes = client().appIcon(app.id)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(
        Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(Palette.CardBorder),
        contentAlignment = Alignment.Center,
    ) {
        val img = icon
        if (img != null) {
            Image(img, contentDescription = null, modifier = Modifier.size(40.dp))
        } else {
            Text(app.name.take(1), color = Palette.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
    }
}
