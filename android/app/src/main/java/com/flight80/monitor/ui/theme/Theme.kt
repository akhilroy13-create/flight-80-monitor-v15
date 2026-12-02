package com.flight80.monitor.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Flight80Colors {
    val Background = Color(0xFF0B0F14)
    val Surface = Color(0xFF131A22)
    val SurfaceElevated = Color(0xFF1B2430)
    val Border = Color(0xFF263344)
    val Primary = Color(0xFF38BDF8)
    val OnPrimary = Color(0xFF04131D)
    val TextPrimary = Color(0xFFE2E8F0)
    val TextMuted = Color(0xFF94A3B8)
    val Connected = Color(0xFF10B981)
    val Connecting = Color(0xFFF59E0B)
    val Error = Color(0xFFEF4444)
    val ErrorContainer = Color(0xFF2B1216)
    val ErrorBorder = Color(0xFF7F1D1D)
    val VideoSurface = Color(0xFF05070A)
    val RegionBaby = Color(0xFF22C55E)      // Green
    val RegionOximeter = Color(0xFFF97316)  // Orange
    val RegionSpo2 = Color(0xFF06B6D4)      // Cyan
    val RegionPulse = Color(0xFF3B82F6)     // Blue
}

private val Flight80DarkColorScheme = darkColorScheme(
    primary = Flight80Colors.Primary,
    onPrimary = Flight80Colors.OnPrimary,
    background = Flight80Colors.Background,
    onBackground = Flight80Colors.TextPrimary,
    surface = Flight80Colors.Surface,
    onSurface = Flight80Colors.TextPrimary,
    surfaceVariant = Flight80Colors.SurfaceElevated,
    onSurfaceVariant = Flight80Colors.TextMuted,
    outline = Flight80Colors.Border,
    error = Flight80Colors.Error,
    onError = Color.White,
    errorContainer = Flight80Colors.ErrorContainer,
    onErrorContainer = Color(0xFFFECACA),
)

private val Flight80Typography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
)

@Composable
fun Flight80Theme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = Flight80DarkColorScheme,
        typography = Flight80Typography,
        content = content,
    )
}
