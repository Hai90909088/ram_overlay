package com.ramdaemon.overlay.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.R
import com.ramdaemon.overlay.ui.theme.JetBrainsMonoFontFamily
import com.ramdaemon.overlay.ui.theme.RdColors
import kotlin.math.roundToInt

data class MainScreenUiState(
    val overlayPermissionGranted: Boolean = false,
    val overlayRunning: Boolean = false,
    val bubbleSizeDp: Int = 68,
    val useRoot: Boolean = true,
    val antiDetectMenu: Boolean = true,
    val engineInfoText: String = "Đang kiểm tra Module...",
    val statusText: String = "Trạng thái: Sẵn sàng"
)

@Composable
fun MainScreen(
    state: MainScreenUiState,
    onRequestOverlayPermission: () -> Unit,
    onBubbleSizeChanging: (Int) -> Unit,
    onBubbleSizeCommit: (Int) -> Unit,
    onUseRootChanged: (Boolean) -> Unit,
    onAntiDetectChanged: (Boolean) -> Unit,
    onToggleOverlay: () -> Unit
) {
    val toggleBtnColor by animateColorAsState(
        targetValue = if (state.overlayRunning) RdColors.AccentRed else RdColors.AccentCyan,
        label = "toggle_btn_color"
    )
    val toggleBtnTextColor = if (state.overlayRunning) Color.White else RdColors.BgDark

    Scaffold(
        containerColor = RdColors.BgDark,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(RdColors.BgDark)
                .drawBehind {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.04f),
                                Color.Transparent
                            ),
                            center = Offset(size.width * 0.85f, size.height * 0.08f),
                            radius = size.maxDimension * 0.65f
                        )
                    )
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                RdColors.AccentEmerald.copy(alpha = 0.03f),
                                Color.Transparent
                            ),
                            center = Offset(size.width * 0.12f, size.height * 0.85f),
                            radius = size.maxDimension * 0.55f
                        )
                    )
                }
                .padding(innerPadding)
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_rd_logo),
                        contentDescription = stringResource(id = R.string.app_name),
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "RamDaemon Overlay",
                            style = MaterialTheme.typography.headlineSmall,
                            color = RdColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "UI Điều Khiển · Lõi xử lý chạy qua Module APatch/KernelSU",
                            style = MaterialTheme.typography.bodySmall,
                            color = RdColors.TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Card 1: Overlay Permissions
                MainCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Layers,
                            contentDescription = null,
                            tint = RdColors.AccentCyan,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "1. Quyền hiển thị nút nổi",
                            style = MaterialTheme.typography.titleSmall,
                            color = RdColors.AccentCyan
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (state.overlayPermissionGranted) {
                                Icons.Rounded.CheckCircle
                            } else {
                                Icons.Rounded.WarningAmber
                            },
                            contentDescription = null,
                            tint = if (state.overlayPermissionGranted) {
                                RdColors.AccentEmerald
                            } else {
                                RdColors.AccentAmber
                            },
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (state.overlayPermissionGranted) {
                                "Quyền nút nổi (Overlay): ĐÃ CẤP"
                            } else {
                                "Quyền nút nổi (Overlay): CHƯA CẤP"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (state.overlayPermissionGranted) {
                                RdColors.AccentEmerald
                            } else {
                                RdColors.AccentAmber
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(
                        onClick = onRequestOverlayPermission,
                        enabled = !state.overlayPermissionGranted,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("grant_overlay_button"),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(
                            1.dp,
                            if (state.overlayPermissionGranted) {
                                RdColors.BorderInput.copy(alpha = 0.5f)
                            } else {
                                RdColors.AccentCyan.copy(alpha = 0.6f)
                            }
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.TextPrimary,
                            disabledContainerColor = RdColors.BgInput.copy(alpha = 0.45f),
                            disabledContentColor = RdColors.TextSecondary
                        )
                    ) {
                        Text(
                            text = if (state.overlayPermissionGranted) "Đã cấp quyền nổi" else "Cấp quyền nổi",
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                }

                // Card 2: Bubble Size Slider + Live Preview
                MainCard {
                    val clampedSize = state.bubbleSizeDp.coerceIn(44, 112)
                    val targetPreviewDp = ((clampedSize - 44f) / (112f - 44f) * (76f - 40f) + 40f).dp
                    val animatedPreviewDp by animateDpAsState(
                        targetValue = targetPreviewDp,
                        animationSpec = spring(),
                        label = "bubble_preview_size"
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = null,
                                    tint = RdColors.AccentCyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "2. Kích thước nút nổi",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = RdColors.AccentCyan
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Kích thước hiện tại: $clampedSize dp",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 12.sp,
                                color = RdColors.TextSecondary
                            )
                        }

                        Box(
                            modifier = Modifier.size(80.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val previewShape = RoundedCornerShape((animatedPreviewDp.value * 0.23f).dp)
                            Box(
                                modifier = Modifier
                                    .size(animatedPreviewDp)
                                    .clip(previewShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.ic_rd_logo),
                                    contentDescription = stringResource(id = R.string.app_name),
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }

                    Slider(
                        value = clampedSize.toFloat(),
                        onValueChange = { onBubbleSizeChanging(it.roundToInt().coerceIn(44, 112)) },
                        onValueChangeFinished = { onBubbleSizeCommit(clampedSize) },
                        valueRange = 44f..112f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bubble_size_slider"),
                        colors = SliderDefaults.colors(
                            thumbColor = RdColors.CyanBright,
                            activeTrackColor = RdColors.AccentCyan,
                            inactiveTrackColor = RdColors.BorderInput
                        )
                    )
                }

                // Card 3: Core Options, Diagnostics & Launch Button
                MainCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = RdColors.AccentCyan,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "3. Cấu hình lõi & Điều khiển",
                            style = MaterialTheme.typography.titleSmall,
                            color = RdColors.AccentCyan
                        )
                    }

                    MainOptionCheckboxRow(
                        checked = state.useRoot,
                        onCheckedChange = onUseRootChanged,
                        label = "Dùng quyền Root (su) để đọc/ghi RAM tiến trình khác",
                        labelColor = RdColors.TextPrimary,
                        testTag = "checkbox_use_root"
                    )

                    MainOptionCheckboxRow(
                        checked = state.antiDetectMenu,
                        onCheckedChange = onAntiDetectChanged,
                        label = "Chống app khác phát hiện menu nổi (ẩn Accessibility, cho phép chụp màn hình)",
                        labelColor = RdColors.AccentEmerald,
                        testTag = "checkbox_anti_detect"
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Surface(
                        color = RdColors.BgInput,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, RdColors.Border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(104.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = state.engineInfoText,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = RdColors.TextSecondary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = state.statusText,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = RdColors.TextMono,
                                minLines = 2,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Button(
                        onClick = onToggleOverlay,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("toggle_overlay_button"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = toggleBtnColor,
                            contentColor = toggleBtnTextColor
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (state.overlayRunning) "Tắt Nút Nổi" else "Bật Nút Nổi",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MainCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = RdColors.BgCard,
        border = BorderStroke(1.dp, RdColors.Border)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            content()
        }
    }
}

@Composable
private fun MainOptionCheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    labelColor: Color,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(
                checkedColor = RdColors.AccentCyan,
                uncheckedColor = RdColors.TextSecondary,
                checkmarkColor = RdColors.BgDark
            )
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = labelColor,
            modifier = Modifier.weight(1f)
        )
    }
}
