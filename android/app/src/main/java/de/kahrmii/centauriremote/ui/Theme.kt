package de.kahrmii.centauriremote.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Accent = Color(0xFFFF7A1A)

private val DarkColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF1B1F24),
    secondary = Color(0xFF8FB3FF),
    background = Color(0xFF121212),
    surface = Color(0xFF121212),
    surfaceContainer = Color(0xFF1E2126),
    surfaceContainerHigh = Color(0xFF262A30),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFFD45F00),
    secondary = Color(0xFF3D63C9),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
