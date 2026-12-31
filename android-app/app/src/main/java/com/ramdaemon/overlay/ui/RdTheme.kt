package com.ramdaemon.overlay.ui

import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap

object RdColors {
    val BgDark = Color(0xFF0B101B)
    val BgPanel = Color(0xEB0A111A)
    val BgMenuTranslucent = Color(0x800A111A)
    val BgCard = Color(0xBF0D1521)
    val BgCardSelected = Color(0xBF0A1D28)
    val BorderSelected = Color(0xCC00D4FF)
    val BgInput = Color(0xCC090F18)
    val BorderInput = Color(0xFF334155)
    val Border = Color(0x552B3952)

    val AccentCyan = Color(0xFF00E5FF)
    val CyanBright = Color(0xFF00F0FF)
    val TealActive = Color(0xFF0C5664)
    val TealBorder = Color(0xFF0E7490)
    val AccentEmerald = Color(0xFF10B981)
    val BadgeEmeraldBg = Color(0x2610B981)
    val AccentAmber = Color(0xFFF59E0B)
    val AccentRed = Color(0xFFEF4444)
    val AccentBlue = Color(0xFF3B82F6)

    val TextPrimary = Color(0xFFF3F4F6)
    val TextSecondary = Color(0xFF94A3B8)
    val TextHint = Color(0xFF64748B)
    val TextMono = Color(0xFFA5F3FC)

    val BtnSecondaryBg = Color(0xFF1E293B)
    val BtnSecondaryBorder = Color(0xFF3B4D6B)

    val PillPidBg = Color(0xE60B1D26)
    val PillPidBorder = Color(0x9900B8D4)

    val BubbleBg = Color(0xEE0F172A)
    val SpeedMiniHudBg = Color(0xE609111E)
    val SpeedMiniHudBorder = Color(0x9900E5FF)
    val SpeedJumpHudBg = Color(0xE614101C)
    val SpeedJumpHudBorder = Color(0xCCF59E0B)

    val SpeedPresetNormalBg = Color(0xD910192A)
    val SpeedPresetNormalBorder = Color(0x66334866)

    val SpeedHeroStart = Color(0xE60D1E2E)
    val SpeedHeroCenter = Color(0xE60B1424)
    val SpeedHeroEnd = Color(0xE614112B)
    val SpeedHeroBorder = Color(0x8800E5FF)

    val SpeedActiveStart = Color(0xFF00C4E8)
    val SpeedActiveEnd = Color(0xFF10B981)
    val SpeedActiveBorder = Color(0xFFA5F3FC)

    val SpeedHyperStart = Color(0xFFD97706)
    val SpeedHyperEnd = Color(0xFFDC2626)
    val SpeedHyperBorder = Color(0xFFFDE047)

    val SheetScrim = Color(0xCC050811)

    val KbNormalBg = Color(0xFF172231)
    val KbNormalBorder = Color(0xFF2A3B52)
    val KbNormalText = Color(0xFFF1F5F9)

    val KbCyanBg = Color(0xFF112D3C)
    val KbCyanBorder = Color(0xFF00B8D4)
    val KbCyanText = Color(0xFF22D3EE)

    val KbClearBg = Color(0xFF34131D)
    val KbClearBorder = Color(0xFF881337)
    val KbClearText = Color(0xFFFB7185)

    val KbConfirmBg = Color(0xFF00E5FF)
    val KbConfirmBorder = Color(0xFF67E8F9)
    val KbConfirmText = Color(0xFF05090E)
}

private val RdDarkColorScheme = darkColorScheme(
    primary = RdColors.AccentCyan,
    onPrimary = RdColors.BgDark,
    secondary = RdColors.AccentEmerald,
    onSecondary = RdColors.BgDark,
    background = RdColors.BgDark,
    onBackground = RdColors.TextPrimary,
    surface = RdColors.BgPanel,
    onSurface = RdColors.TextPrimary,
    error = RdColors.AccentRed,
    onError = Color.White
)

@Composable
fun RdTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RdDarkColorScheme,
        content = content
    )
}

