package com.ramdaemon.overlay.ui.overlay

import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import androidx.compose.ui.graphics.ImageBitmap
import com.ramdaemon.overlay.KbFieldId
import com.ramdaemon.overlay.R
import java.util.WeakHashMap
import com.ramdaemon.overlay.ui.theme.JetBrainsMonoFontFamily
import com.ramdaemon.overlay.ui.theme.RdColors
import com.ramdaemon.overlay.ui.theme.SpaceGroteskFontFamily

private object AppIconCache {
    private const val MAX_ICON_PX = 96
    private const val MAX_ENTRIES = 160
    private val keyCache = LruCache<String, ImageBitmap>(MAX_ENTRIES)
    private val drawableCache = WeakHashMap<Drawable, ImageBitmap>()

    fun getOrLoad(drawable: Drawable?, cacheKey: String?): ImageBitmap? {
        if (drawable == null) return null
        if (!cacheKey.isNullOrBlank()) {
            keyCache.get(cacheKey)?.let { return it }
        }
        synchronized(drawableCache) {
            drawableCache[drawable]?.let { return it }
        }
        val bitmap = try {
            if (drawable is BitmapDrawable) {
                val bmp = drawable.bitmap
                if (bmp != null && !bmp.isRecycled && maxOf(bmp.width, bmp.height) <= MAX_ICON_PX) {
                    bmp.asImageBitmap()
                } else {
                    renderScaled(drawable)
                }
            } else {
                renderScaled(drawable)
            }
        } catch (_: Throwable) {
            null
        } ?: return null

        if (!cacheKey.isNullOrBlank()) {
            keyCache.put(cacheKey, bitmap)
        }
        synchronized(drawableCache) {
            drawableCache[drawable] = bitmap
        }
        return bitmap
    }

    private fun renderScaled(drawable: Drawable): ImageBitmap {
        val rawW = drawable.intrinsicWidth
        val rawH = drawable.intrinsicHeight
        val (w, h) = if (rawW > 0 && rawH > 0) {
            val maxDim = maxOf(rawW, rawH)
            if (maxDim > MAX_ICON_PX) {
                val scale = MAX_ICON_PX.toFloat() / maxDim.toFloat()
                (rawW * scale).toInt().coerceAtLeast(1) to (rawH * scale).toInt().coerceAtLeast(1)
            } else {
                rawW to rawH
            }
        } else {
            MAX_ICON_PX to MAX_ICON_PX
        }
        return drawable.toBitmap(width = w, height = h).asImageBitmap()
    }
}

@Composable
fun DrawableAppIcon(
    drawable: Drawable?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    cacheKey: String? = null
) {
    val bitmap = remember(drawable, cacheKey) {
        AppIconCache.getOrLoad(drawable, cacheKey)
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            modifier = modifier
        )
    } else {
        Image(
            painter = painterResource(id = R.drawable.ic_rd_logo),
            contentDescription = contentDescription,
            modifier = modifier
        )
    }
}

