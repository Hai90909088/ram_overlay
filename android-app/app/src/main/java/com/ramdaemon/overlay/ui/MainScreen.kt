package com.ramdaemon.overlay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.R
import com.ramdaemon.overlay.UserAppItem
import java.util.Locale

class MainUiState {
    var overlayPermissionGranted by mutableStateOf(false)
    var isOverlayRunning by mutableStateOf(false)
    var bubbleSizeDp by mutableIntStateOf(68)
    var useRoot by mutableStateOf(true)
    var antiDetectMenu by mutableStateOf(true)
    var engineInfoText by mutableStateOf("Đang kiểm tra Module...")
    var statusText by mutableStateOf("Trạng thái: Sẵn sàng")
}

@Composable
fun MainScreen(
    state: MainUiState,
    onGrantOverlay: () -> Unit,
    onBubbleSizeChange: (Int) -> Unit,
    onUseRootChange: (Boolean) -> Unit,
    onAntiDetectChange: (Boolean) -> Unit,
    onToggleOverlay: () -> Unit
) {
    val cardShape = RoundedCornerShape(10.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RdColors.BgDark)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_rd_logo),
                contentDescription = "RamDaemon Overlay",
                modifier = Modifier.size(42.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "RamDaemon Overlay",
                    color = RdColors.TextPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "UI Điều Khiển · Lõi xử lý chạy qua Module APatch/KernelSU",
                    color = RdColors.TextSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Card 1: Permissions
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(RdColors.BgCard, cardShape)
                .border(1.dp, RdColors.Border, cardShape)
                .padding(14.dp)
        ) {
            Text(
                text = "1. Quyền hiển thị nút nổi",
                color = RdColors.AccentCyan,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "• Quyền nút nổi (Overlay): " + if (state.overlayPermissionGranted) "ĐÃ CẤP" else "CHƯA CẤP",
                color = if (state.overlayPermissionGranted) RdColors.AccentEmerald else RdColors.AccentAmber,
                fontSize = 12.5.sp
            )
            Spacer(modifier = Modifier.height(10.dp))
            RdActionButton(
                text = if (state.overlayPermissionGranted) "Đã cấp quyền nổi" else "Cấp quyền nổi",
                onClick = onGrantOverlay,
                enabled = !state.overlayPermissionGranted,
                fontSize = 13.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
            )
        }

        // Card 2: Bubble Size (fixed-height preview box so slider never shifts layout)
        Spacer(modifier = Modifier.height(12.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(RdColors.BgCard, cardShape)
                .border(1.dp, RdColors.Border, cardShape)
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "2. Kích thước nút nổi",
                        color = RdColors.AccentCyan,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Kích thước hiện tại: ${state.bubbleSizeDp} dp",
                        color = RdColors.TextSecondary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                val previewDp = ((state.bubbleSizeDp.coerceIn(44, 112) - 44f) / (112f - 44f) * (76f - 40f) + 40f)
                val logoDp = (previewDp * 0.68f).dp
                Box(
                    modifier = Modifier.size(78.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(previewDp.dp)
                            .clip(CircleShape)
                            .background(RdColors.BubbleBg, CircleShape)
                            .border(2.dp, RdColors.AccentCyan, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_rd_logo),
                            contentDescription = "Preview",
                            modifier = Modifier.size(logoDp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Slider(
                value = state.bubbleSizeDp.toFloat().coerceIn(44f, 112f),
                onValueChange = { onBubbleSizeChange(it.toInt().coerceIn(44, 112)) },
                valueRange = 44f..112f,
                colors = SliderDefaults.colors(
                    thumbColor = RdColors.AccentCyan,
                    activeTrackColor = RdColors.AccentCyan,
                    inactiveTrackColor = RdColors.BorderInput
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Options & Module Info Card
        Spacer(modifier = Modifier.height(12.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(cardShape)
                .background(RdColors.BgCard, cardShape)
                .border(1.dp, RdColors.Border, cardShape)
                .padding(14.dp)
        ) {
            RdCompactCheckboxRow(
                checked = state.useRoot,
                onCheckedChange = onUseRootChange,
                label = "Dùng quyền Root (su) để đọc/ghi RAM tiến trình khác",
                labelColor = RdColors.TextPrimary,
                checkedBoxColor = RdColors.AccentCyan,
                fontSize = 12.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            RdCompactCheckboxRow(
                checked = state.antiDetectMenu,
                onCheckedChange = onAntiDetectChange,
                label = "Chống app khác phát hiện menu nổi (ẩn Accessibility, cho phép chụp màn hình)",
                labelColor = RdColors.AccentEmerald,
                checkedBoxColor = RdColors.AccentCyan,
                fontSize = 11.5.sp
            )

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = state.engineInfoText,
                color = RdColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = state.statusText,
                color = RdColors.TextMono,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.weight(1f))
            RdActionButton(
                text = if (state.isOverlayRunning) "Tắt Nút Nổi" else "Bật Nút Nổi",
                onClick = onToggleOverlay,
                backgroundColor = if (state.isOverlayRunning) RdColors.AccentRed else RdColors.AccentCyan,
                borderColor = null,
                textColor = if (state.isOverlayRunning) RdColors.TextPrimary else RdColors.BgDark,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                cornerRadius = 10.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
            )
        }
    }
}

@Composable
fun UserAppRowCard(
    item: UserAppItem,
    showKillButton: Boolean,
    onClick: () -> Unit,
    onKillClick: (() -> Unit)?
) {
    val shape = RoundedCornerShape(12.dp)
    val rssText = if (item.rssKb > 0L) {
        String.format(Locale.US, "%.0f MB", item.rssKb / 1024.0)
    } else if (!item.isSystemApp) {
        "USER"
    } else {
        "SYS"
    }
    val pidBadge = if (item.pid > 0) "PID ${item.pid}" else "Tap attach"
    val subText = if (item.processName.isNotBlank() && item.processName != item.packageName) {
        item.processName
    } else {
        item.packageName
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(RdColors.BgCard, shape)
            .border(1.dp, RdColors.Border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        DrawableImage(
            drawable = item.icon,
            contentDescription = item.appName,
            modifier = Modifier.size(32.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.appName,
                color = RdColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subText,
                color = RdColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = rssText,
                color = if (!item.isSystemApp) RdColors.AccentCyan else RdColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = pidBadge,
                color = RdColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.5.sp
            )
        }
        if (showKillButton && onKillClick != null && item.pid > 0) {
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(shape)
                    .background(RdColors.BgCard, shape)
                    .border(1.dp, RdColors.Border, shape)
                    .clickable(onClick = onKillClick),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "✕",
                    color = RdColors.AccentRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
