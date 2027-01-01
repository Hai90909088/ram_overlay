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
    // Matte dark charcoal + crisp off-white monochrome palette
    val BgDark = Color(0xFF121417)
    val BgPanel = Color(0xEC16191F)
    // Light 26% tint so the app/game running behind stays clearly visible
    val BgMenuTranslucent = Color(0x420E1014)
    val BgCard = Color(0xC21A1D23)
    val BgCardSolid = Color(0xFF1A1D23)
    val BgCardSelected = Color(0xDC262B34)
    val BgInput = Color(0xCC13161B)
    val BgScrim = Color(0x990A0C10)
    val BubbleBg = Color(0xE6181B20)

    val Border = Color(0x38FFFFFF)
    val BorderInput = Color(0xFF363C46)
    val TealActive = Color(0xCC2A2F38)
    val TealBorder = Color(0xFF4B5563)
    val TealPillBg = Color(0x2EFFFFFF)

    val AccentCyan = Color(0xFFE5E7EB)
    val CyanBright = Color(0xFFFFFFFF)
    val AccentEmerald = Color(0xFF22C55E)
    val EmeraldBg = Color(0x2622C55E)
    val AccentAmber = Color(0xFFF59E0B)
    val AccentRed = Color(0xFFDC2626)
    val AccentBlue = Color(0xFF60A5FA)

    val TextPrimary = Color(0xFFF3F4F6)
    val TextSecondary = Color(0xFFA1A7B3)
    val TextHint = Color(0xFF717885)
    val TextMono = Color(0xFFE5E7EB)

    val KbNormalBg = Color(0xFF23272F)
    val KbNormalBorder = Color(0xFF3A414D)
    val KbCyanBg = Color(0xFF323844)
    val KbCyanBorder = Color(0xFF525B6B)
    val KbClearBg = Color(0xFF3B1B1D)
    val KbClearBorder = Color(0xFF991B1B)
    val KbConfirmBg = Color(0xFF16A34A)
    val KbConfirmBorder = Color(0xFF22C55E)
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
