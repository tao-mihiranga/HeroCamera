package com.herocamera.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val HeroDarkColors = darkColorScheme(
    primary = Color(0xFF7DD3FC),
    onPrimary = Color(0xFF082F49),
    secondary = Color(0xFFFACC15),
    onSecondary = Color(0xFF422006),
    background = Color(0xFF000000),
    onBackground = Color.White,
    surface = Color(0xFF111318),
    onSurface = Color.White,
    surfaceVariant = Color(0xFF1C1F26),
    onSurfaceVariant = Color(0xFFC7CCD6),
    error = Color(0xFFFF6B6B)
)

@Composable
fun HeroCameraTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = HeroDarkColors, content = content)
}
