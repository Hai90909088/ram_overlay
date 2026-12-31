package com.ramdaemon.overlay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.ramdaemon.overlay.R
import com.ramdaemon.overlay.UserAppItem
import java.util.Locale

class MainUiState {
    var overlayPermissionGranted by mutableStateOf(false)
    var isOverlayRunning by mutableStateOf(false)
    var bubbleSizeDp by mutableIntStateOf(68)
    var packageName by mutableStateOf("")
    var pidText by mutableStateOf("")
    var tokenText by mutableStateOf("")
    var useRoot by mutableStateOf(true)
    var antiDetectMenu by mutableStateOf(true)
    var engineInfoText by mutableStateOf("Chế độ: App UI điều khiển\nĐang kiểm tra Module Core...")
    var statusText by mutableStateOf("Trạng thái: Sẵn sàng")

    // App picker dialog
    var showAppPicker by mutableStateOf(false)
    var pickerApps by mutableStateOf<List<UserAppItem>>(emptyList())
    var pickerInfoText by mutableStateOf("Đang tải danh sách ứng dụng...")
}

@Composable
fun MainScreen(
    state: MainUiState,
    onGrantOverlay: () -> Unit,
    onBubbleSizeChange: (Int) -> Unit,
    onPackageChange: (String) -> Unit,
    onPidChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onUseRootChange: (Boolean) -> Unit,
    onAntiDetectChange: (Boolean) -> Unit,
    onOpenAppPicker: () -> Unit,
    onDismissAppPicker: () -> Unit,
    onSelectApp: (UserAppItem) -> Unit,
    onAutoResolveStart: () -> Unit,
    onToggleOverlay: () -> Unit
) {
    val cardShape = RoundedCornerShape(8.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(RdColors.BgDark)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_rd_logo),
                contentDescription = "RamDaemon Overlay",
                modifier = Modifier.size(44.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "RamDaemon Overlay",
                    color = RdColors.TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "UI Điều Khiển · Lõi xử lý chạy qua Module APatch/KernelSU",
                    color = RdColors.TextSecondary,
                    fontSize = 12.5.sp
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
                color = RdColors.TextSecondary,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(10.dp))
            RdActionButton(
                text = "Cấp quyền nổi",
                onClick = onGrantOverlay,
                enabled = !state.overlayPermissionGranted,
                fontSize = 13.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
            )
        }

        // Card 2: Bubble Size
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

                val previewDp = state.bubbleSizeDp.coerceIn(44, 112)
                val logoDp = (previewDp * 0.68f).dp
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

            Spacer(modifier = Modifier.height(6.dp))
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

        // Card 3: Target Package & Built-in Engine
        Spacer(modifier = Modifier.height(12.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(RdColors.BgCard, cardShape)
                .border(1.dp, RdColors.Border, cardShape)
                .padding(14.dp)
        ) {
            Text(
                text = "3. Chọn App / Package Name & Module Core",
                color = RdColors.AccentCyan,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Tìm app người dùng hoặc nhập Package Name",
                color = RdColors.TextSecondary,
                fontSize = 12.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RdInputBox(
                    value = state.packageName,
                    onValueChange = onPackageChange,
                    placeholder = "Ví dụ: com.dts.freefireth",
                    textColor = RdColors.TextMono,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    horizontalPadding = 12.dp,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                RdActionButton(
                    text = "Tìm App",
                    onClick = onOpenAppPicker,
                    textColor = RdColors.AccentCyan,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    horizontalPadding = 12.dp,
                    modifier = Modifier.height(42.dp)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "PID (tự động lấy)",
                        color = RdColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    RdInputBox(
                        value = state.pidText,
                        onValueChange = onPidChange,
                        placeholder = "Tự điền",
                        textColor = RdColors.TextPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        keyboardType = KeyboardType.Number,
                        horizontalPadding = 12.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1.5f)) {
                    Text(
                        text = "Token nội bộ (tự điền)",
                        color = RdColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    RdInputBox(
                        value = state.tokenText,
                        onValueChange = onTokenChange,
                        placeholder = "Tự sinh khi Start",
                        textColor = RdColors.TextMono,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        horizontalPadding = 10.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            RdCompactCheckboxRow(
                checked = state.useRoot,
                onCheckedChange = onUseRootChange,
                label = "Dùng quyền Root (su) để đọc/ghi RAM tiến trình khác",
                labelColor = RdColors.TextPrimary,
                checkedBoxColor = RdColors.AccentCyan,
                fontSize = 12.5.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            RdCompactCheckboxRow(
                checked = state.antiDetectMenu,
                onCheckedChange = onAntiDetectChange,
                label = "Chống app khác phát hiện menu nổi (giữ focus game, ẩn Accessibility, cho phép chụp màn hình)",
                labelColor = RdColors.AccentEmerald,
                checkedBoxColor = RdColors.AccentCyan,
                fontSize = 12.sp
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                RdActionButton(
                    text = "Lấy PID & Chạy",
                    onClick = onAutoResolveStart,
                    textColor = RdColors.AccentEmerald,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                RdActionButton(
                    text = if (state.isOverlayRunning) "Tắt Nút Nổi" else "Bật Nút Nổi",
                    onClick = onToggleOverlay,
                    backgroundColor = RdColors.AccentCyan,
                    borderColor = null,
                    textColor = RdColors.BgDark,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1.1f)
                        .height(44.dp)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = state.engineInfoText,
                color = RdColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = state.statusText,
                color = RdColors.TextMono,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
    }

    if (state.showAppPicker) {
        UserAppPickerDialog(
            apps = state.pickerApps,
            infoText = state.pickerInfoText,
            onSelect = onSelectApp,
            onDismiss = onDismissAppPicker
        )
    }
}

@Composable
private fun UserAppPickerDialog(
    apps: List<UserAppItem>,
    infoText: String,
    onSelect: (UserAppItem) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(apps, query) {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) {
            apps
        } else {
            apps.filter {
                it.appName.lowercase(Locale.US).contains(q) ||
                    it.packageName.lowercase(Locale.US).contains(q) ||
                    it.processName.lowercase(Locale.US).contains(q) ||
                    it.pid.toString().contains(q)
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        val dialogShape = RoundedCornerShape(12.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(dialogShape)
                .background(RdColors.BgPanel, dialogShape)
                .border(1.dp, RdColors.Border, dialogShape)
                .padding(14.dp)
        ) {
            Text(
                text = "Chọn ứng dụng đang chạy",
                color = RdColors.AccentCyan,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            RdInputBox(
                value = query,
                onValueChange = { query = it },
                placeholder = "Tìm tên app hoặc package...",
                fontSize = 13.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = infoText,
                color = RdColors.TextSecondary,
                fontSize = 11.5.sp
            )
            Spacer(modifier = Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(
                    items = filtered,
                    key = { idx, item -> "${item.pid}:${item.processName}:${item.packageName}:$idx" }
                ) { _, item ->
                    UserAppRowCard(
                        item = item,
                        showKillButton = false,
                        onClick = { onSelect(item) },
                        onKillClick = null
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            RdActionButton(
                text = "Đóng",
                onClick = onDismiss,
                textColor = RdColors.TextSecondary,
                fontSize = 12.5.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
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
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