@Composable
fun OverlayTextField(
    fieldId: KbFieldId,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    useBuiltInKeyboard: Boolean,
    isActiveBuiltInField: Boolean,
    kbCursor: Int,
    onOpenBuiltInKeyboard: (KbFieldId) -> Unit,
    onRequestSystemFocus: () -> Unit,
    onSystemImeDone: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 38.dp,
    fontSize: TextUnit = 12.sp,
    textColor: Color = RdColors.TextPrimary,
    fontFamily: FontFamily = SpaceGroteskFontFamily,
    keyboardType: KeyboardType = KeyboardType.Text,
    containerColor: Color = RdColors.BgInput,
    showBorder: Boolean = true
) {
    val shape = RoundedCornerShape(8.dp)
    val borderColor = when {
        isActiveBuiltInField -> RdColors.AccentCyan
        showBorder -> RdColors.BorderInput
        else -> Color.Transparent
    }
    val borderWidth = if (isActiveBuiltInField) 1.5.dp else 1.dp

    val baseModifier = modifier
        .height(height)
        .clip(shape)
        .background(containerColor)
        .then(if (showBorder || isActiveBuiltInField) Modifier.border(borderWidth, borderColor, shape) else Modifier)
        .padding(horizontal = 10.dp)

    if (useBuiltInKeyboard) {
        Box(
            modifier = baseModifier.clickable { onOpenBuiltInKeyboard(fieldId) },
            contentAlignment = Alignment.CenterStart
        ) {
            if (isActiveBuiltInField) {
                val safeCursor = kbCursor.coerceIn(0, value.length)
                val annotated = buildAnnotatedString {
                    withStyle(SpanStyle(color = textColor)) {
                        append(value.substring(0, safeCursor))
                    }
                    withStyle(SpanStyle(color = RdColors.AccentCyan, fontWeight = FontWeight.Bold)) {
                        append("|")
                    }
                    withStyle(SpanStyle(color = textColor)) {
                        append(value.substring(safeCursor))
                    }
                }
                Text(
                    text = annotated,
                    fontFamily = fontFamily,
                    fontSize = fontSize,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    fontFamily = fontFamily,
                    fontSize = fontSize,
                    color = RdColors.TextHint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Text(
                    text = value,
                    fontFamily = fontFamily,
                    fontSize = fontSize,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    } else {
        Box(
            modifier = baseModifier,
            contentAlignment = Alignment.CenterStart
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = fontFamily,
                    fontSize = fontSize,
                    color = textColor
                ),
                cursorBrush = SolidColor(RdColors.AccentCyan),
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = { onSystemImeDone() }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            onRequestSystemFocus()
                        }
                    },
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            fontFamily = fontFamily,
                            fontSize = fontSize,
                            color = RdColors.TextHint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    innerTextField()
                }
            )
        }
    }
}

@Composable
fun LiveBadgePill(
    liveEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(24.dp),
        shape = RoundedCornerShape(12.dp),
        color = if (liveEnabled) RdColors.EmeraldBg else RdColors.BgInput,
        border = BorderStroke(
            1.dp,
            if (liveEnabled) RdColors.AccentEmerald.copy(alpha = 0.65f) else RdColors.BorderInput
        )
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (liveEnabled) "● LIVE" else "○ PAUSED",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (liveEnabled) RdColors.AccentEmerald else RdColors.TextSecondary
            )
        }
    }
}

@Composable
fun OverlayActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 34.dp,
    enabled: Boolean = true,
    containerColor: Color = RdColors.BgCardSolid,
    contentColor: Color = RdColors.TextPrimary,
    borderColor: Color = RdColors.BorderInput,
    fontSize: TextUnit = 11.sp,
    fontWeight: FontWeight = FontWeight.Bold,
    fontFamily: FontFamily = SpaceGroteskFontFamily
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(height),
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        border = BorderStroke(1.dp, borderColor),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = containerColor.copy(alpha = 0.5f),
            disabledContentColor = contentColor.copy(alpha = 0.5f)
        )
    ) {
        Text(
            text = text,
            fontFamily = fontFamily,
            fontSize = fontSize,
            fontWeight = fontWeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun BufferedOverlayLayer(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .then(if (!visible) Modifier.clearAndSetSemantics {} else Modifier)
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    if (visible) {
                        placeable.placeWithLayer(0, 0) {
                            alpha = 1f
                        }
                    } else {
                        val offX = if (constraints.hasBoundedWidth) constraints.maxWidth + 2000 else 10_000
                        placeable.placeWithLayer(offX, 0) {
                            alpha = 0f
                        }
                    }
                }
            }
    ) {
        content()
    }
}

@Composable
fun BufferedSlot(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .then(if (!visible) Modifier.clearAndSetSemantics {} else Modifier)
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                if (visible) {
                    layout(placeable.width, placeable.height) {
                        placeable.placeWithLayer(0, 0) {
                            alpha = 1f
                        }
                    }
                } else {
                    layout(0, 0) {
                        val offX = if (constraints.hasBoundedWidth) constraints.maxWidth + 2000 else 10_000
                        placeable.placeWithLayer(offX, 0) {
                            alpha = 0f
                        }
                    }
                }
            }
    ) {
        content()
    }
}
