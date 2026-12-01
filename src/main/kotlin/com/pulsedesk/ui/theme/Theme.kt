package com.pulsedesk.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColorScheme = lightColorScheme(
    primary = NeonCyan,
    onPrimary = Color.White,
    secondary = NeonPurple,
    onSecondary = Color.White,
    tertiary = NeonTeal,
    background = BgNavy,
    surface = GlassSurface,
    onBackground = TextWhite,
    onSurface = TextWhite
)

@Composable
fun PulseDeskTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColorScheme,
        content = content
    )
}
