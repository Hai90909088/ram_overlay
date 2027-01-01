package com.ramdaemon.overlay.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.R

object RdColors {
    // Same exact alpha values as before, switched to clean white surfaces
    val BgDark = Color(0xFFF5F7FA)
    val BgPanel = Color(0xEBFFFFFF)
    val BgMenuTranslucent = Color(0x88FFFFFF)
    val BgCard = Color(0xBFFFFFFF)
    val BgCardSolid = Color(0xFFFFFFFF)
    val BgCardSelected = Color(0xCCE5E7EB)
    val BgInput = Color(0xCCF1F5F9)
    val BgScrim = Color(0xCCE2E8F0)
    val BubbleBg = Color(0xEEFFFFFF)

    val Border = Color(0x551E293B)
    val BorderInput = Color(0xFFCBD5E1)
    val TealActive = Color(0xFFE2E8F0)
    val TealBorder = Color(0xFF94A3B8)
    val TealPillBg = Color(0x3364748B)

    val AccentCyan = Color(0xFF111827)
    val CyanBright = Color(0xFF0F172A)
    val AccentEmerald = Color(0xFF059669)
    val EmeraldBg = Color(0x26059669)
    val AccentAmber = Color(0xFFD97706)
    val AccentRed = Color(0xFFDC2626)
    val AccentBlue = Color(0xFF2563EB)

    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF475569)
    val TextHint = Color(0xFF64748B)
    val TextMono = Color(0xFF1E293B)

    val KbNormalBg = Color(0xFFFFFFFF)
    val KbNormalBorder = Color(0xFFCBD5E1)
    val KbCyanBg = Color(0xFFE2E8F0)
    val KbCyanBorder = Color(0xFF94A3B8)
    val KbClearBg = Color(0xFFFEE2E2)
    val KbClearBorder = Color(0xFFFCA5A5)
    val KbConfirmBg = Color(0xFF059669)
    val KbConfirmBorder = Color(0xFF059669)
}

val SpaceGroteskFontFamily = FontFamily(
    Font(R.font.space_grotesk, FontWeight.Normal),
    Font(R.font.space_grotesk, FontWeight.Medium),
    Font(R.font.space_grotesk, FontWeight.SemiBold),
    Font(R.font.space_grotesk, FontWeight.Bold)
)

val JetBrainsMonoFontFamily = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium),
    Font(R.font.jetbrains_mono, FontWeight.Bold)
)

private val RamDaemonLightColorScheme = lightColorScheme(
    primary = RdColors.AccentCyan,
    onPrimary = RdColors.BgDark,
    primaryContainer = RdColors.TealActive,
    onPrimaryContainer = RdColors.TextMono,
    secondary = RdColors.AccentEmerald,
    onSecondary = RdColors.BgDark,
    tertiary = RdColors.AccentAmber,
    onTertiary = RdColors.BgDark,
    error = RdColors.AccentRed,
    onError = Color.White,
    background = RdColors.BgDark,
    onBackground = RdColors.TextPrimary,
    surface = RdColors.BgCardSolid,
    onSurface = RdColors.TextPrimary,
    surfaceVariant = RdColors.BgInput,
    onSurfaceVariant = RdColors.TextSecondary,
    outline = RdColors.BorderInput
)

val RamDaemonTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 15.sp,
        lineHeight = 20.sp
    ),
    titleSmall = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodySmall = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 11.5.sp,
        lineHeight = 16.sp
    ),
    labelMedium = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp
    ),
    labelSmall = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp
    )
)

val RamDaemonShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp)
)

@Composable
fun RamDaemonTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RamDaemonLightColorScheme,
        typography = RamDaemonTypography,
        shapes = RamDaemonShapes,
        content = content
    )
}

fun speedTierInfo(rate: Double): Pair<String, Color> {
    return when {
        rate < 0.95 -> "SLOW-MO" to RdColors.AccentBlue
        rate <= 1.05 -> "NORMAL" to RdColors.AccentEmerald
        rate <= 5.5 -> "BOOST" to RdColors.AccentEmerald
        rate <= 25.0 -> "TURBO" to RdColors.AccentCyan
        rate <= 100.0 -> "ULTRA" to RdColors.AccentAmber
        else -> "HYPER" to RdColors.AccentRed
    }
}
