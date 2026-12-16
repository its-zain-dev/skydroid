package com.itszain.skydroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

object SkyColors {
    val Bg0 = Color(0xFF050812)
    val Bg1 = Color(0xFF0A1024)
    val Bg2 = Color(0xFF101A3A)
    val Surface = Color(0xFF0E152B)
    val SurfaceHi = Color(0xFF141D3A)
    val SurfaceInset = Color(0xFF080D1C)
    val Border = Color(0x26FFFFFF)
    val BorderHi = Color(0x44FFFFFF)
    val Cyan = Color(0xFF58E1FF)
    val Violet = Color(0xFF9A7BFF)
    val Blue = Color(0xFF5B8CFF)
    val Amber = Color(0xFFFFC857)
    val Green = Color(0xFF4ADE80)
    val Red = Color(0xFFFF6B7A)
    val TextPri = Color(0xFFF3F6FF)
    val TextSec = Color(0xFF9AA6C7)
    val TextDim = Color(0xFF6B7699)
    val OnGradient = Color(0xFF05101F)
    val Gradient = listOf(Cyan, Blue, Violet)
}

val SkyGradientBrush: Brush = Brush.horizontalGradient(SkyColors.Gradient)
val SkyCardBrush: Brush = Brush.verticalGradient(listOf(Color(0xF2141D3A), Color(0xF20B1226)))

@Composable
fun SkyTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = SkyColors.Cyan,
        onPrimary = SkyColors.OnGradient,
        secondary = SkyColors.Violet,
        onSecondary = Color.White,
        tertiary = SkyColors.Blue,
        background = SkyColors.Bg0,
        onBackground = SkyColors.TextPri,
        surface = SkyColors.Surface,
        onSurface = SkyColors.TextPri,
        surfaceVariant = SkyColors.SurfaceHi,
        onSurfaceVariant = SkyColors.TextSec,
        error = SkyColors.Red,
        onError = Color.White,
        outline = SkyColors.Border
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
