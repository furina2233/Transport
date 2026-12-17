package com.lff.transport.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.lff.transport.data.model.ThemeMode

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF4A6685),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE7F4),
    onPrimaryContainer = Color(0xFF283D54),
    secondary = Color(0xFF5B85B0),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE7F4),
    onSecondaryContainer = Color(0xFF283D54),
    background = Color(0xFFEEF2F6),
    onBackground = Color(0xFF1E242B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1E242B),
    surfaceContainer = Color(0xFFF3F6FA),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFE6ECF2),
    surfaceVariant = Color(0xFFE4EAF1),
    onSurfaceVariant = Color(0xFF5F6A77),
    outline = Color(0xFF7B8794),
    outlineVariant = Color(0xFFE0E6EE),
    error = Color(0xFFC62828),
    onError = Color.White
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF93B4D6),
    onPrimary = Color(0xFF16181A),
    primaryContainer = Color(0xFF2B3845),
    onPrimaryContainer = Color(0xFFD7E6F5),
    secondary = Color(0xFF7CA5CE),
    onSecondary = Color(0xFF16181A),
    secondaryContainer = Color(0xFF2B3845),
    onSecondaryContainer = Color(0xFFD7E6F5),
    background = Color(0xFF151718),
    onBackground = Color(0xFFEAECEF),
    surface = Color(0xFF1F2224),
    onSurface = Color(0xFFEAECEF),
    surfaceContainer = Color(0xFF1B1D1F),
    surfaceContainerLow = Color(0xFF1F2224),
    surfaceContainerHigh = Color(0xFF282C2F),
    surfaceVariant = Color(0xFF2A2E31),
    onSurfaceVariant = Color(0xFFA0A8B0),
    outline = Color(0xFF5C646C),
    outlineVariant = Color(0xFF30353A),
    error = Color(0xFFEF5350),
    onError = Color(0xFF151718)
)

/**
 * Transport 应用 Material 3 柔和雾蓝灰白主题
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
