package com.velavpn.client.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// ── Design System: «Изумрудная OLED» ─────────────────────────────────────────
object VelaColors {
    val BgOled = Color(0xFF060807)
    val SurfaceCard = Color(0xFF0E1210)
    val SurfaceElevated = Color(0xFF171D1A)
    val BorderSubtle = Color(0xFF1B231E)
    val DividerHairline = Color(0xFF171E1A)

    val AccentEmerald = Color(0xFF2EE676)
    val AccentEmeraldContainer = Color(0xFF13261B)
    val AccentEmeraldRing = Color(0xFF237A47)

    val WarningAmber = Color(0xFFE5A93B)
    val DangerCoral = Color(0xFFF06458)

    val TextPrimary = Color(0xFFF3F6F4)
    val TextSecondary = Color(0xFF849089)
    val TextOnAccent = Color(0xFF06110A)

    val SwitchOnThumb = Color(0xFF060A07)
    val SwitchOffTrack = Color(0xFF262C28)
    val SwitchOffThumb = Color(0xFF8E9A93)

    val PowerRingDisconnected = Color(0xFF222B25)
    val PowerHaloDisconnected = Color(0xFF111714)
}

// ── Compatibility aliases mapped strictly to Emerald OLED tokens ─────────────
val VelaBg = VelaColors.BgOled
val VelaSurface = VelaColors.SurfaceCard
val VelaSurfaceHigh = VelaColors.SurfaceElevated
val VelaBorder = VelaColors.BorderSubtle
val VelaDividerColor = VelaColors.DividerHairline

val VelaEmerald = VelaColors.AccentEmerald
val VelaLime = VelaColors.AccentEmerald
val VelaActiveFill = VelaColors.AccentEmeraldContainer
val VelaActiveBorder = VelaColors.AccentEmerald

val VelaText = VelaColors.TextPrimary
val VelaMuted = VelaColors.TextSecondary
val VelaLabel = VelaColors.TextSecondary
val VelaIdle = Color(0xFF56625B)

val VelaRed = VelaColors.DangerCoral
val VelaAmber = VelaColors.WarningAmber
val VelaBlue = VelaColors.AccentEmerald

val VelaDarkScheme = darkColorScheme(
    primary = VelaColors.AccentEmerald,
    onPrimary = VelaColors.TextOnAccent,
    primaryContainer = VelaColors.AccentEmeraldContainer,
    onPrimaryContainer = VelaColors.AccentEmerald,
    secondary = VelaColors.AccentEmerald,
    onSecondary = VelaColors.TextOnAccent,
    secondaryContainer = VelaColors.AccentEmeraldContainer,
    onSecondaryContainer = VelaColors.AccentEmerald,
    tertiary = VelaColors.AccentEmeraldRing,
    onTertiary = VelaColors.TextPrimary,
    background = VelaColors.BgOled,
    onBackground = VelaColors.TextPrimary,
    surface = VelaColors.SurfaceCard,
    onSurface = VelaColors.TextPrimary,
    surfaceVariant = VelaColors.SurfaceElevated,
    onSurfaceVariant = VelaColors.TextSecondary,
    surfaceContainerLowest = VelaColors.BgOled,
    surfaceContainerLow = VelaColors.SurfaceCard,
    surfaceContainer = VelaColors.SurfaceCard,
    surfaceContainerHigh = VelaColors.SurfaceElevated,
    surfaceContainerHighest = VelaColors.SurfaceElevated,
    outline = VelaColors.BorderSubtle,
    outlineVariant = VelaColors.DividerHairline,
    error = VelaColors.DangerCoral,
    onError = VelaColors.TextOnAccent,
)

private val Sans = FontFamily.SansSerif
private const val TNUM = "tnum"

val VelaTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Bold,
        fontSize = 44.sp,
        lineHeight = 50.sp,
        fontFeatureSettings = TNUM,
    ),
    displayMedium = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 40.sp,
        fontFeatureSettings = TNUM,
    ),
    headlineLarge = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = Sans,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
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
        letterSpacing = 0.2.sp,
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
