package com.workbuddy.gateway.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** 控制台配色：炭底、纸字、朱红告警。不做渐变、不做大圆角。 */
object Ink {
    val Night = Color(0xFF14120F)
    val Raised = Color(0xFF1C1915)
    val Line = Color(0xFF2E2A24)
    val Paper = Color(0xFFEFE6D6)
    val Muted = Color(0xFF8B8172)
    val Vermilion = Color(0xFFC8452B)
    val Moss = Color(0xFF6F7F62)
    val Ochre = Color(0xFFC99A3F)
}

private val Scheme = darkColorScheme(
    primary = Ink.Vermilion,
    onPrimary = Ink.Paper,
    secondary = Ink.Moss,
    background = Ink.Night,
    onBackground = Ink.Paper,
    surface = Ink.Raised,
    onSurface = Ink.Paper,
    surfaceVariant = Ink.Raised,
    onSurfaceVariant = Ink.Muted,
    outline = Ink.Line,
)

private val ConsoleTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 24.sp,
        lineHeight = 30.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 21.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        letterSpacing = 0.5.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        letterSpacing = 0.6.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 9.5.sp,
        letterSpacing = 1.2.sp,
    ),
)

@Composable
fun WorkBuddyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = ConsoleTypography, content = content)
}
