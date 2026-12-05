package com.example.lightrhythm.ui.theme

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

internal object RhythmPalette {
    val Ink = Color(0xFF17284A)
    val Muted = Color(0xFF4C6281)
    val Blue = Color(0xFF2D527F)
    val Canvas = Color(0xFFF4F7FC)
    val Panel = Color(0xFFE5EDF8)
    val Lilac = Color(0xFFEEECFA)
    val Border = Color(0xFFCDDAEB)
}

private val RhythmColors = lightColorScheme(
    primary = RhythmPalette.Blue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E7FC),
    onPrimaryContainer = RhythmPalette.Ink,
    secondary = Color(0xFF58547F),
    secondaryContainer = RhythmPalette.Lilac,
    onSecondaryContainer = RhythmPalette.Ink,
    background = RhythmPalette.Canvas,
    onBackground = RhythmPalette.Ink,
    surface = RhythmPalette.Canvas,
    onSurface = RhythmPalette.Ink,
    surfaceVariant = RhythmPalette.Panel,
    onSurfaceVariant = RhythmPalette.Muted,
    outline = Color(0xFF667F9F),
    outlineVariant = RhythmPalette.Border,
)

internal fun ComponentActivity.enableRhythmEdgeToEdge() = enableEdgeToEdge(
    statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
    navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, 0xFF17284A.toInt()),
)

@Composable
fun LightRhythmTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = RhythmColors, typography = Typography, content = content)
}
