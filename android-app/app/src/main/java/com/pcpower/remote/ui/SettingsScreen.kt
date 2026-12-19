package com.pcpower.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pcpower.remote.AppSettings
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    initial: AppSettings,
    canGoBack: Boolean,
    onBack: () -> Unit,
    onTest: suspend (AppSettings) -> String?,
    onSave: (AppSettings) -> Unit,
) {
    var url by remember { mutableStateOf(initial.relayUrl) }
    var token by remember { mutableStateOf(initial.token) }
    var delayText by remember { mutableStateOf(initial.shutdownDelaySeconds.toString()) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun current() = AppSettings(url.trim(), token.trim(), delayText.toIntOrNull()?.coerceIn(0, 600) ?: 10)

    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.Bg)
            .statusBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (canGoBack) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로", tint = Palette.Text)
                }
            }
            Text("설정", color = Palette.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            "NAS의 Tailscale 주소와 docker-compose.yml 의 APP_TOKEN 을 입력하세요.",
            color = Palette.Sub, fontSize = 14.sp,
        )

        // 값을 고치면 이전 연결 테스트 결과는 지움
        Field("NAS 주소", url, { url = it; result = null }, "예: 100.101.102.103:8787", KeyboardType.Uri)
        Field("앱 토큰", token, { token = it; result = null }, "APP_TOKEN 값", KeyboardType.Password, secret = true)
        Field("종료 대기 시간(초, 0~600)", delayText, { delayText = it.filter(Char::isDigit).take(3) }, "10", KeyboardType.Number)

        result?.let { (ok, msg) ->
            Text(msg, color = if (ok) Palette.Green else Palette.Red, fontSize = 14.sp)
        }

        Spacer(Modifier.height(4.dp))
        WideButton(if (testing) "확인 중…" else "연결 테스트", Palette.Card, Palette.Text, enabled = !testing) {
            testing = true
            scope.launch {
                try {
                    val err = onTest(current())
                    result = if (err == null) true to "NAS 연결 성공" else false to err
                } finally {
                    testing = false
                }
            }
        }
        WideButton("저장", Palette.Green, Palette.Bg, enabled = url.isNotBlank() && token.isNotBlank()) {
            onSave(current())
        }

        Spacer(Modifier.height(8.dp))
        Text(
            "홈 화면 위젯: 홈 화면을 길게 누르고 ‘위젯’에서 ‘PC 전원’을 추가하세요.\n" +
                "빠른 설정 타일: 알림창을 내리고 연필(편집) 버튼을 눌러 ‘PC 전원’ 타일을 끌어 놓으세요.",
            color = Palette.Dim, fontSize = 13.sp, lineHeight = 19.sp,
        )
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    type: KeyboardType,
    secret: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(placeholder, color = Palette.Dim) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        modifier = Modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Palette.Text,
            unfocusedTextColor = Palette.Text,
            focusedBorderColor = Palette.Green,
            unfocusedBorderColor = Palette.CardBorder,
            focusedLabelColor = Palette.Green,
            unfocusedLabelColor = Palette.Sub,
            cursorColor = Palette.Green,
        ),
    )
}

@Composable
private fun WideButton(text: String, bg: Color, fg: Color, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text,
        color = if (enabled) fg else Palette.Dim,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (enabled) bg else Palette.Card)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 16.dp),
    )
}
