package com.ramdaemon.overlay.ui.overlay

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.KbMode
import com.ramdaemon.overlay.ui.theme.JetBrainsMonoFontFamily
import com.ramdaemon.overlay.ui.theme.RdColors
import java.util.Locale

private enum class KbKeyStyle { NORMAL, CYAN_ACCENT, CLEAR, CONFIRM }

private data class KbKeySpec(
    val label: String,
    val action: String = label,
    val weight: Float = 1f,
    val style: KbKeyStyle = KbKeyStyle.NORMAL
)

@Composable
fun OverlayBuiltInKeyboard(
    previewText: String,
    cursorPos: Int,
    kbMode: KbMode,
    shiftEnabled: Boolean,
    onMoveCursor: (Int) -> Unit,
    onSelectMode: (KbMode) -> Unit,
    onKeyAction: (String) -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val safeCursor = cursorPos.coerceIn(0, previewText.length)
    val rows = remember(kbMode, shiftEnabled) { buildKeyRows(kbMode, shiftEnabled) }
    val keyHeight = if (kbMode == KbMode.ABC) 34.dp else 38.dp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            ),
        color = RdColors.BgPanel,
        shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
        border = BorderStroke(1.dp, RdColors.TealBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp)
        ) {
            // Toolbar: ‹ › [ preview | ] [ABC] [123] [HEX] ⌄
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(32.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 26.dp, height = 28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onMoveCursor(-1) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "‹",
                        color = RdColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Box(
                    modifier = Modifier
                        .size(width = 26.dp, height = 28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onMoveCursor(1) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "›",
                        color = RdColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(26.dp)
                        .padding(horizontal = 4.dp),
                    shape = RoundedCornerShape(6.dp),
                    color = RdColors.BgInput,
                    border = BorderStroke(1.dp, RdColors.BorderInput)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        val annotated = buildAnnotatedString {
                            withStyle(SpanStyle(color = RdColors.TextMono)) {
                                append(previewText.substring(0, safeCursor))
                            }
                            withStyle(SpanStyle(color = RdColors.AccentCyan, fontWeight = FontWeight.Bold)) {
                                append("|")
                            }
                            withStyle(SpanStyle(color = RdColors.TextMono)) {
                                append(previewText.substring(safeCursor))
                            }
                        }
                        Text(
                            text = annotated,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                KbModeChip("ABC", kbMode == KbMode.ABC) { onSelectMode(KbMode.ABC) }
                Spacer(modifier = Modifier.width(4.dp))
                KbModeChip("123", kbMode == KbMode.NUM) { onSelectMode(KbMode.NUM) }
                Spacer(modifier = Modifier.width(4.dp))
                KbModeChip("HEX", kbMode == KbMode.HEX) { onSelectMode(KbMode.HEX) }

                Box(
                    modifier = Modifier
                        .padding(start = 2.dp)
                        .size(width = 28.dp, height = 28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onHide),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "⌄",
                        color = RdColors.AccentCyan,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                rows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        row.forEach { spec ->
                            val bgColor = when (spec.style) {
                                KbKeyStyle.NORMAL -> RdColors.KbNormalBg
                                KbKeyStyle.CYAN_ACCENT -> RdColors.KbCyanBg
                                KbKeyStyle.CLEAR -> RdColors.KbClearBg
                                KbKeyStyle.CONFIRM -> RdColors.KbConfirmBg
                            }
                            val borderColor = when (spec.style) {
                                KbKeyStyle.NORMAL -> RdColors.KbNormalBorder
                                KbKeyStyle.CYAN_ACCENT -> RdColors.KbCyanBorder
                                KbKeyStyle.CLEAR -> RdColors.KbClearBorder
                                KbKeyStyle.CONFIRM -> RdColors.KbConfirmBorder
                            }
                            val txtColor = when (spec.style) {
                                KbKeyStyle.NORMAL -> RdColors.TextPrimary
                                KbKeyStyle.CYAN_ACCENT -> RdColors.AccentCyan
                                KbKeyStyle.CLEAR -> RdColors.AccentRed
                                KbKeyStyle.CONFIRM -> RdColors.BgDark
                            }
                            val fontSize = when {
                                spec.label == "SPACE" || spec.label == "CLR" -> 10.5.sp
                                kbMode == KbMode.ABC && spec.label.length == 1 -> 13.sp
                                else -> 14.sp
                            }

                            Surface(
                                modifier = Modifier
                                    .weight(spec.weight)
                                    .height(keyHeight)
                                    .clip(RoundedCornerShape(7.dp))
                                    .clickable {
                                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                        onKeyAction(spec.action)
                                    },
                                shape = RoundedCornerShape(7.dp),
                                color = bgColor,
                                border = BorderStroke(1.dp, borderColor)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = spec.label,
                                        color = txtColor,
                                        fontSize = fontSize,
                                        fontWeight = if (spec.style == KbKeyStyle.CONFIRM || spec.style == KbKeyStyle.CYAN_ACCENT) {
                                            FontWeight.Bold
                                        } else {
                                            FontWeight.Normal
                                        },
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun KbModeChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .width(36.dp)
            .height(26.dp),
        shape = RoundedCornerShape(6.dp),
        color = if (active) RdColors.BgCardSelected else RdColors.KbNormalBg,
        border = BorderStroke(1.dp, if (active) RdColors.AccentCyan else RdColors.BorderInput)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (active) RdColors.AccentCyan else RdColors.TextSecondary
            )
        }
    }
}

private fun buildKeyRows(kbMode: KbMode, shiftEnabled: Boolean): List<List<KbKeySpec>> {
    return when (kbMode) {
        KbMode.ABC -> {
            fun ch(lower: String): KbKeySpec {
                val v = if (shiftEnabled) lower.uppercase(Locale.US) else lower
                return KbKeySpec(v, v)
            }
            listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { KbKeySpec(it) },
                listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map(::ch),
                listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").map(::ch) + listOf(
                    KbKeySpec("["),
                    KbKeySpec("]")
                ),
                listOf(
                    KbKeySpec(
                        "⇧",
                        "SHIFT",
                        1.15f,
                        if (shiftEnabled) KbKeyStyle.CYAN_ACCENT else KbKeyStyle.NORMAL
                    )
                ) + listOf("z", "x", "c", "v", "b", "n", "m").map(::ch) + listOf(
                    KbKeySpec("-"),
                    KbKeySpec("="),
                    KbKeySpec("/"),
                    KbKeySpec("←", "BACKSPACE", 1.15f)
                ),
                listOf(
                    KbKeySpec("0x", "0x", 1.0f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("CLR", "CLR", 1.15f, KbKeyStyle.CLEAR),
                    KbKeySpec("~", "~", 0.85f),
                    KbKeySpec("SPACE", "SPACE", 2.4f),
                    KbKeySpec("\"", "\"", 0.8f),
                    KbKeySpec(":", ":", 0.8f),
                    KbKeySpec(";", ";", 0.8f),
                    KbKeySpec(",", ",", 0.8f),
                    KbKeySpec(".", ".", 0.8f),
                    KbKeySpec("↵", "ENTER", 1.05f),
                    KbKeySpec("✓", "OK", 1.35f, KbKeyStyle.CONFIRM)
                )
            )
        }
        KbMode.HEX -> listOf(
            listOf(
                KbKeySpec("A", "A", 1f, KbKeyStyle.CYAN_ACCENT),
                KbKeySpec("B", "B", 1f, KbKeyStyle.CYAN_ACCENT),
                KbKeySpec("C", "C", 1f, KbKeyStyle.CYAN_ACCENT),
                KbKeySpec("["),
                KbKeySpec("✕", "CLR", 1f, KbKeyStyle.CLEAR)
            ),
            listOf(
                KbKeySpec("D", "D", 1f, KbKeyStyle.CYAN_ACCENT),
                KbKeySpec("E", "E", 1f, KbKeyStyle.CYAN_ACCENT),
                KbKeySpec("F", "F", 1f, KbKeyStyle.CYAN_ACCENT),
                KbKeySpec("]"),
                KbKeySpec("←", "BACKSPACE")
            ),
            listOf(
                KbKeySpec("1"),
                KbKeySpec("2"),
                KbKeySpec("3"),
                KbKeySpec(";"),
                KbKeySpec(":")
            ),
            listOf(
                KbKeySpec("4"),
                KbKeySpec("5"),
                KbKeySpec("6"),
                KbKeySpec("-"),
                KbKeySpec("*")
            ),
            listOf(
                KbKeySpec("7"),
                KbKeySpec("8"),
                KbKeySpec("9"),
                KbKeySpec("0x", "0x", 1f, KbKeyStyle.CYAN_ACCENT),
                KbKeySpec("+")
            ),
            listOf(
                KbKeySpec("~"),
                KbKeySpec("0"),
                KbKeySpec("%"),
                KbKeySpec("."),
                KbKeySpec(","),
                KbKeySpec("?"),
                KbKeySpec("✓", "OK", 1.35f, KbKeyStyle.CONFIRM)
            )
        )
        KbMode.NUM -> listOf(
            listOf(
                KbKeySpec("1"),
                KbKeySpec("2"),
                KbKeySpec("3"),
                KbKeySpec("-"),
                KbKeySpec("✕", "CLR", 1f, KbKeyStyle.CLEAR)
            ),
            listOf(
                KbKeySpec("4"),
                KbKeySpec("5"),
                KbKeySpec("6"),
                KbKeySpec("+/-", "SIGN", 1f, KbKeyStyle.CYAN_ACCENT),
                KbKeySpec("←", "BACKSPACE")
            ),
            listOf(
                KbKeySpec("7"),
                KbKeySpec("8"),
                KbKeySpec("9"),
                KbKeySpec(";"),
                KbKeySpec(":")
            ),
            listOf(
                KbKeySpec("."),
                KbKeySpec("0"),
                KbKeySpec(","),
                KbKeySpec("e"),
                KbKeySpec("✓", "OK", 1f, KbKeyStyle.CONFIRM)
            )
        )
    }
}
