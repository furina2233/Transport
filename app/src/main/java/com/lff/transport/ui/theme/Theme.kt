package com.lff.transport.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.lff.transport.data.model.ThemeMode

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF0288D1),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE1F5FE),
    onPrimaryContainer = Color(0xFF01579B),
    secondary = Color(0xFF29B6F6),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8F4FA),
    onSecondaryContainer = Color(0xFF026091),
    background = Color(0xFFF7F9FA),
    onBackground = Color(0xFF1C1E21),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C1E21),
    surfaceVariant = Color(0xFFEDF1F4),
    onSurfaceVariant = Color(0xFF5A626A),
    outline = Color(0xFFD0D7DE),
    outlineVariant = Color(0xFFE5E9EE),
    error = Color(0xFFD32F2F),
    onError = Color.White
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF4FC3F7),
    onPrimary = Color(0xFF121212),
    primaryContainer = Color(0xFF1F3440),
    onPrimaryContainer = Color(0xFFB3E5FC),
    secondary = Color(0xFF81D4FA),
    onSecondary = Color(0xFF121212),
    secondaryContainer = Color(0xFF252A2E),
    onSecondaryContainer = Color(0xFFCDECFB),
    background = Color(0xFF141414),
    onBackground = Color(0xFFEDEDED),
    surface = Color(0xFF1C1C1C),
    onSurface = Color(0xFFEDEDED),
    surfaceVariant = Color(0xFF262626),
    onSurfaceVariant = Color(0xFFA8A8A8),
    outline = Color(0xFF3D3D3D),
    outlineVariant = Color(0xFF2E2E2E),
    error = Color(0xFFEF5350),
    onError = Color(0xFF141414)
)

/**
 * Transport 应用 Material 3 主题
 */
@Composable
fun TransportTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        content = content
    )
}
