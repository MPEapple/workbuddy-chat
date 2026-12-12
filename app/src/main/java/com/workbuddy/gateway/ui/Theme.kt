package com.workbuddy.gateway.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Light = lightColorScheme(
    primary = Color(0xFF1B5FE0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE6FF),
    onPrimaryContainer = Color(0xFF001A44),
    secondary = Color(0xFF4F5B6D),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF14171C),
    surfaceVariant = Color(0xFFEDEFF3),
    onSurfaceVariant = Color(0xFF5A6068),
    background = Color(0xFFF6F7F9),
    onBackground = Color(0xFF14171C),
    outline = Color(0xFF9AA0A8),
    outlineVariant = Color(0xFFDDE0E4),
    error = Color(0xFFB3261E),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9EC1FF),
    onPrimary = Color(0xFF002B66),
    primaryContainer = Color(0xFF12408F),
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = Color(0xFFB9C4D4),
    surface = Color(0xFF15181D),
    onSurface = Color(0xFFE6E8EB),
    surfaceVariant = Color(0xFF23272E),
    onSurfaceVariant = Color(0xFFB0B6BF),
    background = Color(0xFF0F1216),
    onBackground = Color(0xFFE6E8EB),
    outline = Color(0xFF6B727B),
    outlineVariant = Color(0xFF33383F),
    error = Color(0xFFF2B8B5),
)

@Composable
fun WorkBuddyTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = scheme, typography = Typography(), content = content)
}
