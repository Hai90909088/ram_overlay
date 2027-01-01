package com.ramdaemon.overlay.ui.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.ALL_DATA_TYPES
import com.ramdaemon.overlay.ActiveSheet
import com.ramdaemon.overlay.KbFieldId
import com.ramdaemon.overlay.ScanOp
import com.ramdaemon.overlay.ui.theme.JetBrainsMonoFontFamily
import com.ramdaemon.overlay.ui.theme.RdColors

@Composable
fun OperatorPickerOverlay(
    currentOp: ScanOp,
    onSelectOp: (ScanOp) -> Unit,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RdColors.BgScrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                ),
            shape = RoundedCornerShape(14.dp),
            color = RdColors.BgPanel,
            border = BorderStroke(1.dp, RdColors.Border)
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Chọn toán tử quét",
                    color = RdColors.AccentCyan,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(2.dp))

                ScanOp.entries.forEach { op ->
                    val selected = op == currentOp
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) RdColors.BgCardSelected else RdColors.BgInput)
                            .border(
                                1.dp,
                                if (selected) RdColors.AccentCyan else RdColors.BorderInput,
                                RoundedCornerShape(8.dp)
                            )
                            .clickable { onSelectOp(op) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = op.symbol,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = RdColors.AccentCyan,
                            modifier = Modifier.width(32.dp)
                        )
                        Text(
                            text = op.hint,
                            fontSize = 11.sp,
                            color = RdColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                OverlayActionButton(
                    text = "Đóng",
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    height = 36.dp,
                    containerColor = RdColors.BgInput,
                    contentColor = RdColors.TextSecondary
                )
            }
        }
    }
}

