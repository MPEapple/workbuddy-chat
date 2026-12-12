package com.workbuddy.chat.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 配色取自纸墨：夜底炭黑、日底宣纸、朱红点睛。
 * 刻意不用 Material 默认的紫色/大圆角体系。
 */
object Ink {
    val Night = Color(0xFF14120F)
    val NightRaised = Color(0xFF1C1915)
    val NightLine = Color(0xFF2E2A24)
    val Paper = Color(0xFFEFE6D6)
    val PaperRaised = Color(0xFFFAF4E8)
    val PaperLine = Color(0xFFD3C7B2)
    val Vermilion = Color(0xFFC8452B)
    val Moss = Color(0xFF6F7F62)
    val Ash = Color(0xFF8B8172)
    val InkText = Color(0xFF23201B)
}

private val AppTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 28.sp,
        lineHeight = 34.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 13.5.sp,
        lineHeight = 21.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        letterSpacing = 0.6.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        letterSpacing = 0.8.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 9.5.sp,
        letterSpacing = 1.4.sp,
    ),
)

private val NightScheme = darkColorScheme(
    primary = Ink.Vermilion,
    onPrimary = Ink.PaperRaised,
    secondary = Ink.Moss,
    background = Ink.Night,
    onBackground = Ink.Paper,
    surface = Ink.NightRaised,
    onSurface = Ink.Paper,
    surfaceVariant = Ink.NightRaised,
    onSurfaceVariant = Ink.Ash,
    outline = Ink.NightLine,
)

private val PaperScheme = lightColorScheme(
    primary = Ink.Vermilion,
    onPrimary = Ink.PaperRaised,
    secondary = Ink.Moss,
    background = Ink.Paper,
    onBackground = Ink.InkText,
    surface = Ink.PaperRaised,
    onSurface = Ink.InkText,
    surfaceVariant = Ink.PaperRaised,
    onSurfaceVariant = Ink.Ash,
    outline = Ink.PaperLine,
)

@Composable
fun WorkBuddyTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (dark) NightScheme else PaperScheme,
        typography = AppTypography,
        content = content,
    )
}
