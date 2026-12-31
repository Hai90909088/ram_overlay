package com.ramdaemon.overlay.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable
fun OverlayActionSheet(
    state: OverlayUiState,
    callbacks: OverlayMenuCallbacks
) {
    if (state.activeSheet == ActiveSheet.NONE) return

    val scrimInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }
    val cardShape = RoundedCornerShape(12.dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RdColors.SheetScrim)
            .clickable(interactionSource = scrimInteraction, indication = null) {
                callbacks.onDismissSheet()
            }
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(RdColors.BgCard, cardShape)
                .border(1.dp, RdColors.Border, cardShape)
                .clickable(interactionSource = cardInteraction, indication = null) { }
                .padding(12.dp)
        ) {
            // Sheet Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.sheetTitle,
                        color = RdColors.AccentCyan,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (state.sheetSub.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = state.sheetSub,
                            color = RdColors.TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                RdActionButton(
                    text = "✕",
                    onClick = callbacks::onDismissSheet,
                    textColor = RdColors.AccentRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    horizontalPadding = 0.dp,
                    modifier = Modifier.size(28.dp)
                )
            }

            when (state.activeSheet) {
                ActiveSheet.EDIT_SINGLE -> {
                    Spacer(modifier = Modifier.height(8.dp))
                    RdInputBox(
                        value = state.sheetNewValue,
                        onValueChange = { state.sheetNewValue = it },
                        placeholder = "Nhập giá trị mới...",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isBuiltInActive = state.kbVisible && state.activeKbField == KbFieldId.SHEET_NEW_VALUE,
                        builtInCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = { callbacks.onOpenBuiltInKeyboard(KbFieldId.SHEET_NEW_VALUE) },
                        onSystemFocusRequest = callbacks::onRequestSystemKeyboardFocus,
                        onSystemDone = callbacks::onRestoreNoFocus,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    RdActionButton(
                        text = "Đóng băng giá trị (freeze_add + start)",
                        onClick = callbacks::onSheetFreeze,
                        backgroundColor = RdColors.CyanBright,
                        borderColor = null,
                        textColor = RdColors.BgDark,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    RdActionButton(
                        text = "Theo dõi trực tiếp (live watch)",
                        onClick = callbacks::onSheetWatch,
                        backgroundColor = RdColors.CyanBright,
                        borderColor = null,
                        textColor = RdColors.BgDark,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    RdActionButton(
                        text = state.sheetWriteButtonText,
                        onClick = callbacks::onSheetWrite,
                        textColor = RdColors.AccentEmerald,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    RdActionButton(
                        text = "Sao chép địa chỉ (Clipboard)",
                        onClick = callbacks::onSheetCopyAddr,
                        textColor = RdColors.TextPrimary,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    RdActionButton(
                        text = "Đóng",
                        onClick = callbacks::onDismissSheet,
                        textColor = RdColors.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                    )
                }

                ActiveSheet.BATCH_EDIT -> {
                    Spacer(modifier = Modifier.height(8.dp))
                    RdInputBox(
                        value = state.batchEditValue,
                        onValueChange = { state.batchEditValue = it },
                        placeholder = "Giá trị mới cho tối đa 150 kết quả (vd: 999)",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isBuiltInActive = state.kbVisible && state.activeKbField == KbFieldId.BATCH_EDIT_VALUE,
                        builtInCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = { callbacks.onOpenBuiltInKeyboard(KbFieldId.BATCH_EDIT_VALUE) },
                        onSystemFocusRequest = callbacks::onRequestSystemKeyboardFocus,
                        onSystemDone = callbacks::onRestoreNoFocus,
                        fontSize = 12.5.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    RdActionButton(
                        text = "Áp dụng Edit All",
                        onClick = callbacks::onApplyBatchEdit,
                        backgroundColor = RdColors.CyanBright,
                        borderColor = null,
                        textColor = RdColors.BgDark,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    RdActionButton(
                        text = "Đóng",
                        onClick = callbacks::onDismissSheet,
                        textColor = RdColors.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                    )
                }

                ActiveSheet.DATA_TYPES -> {
                    Spacer(modifier = Modifier.height(6.dp))
                    // Presets row: ALL | INTs | FLOATs | SPEC | RESET
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(30.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        RdActionButton(
                            text = "ALL",
                            onClick = { callbacks.onApplyDataTypePreset(ALL_DATA_TYPES.map { it.key }.toSet()) },
                            fontSize = 10.sp,
                            horizontalPadding = 2.dp,
                            modifier = Modifier
                                .weight(1f)
                                .height(30.dp)
                        )
                        RdActionButton(
                            text = "INTs",
                            onClick = {
                                callbacks.onApplyDataTypePreset(
                                    setOf("BYTE", "SHORT", "INT", "LONG", "OBSCURED_INT")
                                )
                            },
                            fontSize = 10.sp,
                            horizontalPadding = 2.dp,
                            modifier = Modifier
                                .weight(1f)
                                .height(30.dp)
                        )
                        RdActionButton(
                            text = "FLOATs",
                            onClick = {
                                callbacks.onApplyDataTypePreset(
                                    setOf("FLOAT16", "FLOAT", "DOUBLE", "BIGDOUBLE", "OBSCURED_FLOAT")
                                )
                            },
                            fontSize = 10.sp,
                            horizontalPadding = 2.dp,
                            modifier = Modifier
                                .weight(1.2f)
                                .height(30.dp)
                        )
                        RdActionButton(
                            text = "SPEC",
                            onClick = {
                                callbacks.onApplyDataTypePreset(setOf("OBSCURED_INT", "OBSCURED_FLOAT"))
                            },
                            fontSize = 10.sp,
                            horizontalPadding = 2.dp,
                            modifier = Modifier
                                .weight(1f)
                                .height(30.dp)
                        )
                        RdActionButton(
                            text = "RESET",
                            onClick = { callbacks.onApplyDataTypePreset(setOf("INT")) },
                            textColor = RdColors.AccentCyan,
                            fontSize = 10.sp,
                            horizontalPadding = 2.dp,
                            modifier = Modifier
                                .weight(1.1f)
                                .height(30.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    // 2-column scrollable grid of 10 types
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val pairs = ALL_DATA_TYPES.chunked(2)
                        val itemShape = RoundedCornerShape(8.dp)
                        for (pair in pairs) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                for (dt in pair) {
                                    val checked = dt.key in state.draftDataTypes
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(itemShape)
                                            .background(RdColors.BgInput, itemShape)
                                            .border(
                                                1.dp,
                                                if (checked) RdColors.BorderSelected else RdColors.BorderInput,
                                                itemShape
                                            )
                                            .clickable { callbacks.onToggleDraftDataType(dt.key) }
                                            .padding(horizontal = 6.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        RdCheckSquare(checked = checked)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = dt.key,
                                                color = if (checked) RdColors.AccentCyan else RdColors.TextPrimary,
                                                fontSize = if (dt.key.length > 10) 9.5.sp else 10.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = dt.subtitle,
                                                color = RdColors.TextSecondary,
                                                fontSize = 9.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = state.dataTypesSummaryText,
                            color = RdColors.TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                        RdActionButton(
                            text = "Cancel",
                            onClick = callbacks::onDismissSheet,
                            textColor = RdColors.TextSecondary,
                            fontSize = 11.5.sp,
                            horizontalPadding = 12.dp,
                            modifier = Modifier.height(34.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        RdActionButton(
                            text = "OK",
                            onClick = callbacks::onConfirmDataTypes,
                            backgroundColor = RdColors.CyanBright,
                            borderColor = null,
                            textColor = RdColors.BgDark,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            horizontalPadding = 16.dp,
                            modifier = Modifier.height(34.dp)
                        )
                    }
                }

                ActiveSheet.NONE -> {}
            }
        }
    }
}

private enum class KbKeyStyle { NORMAL, CYAN_ACCENT, CLEAR, CONFIRM }

private data class KbKeySpec(
    val label: String,
    val action: String = label,
    val weight: Float = 1f,
    val style: KbKeyStyle = KbKeyStyle.NORMAL
)

@Composable
fun OverlayBuiltInKeyboard(
    state: OverlayUiState,
    callbacks: OverlayMenuCallbacks,
    modifier: Modifier = Modifier
) {
    if (!state.kbVisible) return

    val view = LocalView.current
    val panelShape = RoundedCornerShape(12.dp)
    val previewShape = RoundedCornerShape(8.dp)
    val panelInteraction = remember { MutableInteractionSource() }

    val targetText = state.activeKbField?.let { state.getFieldText(it) } ?: ""
    val safeCursor = state.kbCursor.coerceIn(0, targetText.length)
    val previewAnnotated = buildAnnotatedString {
        append(targetText.substring(0, safeCursor))
        withStyle(SpanStyle(color = RdColors.AccentCyan, fontWeight = FontWeight.Bold)) {
            append("|")
        }
        append(targetText.substring(safeCursor))
    }

    val keyHeight = if (state.activeKbMode == KbMode.ABC) 34.dp else 38.dp
    val rows: List<List<KbKeySpec>> = remember(state.activeKbMode, state.kbShiftEnabled) {
        when (state.activeKbMode) {
            KbMode.ABC -> {
                fun ch(lower: String): KbKeySpec {
                    val v = if (state.kbShiftEnabled) lower.uppercase(Locale.US) else lower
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
                            if (state.kbShiftEnabled) KbKeyStyle.CYAN_ACCENT else KbKeyStyle.NORMAL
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

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(panelShape)
            .background(RdColors.BgCard, panelShape)
            .border(1.dp, RdColors.Border, panelShape)
            .clickable(interactionSource = panelInteraction, indication = null) { }
            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 8.dp)
    ) {
        // Top Toolbar: ‹ › [preview |] [ABC] [123] [HEX] ⌄
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .height(28.dp)
                    .clickable { callbacks.onKbCursorMove(-1) },
                contentAlignment = Alignment.Center
            ) {
                Text("‹", color = RdColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .height(28.dp)
                    .clickable { callbacks.onKbCursorMove(1) },
                contentAlignment = Alignment.Center
            ) {
                Text("›", color = RdColors.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(26.dp)
                    .padding(horizontal = 4.dp)
                    .clip(previewShape)
                    .background(RdColors.BgInput, previewShape)
                    .border(1.dp, RdColors.BorderInput, previewShape)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(
                    text = previewAnnotated,
                    color = RdColors.TextPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            KbModeChip("ABC", state.activeKbMode == KbMode.ABC) { callbacks.onKbModeChange(KbMode.ABC) }
            Spacer(modifier = Modifier.width(4.dp))
            KbModeChip("123", state.activeKbMode == KbMode.NUM) { callbacks.onKbModeChange(KbMode.NUM) }
            Spacer(modifier = Modifier.width(4.dp))
            KbModeChip("HEX", state.activeKbMode == KbMode.HEX) { callbacks.onKbModeChange(KbMode.HEX) }
            Spacer(modifier = Modifier.width(2.dp))
            Box(
                modifier = Modifier
                    .width(26.dp)
                    .height(28.dp)
                    .clickable { callbacks.onHideBuiltInKeyboard() },
                contentAlignment = Alignment.Center
            ) {
                Text("⌄", color = RdColors.AccentCyan, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Dynamic Key Rows
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val keyShape = RoundedCornerShape(6.dp)
            for (row in rows) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (spec in row) {
                        val (bg, border, textColor) = when (spec.style) {
                            KbKeyStyle.NORMAL -> Triple(RdColors.KbNormalBg, RdColors.KbNormalBorder, RdColors.KbNormalText)
                            KbKeyStyle.CYAN_ACCENT -> Triple(RdColors.KbCyanBg, RdColors.KbCyanBorder, RdColors.KbCyanText)
                            KbKeyStyle.CLEAR -> Triple(RdColors.KbClearBg, RdColors.KbClearBorder, RdColors.KbClearText)
                            KbKeyStyle.CONFIRM -> Triple(RdColors.KbConfirmBg, RdColors.KbConfirmBorder, RdColors.KbConfirmText)
                        }
                        val fontSize = when {
                            spec.label == "SPACE" || spec.label == "CLR" -> 10.5.sp
                            state.activeKbMode == KbMode.ABC && spec.label.length == 1 -> 13.sp
                            else -> 14.sp
                        }
                        val fontWeight = if (spec.style == KbKeyStyle.CONFIRM || spec.style == KbKeyStyle.CYAN_ACCENT) {
                            FontWeight.Bold
                        } else {
                            FontWeight.Normal
                        }
                        Box(
                            modifier = Modifier
                                .weight(spec.weight)
                                .height(keyHeight)
                                .clip(keyShape)
                                .background(bg, keyShape)
                                .border(1.dp, border, keyShape)
                                .clickable {
                                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    callbacks.onKbKeyAction(spec.action)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = spec.label,
                                color = textColor,
                                fontSize = fontSize,
                                fontWeight = fontWeight,
                                maxLines = 1
                            )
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
    val shape = RoundedCornerShape(if (active) 10.dp else 8.dp)
    Box(
        modifier = Modifier
            .width(36.dp)
            .height(26.dp)
            .clip(shape)
            .background(if (active) RdColors.BgCardSelected else RdColors.BtnSecondaryBg, shape)
            .border(
                width = if (active) 1.5.dp else 1.dp,
                color = if (active) RdColors.BorderSelected else RdColors.BtnSecondaryBorder,
                shape = shape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (active) RdColors.AccentCyan else RdColors.TextSecondary,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
