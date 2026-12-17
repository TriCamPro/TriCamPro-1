package com.tricampro.camera.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object TriCamColors {
    val ObsidianBg = Color(0xFF07080B)
    val SurfaceCard = Color(0xFF13151B)
    val SurfaceElevated = Color(0xFF1C2029)
    val BorderHairline = Color(0xFF282C37)
    val TextPrimary = Color(0xFFF5F5F7)
    val TextMuted = Color(0xFF9CA3AF)

    val IphoneYellow = Color(0xFFFFD60A)
    val GalaxyCyan = Color(0xFF38BDF8)
    val OppoOrange = Color(0xFFFF6B00)
    val RecordRed = Color(0xFFEF4444)
}

private val DarkScheme = darkColorScheme(
    primary = TriCamColors.OppoOrange,
    onPrimary = Color.Black,
    background = TriCamColors.ObsidianBg,
    onBackground = TriCamColors.TextPrimary,
    surface = TriCamColors.SurfaceCard,
    onSurface = TriCamColors.TextPrimary,
    surfaceVariant = TriCamColors.SurfaceElevated,
    onSurfaceVariant = TriCamColors.TextMuted,
    outline = TriCamColors.BorderHairline
)

@Composable
fun TriCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        content = content
    )
}
