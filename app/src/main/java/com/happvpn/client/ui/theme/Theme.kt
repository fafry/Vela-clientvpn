package com.happvpn.client.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// ── Deep Emerald OLED palette ────────────────────────────────────────────────
val VelaBg = Color(0xFF090C0B)
val VelaSurface = Color(0xFF121816)
val VelaSurfaceHigh = Color(0xFF18211E)
val VelaBorder = Color.White.copy(alpha = 0.07f)
val VelaDividerColor = Color.White.copy(alpha = 0.06f)

val VelaEmerald = Color(0xFF4ADE80)
val VelaLime = Color(0xFFA3E635)
val VelaActiveFill = Color(0xFF4ADE80).copy(alpha = 0.12f)
val VelaActiveBorder = Color(0xFF4ADE80).copy(alpha = 0.45f)

val VelaText = Color(0xFFF2F7F4)
val VelaMuted = Color(0xFF8CA096)
val VelaLabel = Color(0xFF7A8E84)
val VelaIdle = Color(0xFF5A6D64)

val VelaRed = Color(0xFFF87171)
val VelaAmber = Color(0xFFFBBF24)
val VelaBlue = Color(0xFF38BDF8)

// Back-compat aliases for existing call sites during transition
val HappGreen = VelaEmerald
val HappAmber = VelaAmber
val HappRed = VelaRed

@Composable
fun HappVpnTheme(content: @Composable () -> Unit) = VelaTheme(content = content)

val VelaDarkScheme = darkColorScheme(
    primary = VelaEmerald,
    onPrimary = Color(0xFF062013),
    secondary = VelaLime,
    onSecondary = Color(0xFF1B2708),
    tertiary = VelaBlue,
    onTertiary = Color(0xFF04222E),
    background = VelaBg,
    onBackground = VelaText,
    surface = VelaSurface,
    onSurface = VelaText,
    surfaceVariant = VelaSurfaceHigh,
    onSurfaceVariant = VelaMuted,
    outline = VelaBorder,
    outlineVariant = VelaBorder,
    error = VelaRed,
    onError = Color(0xFF2B0B0B),
)

private val Sans = FontFamily.SansSerif
private const val TNUM = "tnum"

val VelaTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Bold,
        fontSize = 40.sp,
        lineHeight = 46.sp,
        fontFeatureSettings = TNUM,
    ),
    displayMedium = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        fontFeatureSettings = TNUM,
    ),
    headlineLarge = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontFeatureSettings = TNUM,
    ),
    bodyLarge = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontFeatureSettings = TNUM,
    ),
    labelMedium = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = TNUM,
    ),
    labelSmall = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontFeatureSettings = TNUM,
        letterSpacing = 0.4.sp,
    ),
)

@Composable
fun VelaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VelaDarkScheme,
        typography = VelaTypography,
        content = content,
    )
}
