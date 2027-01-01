package com.ramdaemon.overlay.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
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
    val BgDark = Color(0xFF0B101B)
    val BgPanel = Color(0xEB0A111A)
    val BgMenuTranslucent = Color(0x880A111A)
    val BgCard = Color(0xBF0D1521)
    val BgCardSolid = Color(0xFF101928)
    val BgCardSelected = Color(0xCC0D2335)
    val BgInput = Color(0xCC090F18)
    val BgScrim = Color(0xCC050811)
    val BubbleBg = Color(0xEE0F172A)

    val Border = Color(0x552B3952)
    val BorderInput = Color(0xFF334155)
    val TealActive = Color(0xFF0C5664)
    val TealBorder = Color(0xFF0E7490)
    val TealPillBg = Color(0x3300E5FF)

    val AccentCyan = Color(0xFF00E5FF)
    val CyanBright = Color(0xFF00F0FF)
    val AccentEmerald = Color(0xFF10B981)
    val EmeraldBg = Color(0x2610B981)
    val AccentAmber = Color(0xFFF59E0B)
    val AccentRed = Color(0xFFEF4444)
    val AccentBlue = Color(0xFF3B82F6)

    val TextPrimary = Color(0xFFF3F4F6)
    val TextSecondary = Color(0xFF94A3B8)
    val TextHint = Color(0xFF64748B)
    val TextMono = Color(0xFFA5F3FC)

    val KbNormalBg = Color(0xFF1E293B)
    val KbNormalBorder = Color(0xFF334155)
    val KbCyanBg = Color(0xFF16334A)
    val KbCyanBorder = Color(0xFF0284C7)
    val KbClearBg = Color(0xFF3B1722)
    val KbClearBorder = Color(0xFF991B1B)
    val KbConfirmBg = Color(0xFF059669)
    val KbConfirmBorder = Color(0xFF10B981)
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

private val RamDaemonDarkColorScheme = darkColorScheme(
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
    surfaceVariant = RdColors.KbNormalBg,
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
        colorScheme = RamDaemonDarkColorScheme,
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