@Composable
fun RdActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    backgroundColor: Color = RdColors.BtnSecondaryBg,
    borderColor: Color? = RdColors.BtnSecondaryBorder,
    borderWidth: Dp = 1.dp,
    cornerRadius: Dp = 8.dp,
    textColor: Color = RdColors.TextPrimary,
    fontSize: TextUnit = 11.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    fontFamily: FontFamily = FontFamily.Default,
    enabled: Boolean = true,
    horizontalPadding: Dp = 8.dp
) {
    val shape = RoundedCornerShape(cornerRadius)
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val flashAlpha by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.22f else 0f,
        animationSpec = tween(durationMillis = if (isPressed) 40 else 150),
        label = "rd_action_btn_flash"
    )
    val effectiveBg = if (enabled) backgroundColor else backgroundColor.copy(alpha = backgroundColor.alpha * 0.45f)
    val effectiveBorder = borderColor?.let {
        if (enabled) it else it.copy(alpha = it.alpha * 0.45f)
    }
    val effectiveTextColor = if (enabled) textColor else textColor.copy(alpha = textColor.alpha * 0.45f)

    Box(
        modifier = modifier
            .clip(shape)
            .background(effectiveBg, shape)
            .then(
                if (effectiveBorder != null) Modifier.border(borderWidth, effectiveBorder, shape)
                else Modifier
            )
            .drawWithContent {
                drawContent()
                if (flashAlpha > 0f) {
                    drawRect(Color.White.copy(alpha = flashAlpha))
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            )
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = effectiveTextColor,
            fontSize = fontSize,
            fontWeight = fontWeight,
            fontFamily = fontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun RdGradientButton(
    text: String,
    onClick: () -> Unit,
    brush: Brush,
    borderColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
    borderWidth: Dp = 1.5.dp,
    fontSize: TextUnit = 13.sp,
    fontWeight: FontWeight = FontWeight.Bold,
    fontFamily: FontFamily = FontFamily.Monospace,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(brush, shape)
            .border(borderWidth, borderColor, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = fontSize,
            fontWeight = fontWeight,
            fontFamily = fontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun RdCompactCheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    labelColor: Color = RdColors.TextPrimary,
    checkedBoxColor: Color = RdColors.AccentCyan,
    fontSize: TextUnit = 11.5.sp,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RdCheckSquare(
            checked = checked,
            checkedColor = checkedBoxColor
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            color = labelColor,
            fontSize = fontSize,
            lineHeight = (fontSize.value + 3f).sp,
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) {
            Spacer(modifier = Modifier.width(6.dp))
            trailing()
        }
    }
}

@Composable
fun RdCheckMark(
    color: Color = RdColors.BgDark,
    strokeWidth: Dp = 2.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.20f, h * 0.52f)
            lineTo(w * 0.42f, h * 0.74f)
            lineTo(w * 0.80f, h * 0.28f)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = strokeWidth.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

@Composable
fun RdCheckSquare(
    checked: Boolean,
    checkedColor: Color = RdColors.AccentCyan,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(3.5.dp)
    Box(
        modifier = modifier
            .size(16.dp)
            .clip(shape)
            .background(if (checked) checkedColor else Color.Transparent, shape)
            .border(
                width = 1.5.dp,
                color = if (checked) checkedColor else RdColors.TextSecondary,
                shape = shape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            RdCheckMark(
                color = RdColors.BgDark,
                strokeWidth = 2.dp,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun RdRadioDot(
    selected: Boolean,
    color: Color = RdColors.AccentCyan,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(16.dp)
            .border(
                width = 1.5.dp,
                color = if (selected) color else RdColors.TextSecondary,
                shape = RoundedCornerShape(999.dp)
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(color, RoundedCornerShape(999.dp))
            )
        }
    }
}

@Composable
fun RdInputBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    useBuiltInKeyboard: Boolean = false,
    isBuiltInActive: Boolean = false,
    builtInCursor: Int = value.length,
    onOpenBuiltInKeyboard: (() -> Unit)? = null,
    onSystemFocusRequest: (() -> Unit)? = null,
    onSystemDone: (() -> Unit)? = null,
    textColor: Color = RdColors.TextPrimary,
    placeholderColor: Color = RdColors.TextHint,
    fontSize: TextUnit = 12.5.sp,
    fontFamily: FontFamily = FontFamily.Default,
    keyboardType: KeyboardType = KeyboardType.Text,
    showBackground: Boolean = true,
    backgroundColor: Color = RdColors.BgInput,
    cornerRadius: Dp = 8.dp,
    horizontalPadding: Dp = 10.dp
) {
    val shape = RoundedCornerShape(cornerRadius)
    val borderColor = if (isBuiltInActive) RdColors.AccentCyan else RdColors.BorderInput
    val boxMod = if (showBackground) {
        modifier
            .clip(shape)
            .background(backgroundColor, shape)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = horizontalPadding)
    } else {
        modifier.padding(horizontal = horizontalPadding)
    }

    if (useBuiltInKeyboard) {
        val interactionSource = remember { MutableInteractionSource() }
        Box(
            modifier = boxMod.clickable(
                interactionSource = interactionSource,
                indication = null
            ) {
                onOpenBuiltInKeyboard?.invoke()
            },
            contentAlignment = Alignment.CenterStart
        ) {
            if (value.isEmpty() && !isBuiltInActive) {
                Text(
                    text = placeholder,
                    color = placeholderColor,
                    fontSize = fontSize,
                    fontFamily = fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (isBuiltInActive) {
                val safeCursor = builtInCursor.coerceIn(0, value.length)
                val annotated = buildAnnotatedString {
                    append(value.substring(0, safeCursor))
                    withStyle(SpanStyle(color = RdColors.AccentCyan, fontWeight = FontWeight.Bold)) {
                        append("|")
                    }
                    append(value.substring(safeCursor))
                }
                Text(
                    text = annotated,
                    color = textColor,
                    fontSize = fontSize,
                    fontFamily = fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Text(
                    text = value,
                    color = textColor,
                    fontSize = fontSize,
                    fontFamily = fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    } else {
        Box(
            modifier = boxMod,
            contentAlignment = Alignment.CenterStart
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = textColor,
                    fontSize = fontSize,
                    fontFamily = fontFamily
                ),
                cursorBrush = SolidColor(RdColors.AccentCyan),
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType,
                    autoCorrect = false,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = { onSystemDone?.invoke() }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { state ->
                        if (state.isFocused) {
                            onSystemFocusRequest?.invoke()
                        }
                    },
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) {
                            Text(
                                text = placeholder,
                                color = placeholderColor,
                                fontSize = fontSize,
                                fontFamily = fontFamily,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        innerTextField()
                    }
                }
            )
        }
    }
}

private val drawableBitmapCache = LruCache<Int, androidx.compose.ui.graphics.ImageBitmap>(64)

@Composable
fun DrawableImage(
    drawable: Drawable?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    sizePx: Int = 64
) {
    val bitmap = remember(drawable, sizePx) {
        if (drawable == null) {
            null
        } else {
            val key = System.identityHashCode(drawable) * 31 + sizePx
            drawableBitmapCache.get(key) ?: try {
                val w = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(sizePx) ?: sizePx
                val h = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(sizePx) ?: sizePx
                drawable.toBitmap(w, h).asImageBitmap().also {
                    drawableBitmapCache.put(key, it)
                }
            } catch (_: Throwable) {
                null
            }
        }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            modifier = modifier
        )
    } else {
        Box(modifier = modifier)
    }
}

fun speedTierNameAndColor(rate: Double): Pair<String, Color> {
    return when {
        rate < 0.99 -> "SLOW-MO" to RdColors.AccentBlue
        rate <= 1.01 -> "NORMAL" to RdColors.AccentEmerald
        rate <= 5.01 -> "FAST" to RdColors.AccentEmerald
        rate <= 15.0 -> "TURBO" to RdColors.AccentCyan
        rate < 200.0 -> "OVERDRIVE" to RdColors.AccentAmber
        else -> "HYPER 500X" to RdColors.AccentRed
    }
}

fun formatSpeedRateLabel(rate: Double): String {
    return when {
        rate >= 100.0 -> "${Math.round(rate)}x"
        Math.abs(rate - Math.round(rate)) < 0.005 -> "${Math.round(rate)}x"
        rate < 1.0 -> String.format(java.util.Locale.US, "%.2gx", rate)
        else -> String.format(java.util.Locale.US, "%.1fx", rate)
    }
}