@Composable
fun ActionSheetOverlay(
    state: OverlayUiState,
    onDismiss: () -> Unit,
    onSheetNewValueChange: (String) -> Unit,
    onBatchEditValueChange: (String) -> Unit,
    onOpenBuiltInKeyboard: (KbFieldId) -> Unit,
    onRequestSystemFocus: () -> Unit,
    onRestoreNoFocus: () -> Unit,
    onSheetFreeze: () -> Unit,
    onSheetWatch: () -> Unit,
    onSheetWrite: () -> Unit,
    onSheetCopyAddr: () -> Unit,
    onApplyBatchEdit: () -> Unit,
    onToggleDraftDataType: (String, Boolean) -> Unit,
    onSelectTypePreset: (Set<String>) -> Unit,
    onConfirmDataTypes: () -> Unit
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(RdColors.BgScrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        val isLandscape = maxWidth > maxHeight
        val landscapeListMaxH = (maxHeight - 170.dp).coerceAtLeast(130.dp)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                ),
            shape = RoundedCornerShape(14.dp),
            color = RdColors.BgPanel,
            border = BorderStroke(1.dp, RdColors.Border)
        ) {
            Column(
                modifier = Modifier.padding(12.dp)
            ) {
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
                        if (state.sheetSub.isNotBlank()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = state.sheetSub,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = RdColors.TextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    OverlayActionButton(
                        text = "✕",
                        onClick = onDismiss,
                        modifier = Modifier.width(32.dp),
                        height = 30.dp,
                        containerColor = RdColors.BgInput,
                        contentColor = RdColors.AccentRed,
                        fontSize = 12.sp
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clipToBounds()
                ) {
                    BufferedSlot(
                        visible = state.activeSheet == ActiveSheet.EDIT_SINGLE,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                        OverlayTextField(
                            fieldId = KbFieldId.SHEET_NEW_VALUE,
                            value = state.sheetNewValue,
                            onValueChange = onSheetNewValueChange,
                            placeholder = "Nhập giá trị mới...",
                            useBuiltInKeyboard = state.useBuiltInKeyboard,
                            isActiveBuiltInField = state.kbVisible && state.activeKbField == KbFieldId.SHEET_NEW_VALUE,
                            kbCursor = state.kbCursor,
                            onOpenBuiltInKeyboard = onOpenBuiltInKeyboard,
                            onRequestSystemFocus = onRequestSystemFocus,
                            onSystemImeDone = onRestoreNoFocus,
                            modifier = Modifier.fillMaxWidth(),
                            height = 40.dp,
                            fontSize = 13.sp
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        OverlayActionButton(
                            text = "Đóng băng giá trị (freeze_add + start)",
                            onClick = onSheetFreeze,
                            modifier = Modifier.fillMaxWidth(),
                            height = 36.dp,
                            containerColor = RdColors.AccentCyan,
                            contentColor = RdColors.BgDark,
                            borderColor = RdColors.AccentCyan,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        OverlayActionButton(
                            text = "Theo dõi trực tiếp (live watch)",
                            onClick = onSheetWatch,
                            modifier = Modifier.fillMaxWidth(),
                            height = 36.dp,
                            containerColor = RdColors.AccentCyan,
                            contentColor = RdColors.BgDark,
                            borderColor = RdColors.AccentCyan,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        OverlayActionButton(
                            text = "Ghi ${state.sheetType} 1 lần (Write)",
                            onClick = onSheetWrite,
                            modifier = Modifier.fillMaxWidth(),
                            height = 36.dp,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.AccentEmerald,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        OverlayActionButton(
                            text = "Sao chép địa chỉ (Clipboard)",
                            onClick = onSheetCopyAddr,
                            modifier = Modifier.fillMaxWidth(),
                            height = 34.dp,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OverlayActionButton(
                            text = "Đóng",
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth(),
                            height = 34.dp,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.TextSecondary,
                            fontSize = 12.sp
                        )
                        }
                    }

                    BufferedSlot(
                        visible = state.activeSheet == ActiveSheet.BATCH_EDIT,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                        OverlayTextField(
                            fieldId = KbFieldId.BATCH_EDIT_VALUE,
                            value = state.batchEditValue,
                            onValueChange = onBatchEditValueChange,
                            placeholder = "Giá trị mới cho tối đa 150 kết quả (vd: 999)",
                            useBuiltInKeyboard = state.useBuiltInKeyboard,
                            isActiveBuiltInField = state.kbVisible && state.activeKbField == KbFieldId.BATCH_EDIT_VALUE,
                            kbCursor = state.kbCursor,
                            onOpenBuiltInKeyboard = onOpenBuiltInKeyboard,
                            onRequestSystemFocus = onRequestSystemFocus,
                            onSystemImeDone = onRestoreNoFocus,
                            modifier = Modifier.fillMaxWidth(),
                            height = 40.dp,
                            fontSize = 12.5.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OverlayActionButton(
                            text = "Áp dụng Edit All",
                            onClick = onApplyBatchEdit,
                            modifier = Modifier.fillMaxWidth(),
                            height = 36.dp,
                            containerColor = RdColors.AccentCyan,
                            contentColor = RdColors.BgDark,
                            borderColor = RdColors.AccentCyan,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OverlayActionButton(
                            text = "Đóng",
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth(),
                            height = 34.dp,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.TextSecondary,
                            fontSize = 12.sp
                        )
                        }
                    }

                    BufferedSlot(
                        visible = state.activeSheet == ActiveSheet.DATA_TYPES,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(30.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            OverlayActionButton(
                                text = "ALL",
                                onClick = { onSelectTypePreset(ALL_DATA_TYPES.map { it.key }.toSet()) },
                                modifier = Modifier.weight(1f),
                                height = 30.dp,
                                fontSize = 10.sp
                            )
                            OverlayActionButton(
                                text = "INTs",
                                onClick = { onSelectTypePreset(setOf("BYTE", "SHORT", "INT", "LONG", "OBSCURED_INT")) },
                                modifier = Modifier.weight(1f),
                                height = 30.dp,
                                fontSize = 10.sp
                            )
                            OverlayActionButton(
                                text = "FLOATs",
                                onClick = { onSelectTypePreset(setOf("FLOAT16", "FLOAT", "DOUBLE", "BIGDOUBLE", "OBSCURED_FLOAT")) },
                                modifier = Modifier.weight(1.2f),
                                height = 30.dp,
                                fontSize = 10.sp
                            )
                            OverlayActionButton(
                                text = "SPEC",
                                onClick = { onSelectTypePreset(setOf("OBSCURED_INT", "OBSCURED_FLOAT")) },
                                modifier = Modifier.weight(1f),
                                height = 30.dp,
                                fontSize = 10.sp
                            )
                            OverlayActionButton(
                                text = "RESET",
                                onClick = { onSelectTypePreset(setOf("INT")) },
                                modifier = Modifier.weight(1.1f),
                                height = 30.dp,
                                contentColor = RdColors.AccentCyan,
                                fontSize = 10.sp
                            )
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (isLandscape) {
                                        Modifier
                                            .heightIn(max = landscapeListMaxH)
                                            .verticalScroll(rememberScrollState())
                                    } else {
                                        Modifier
                                    }
                                ),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ALL_DATA_TYPES.chunked(2).forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    pair.forEach { def ->
                                        val checked = def.key in state.draftDataTypes
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (checked) RdColors.BgCardSelected else RdColors.BgInput)
                                                .border(
                                                    1.dp,
                                                    if (checked) RdColors.AccentCyan else RdColors.BorderInput,
                                                    RoundedCornerShape(8.dp)
                                                )
                                                .clickable { onToggleDraftDataType(def.key, !checked) }
                                                .padding(horizontal = 4.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Checkbox(
                                                checked = checked,
                                                onCheckedChange = null,
                                                modifier = Modifier.size(22.dp),
                                                colors = CheckboxDefaults.colors(
                                                    checkedColor = RdColors.AccentCyan,
                                                    uncheckedColor = RdColors.TextSecondary,
                                                    checkmarkColor = RdColors.BgDark
                                                )
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = def.key,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (checked) RdColors.AccentCyan else RdColors.TextPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = def.subtitle,
                                                    fontSize = 9.sp,
                                                    color = RdColors.TextSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                    if (pair.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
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
                                text = state.dataTypesCountText,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                color = RdColors.TextSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            OverlayActionButton(
                                text = "Cancel",
                                onClick = onDismiss,
                                height = 34.dp,
                                containerColor = RdColors.BgInput,
                                contentColor = RdColors.TextSecondary,
                                fontSize = 11.5.sp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Button(
                                onClick = onConfirmDataTypes,
                                modifier = Modifier.height(34.dp),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RdColors.AccentCyan,
                                    contentColor = RdColors.BgDark
                                )
                            ) {
                                Text(
                                    text = "OK",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold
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
