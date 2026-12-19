package com.pcpower.remote.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Palette {
    val Bg = Color(0xFF05090A)
    val Card = Color(0xFF0E1514)
    val CardBorder = Color(0xFF1C2624)
    val Text = Color(0xFFF2F5F4)
    val Sub = Color(0xFF9AA5A2)
    val Dim = Color(0xFF5B6664)
    val Green = Color(0xFF3DDC97)
    val Red = Color(0xFFF2545B)
    val Amber = Color(0xFFF5A524)
    val Cpu = Color(0xFF2DD4BF)
    val Gpu = Color(0xFF84CC16)
    val Ram = Color(0xFFA78BFA)
    val Net = Color(0xFFF59E0B)
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            background = Palette.Bg,
            surface = Palette.Card,
            primary = Palette.Green,
            error = Palette.Red,
            onBackground = Palette.Text,
            onSurface = Palette.Text,
        ),
        content = content,
    )
}
