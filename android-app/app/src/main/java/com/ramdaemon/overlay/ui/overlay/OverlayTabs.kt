package com.ramdaemon.overlay.ui.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.ALL_MEMORY_REGIONS
import com.ramdaemon.overlay.KbFieldId
import com.ramdaemon.overlay.MemEntry
import com.ramdaemon.overlay.UserAppItem
import com.ramdaemon.overlay.formatSpeedRateLabel
import com.ramdaemon.overlay.ui.theme.JetBrainsMonoFontFamily
import com.ramdaemon.overlay.ui.theme.RdColors
import com.ramdaemon.overlay.ui.theme.speedTierInfo
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt

// =========================================================================
// TAB 0: PROCESSES
// =========================================================================

@Composable
fun ProcessesTab(
    state: OverlayUiState,
    onSelectApp: (UserAppItem) -> Unit,
    onKillApp: (UserAppItem) -> Unit,
    onDetachTarget: () -> Unit,
    onProcessSearchChange: (String) -> Unit,
    onRefreshProcesses: () -> Unit,
    onFilterModeChange: (ProcessFilterMode) -> Unit,
    onOpenBuiltInKeyboard: (KbFieldId) -> Unit,
    onRequestSystemFocus: () -> Unit,
    onRestoreNoFocus: () -> Unit
) {
    val query = state.processSearch.trim().lowercase(Locale.getDefault())
    val filteredProcesses = remember(state.allProcesses, state.processFilterMode, query) {
        state.allProcesses.filter { item ->
            val modeOk = when (state.processFilterMode) {
                ProcessFilterMode.ALL -> true
                ProcessFilterMode.USER -> !item.isSystemApp
            }
            val queryOk = query.isEmpty() ||
                item.appName.lowercase(Locale.getDefault()).contains(query) ||
                item.packageName.lowercase(Locale.getDefault()).contains(query) ||
                item.processName.lowercase(Locale.getDefault()).contains(query) ||
                (item.pid > 0 && item.pid.toString().contains(query))
            modeOk && queryOk
        }
    }

    val attachedTitle = when {
        state.attachedPid > 0 && state.attachedPackage.isNotBlank() -> {
            state.attachedLabel.ifBlank {
                state.attachedPackage.trim().substringBefore(':').substringBefore(' ')
                    .substringAfterLast('.').ifEmpty { state.attachedPackage }
            }
        }
        state.attachedPid > 0 -> "Attached Target"
        else -> "No Target Attached"
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Attached Target Banner
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = RdColors.BgCardSelected,
            border = BorderStroke(1.dp, RdColors.TealBorder)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(RdColors.TealPillBg)
                        .border(1.dp, RdColors.TealBorder, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "✓",
                        color = RdColors.AccentCyan,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (state.attachedPid > 0 && state.attachedIcon != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    DrawableAppIcon(
                        drawable = state.attachedIcon,
                        contentDescription = "App icon",
                        modifier = Modifier.size(22.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                Text(
                    text = attachedTitle,
                    color = RdColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )

                Spacer(modifier = Modifier.width(6.dp))

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(RdColors.EmeraldBg)
                        .border(1.dp, RdColors.AccentEmerald.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (state.attachedPid > 0) "PID ${state.attachedPid}" else "NONE",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = RdColors.AccentEmerald
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onDetachTarget),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "✕",
                        color = RdColors.TextSecondary,
                        fontSize = 13.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Search Processes Box
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp),
            shape = RoundedCornerShape(10.dp),
            color = RdColors.BgCard,
            border = BorderStroke(1.dp, RdColors.Border)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "Search",
                    tint = RdColors.AccentCyan,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                OverlayTextField(
                    fieldId = KbFieldId.PROCESS_SEARCH,
                    value = state.processSearch,
                    onValueChange = onProcessSearchChange,
                    placeholder = "Search processes",
                    useBuiltInKeyboard = state.useBuiltInKeyboard,
                    isActiveBuiltInField = state.kbVisible && state.activeKbField == KbFieldId.PROCESS_SEARCH,
                    kbCursor = state.kbCursor,
                    onOpenBuiltInKeyboard = onOpenBuiltInKeyboard,
                    onRequestSystemFocus = onRequestSystemFocus,
                    onSystemImeDone = onRestoreNoFocus,
                    modifier = Modifier.weight(1f),
                    height = 36.dp,
                    fontSize = 12.5.sp,
                    containerColor = Color.Transparent,
                    showBorder = false
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onRefreshProcesses),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh",
                        tint = RdColors.AccentCyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Filter Pills: ALL | USER
        val allCount = state.allProcesses.size
        val userCount = state.allProcesses.count { !it.isSystemApp }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val allActive = state.processFilterMode == ProcessFilterMode.ALL
            OverlayActionButton(
                text = "ALL ($allCount)",
                onClick = { onFilterModeChange(ProcessFilterMode.ALL) },
                modifier = Modifier.weight(1f),
                height = 34.dp,
                containerColor = if (allActive) RdColors.TealActive else RdColors.BgCard,
                contentColor = if (allActive) RdColors.TextPrimary else RdColors.TextSecondary,
                borderColor = if (allActive) RdColors.TealBorder else RdColors.Border
            )
            val userActive = state.processFilterMode == ProcessFilterMode.USER
            OverlayActionButton(
                text = "USER ($userCount)",
                onClick = { onFilterModeChange(ProcessFilterMode.USER) },
                modifier = Modifier.weight(1f),
                height = 34.dp,
                containerColor = if (userActive) RdColors.TealActive else RdColors.BgCard,
                contentColor = if (userActive) RdColors.TextPrimary else RdColors.TextSecondary,
                borderColor = if (userActive) RdColors.TealBorder else RdColors.Border
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Process List
        if (filteredProcesses.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Không tìm thấy tiến trình phù hợp.\nBấm ↻ để làm mới danh sách.",
                    color = RdColors.TextSecondary,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(
                    items = filteredProcesses,
                    key = { index, item -> "$index:${item.packageName}:${item.pid}" }
                ) { _, item ->
                    val isSelected = when {
                        state.attachedPid > 0 && item.pid > 0 -> item.pid == state.attachedPid
                        state.attachedPid <= 0 && state.attachedPackage.isNotBlank() ->
                            item.packageName == state.attachedPackage || item.processName == state.attachedPackage
                        else -> false
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelectApp(item) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) RdColors.TealPillBg else RdColors.BgCard,
                        border = BorderStroke(1.dp, RdColors.Border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            DrawableAppIcon(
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
                                    text = item.processName,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
                                    color = RdColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(horizontalAlignment = Alignment.End) {
                                val badgeTop = if (item.pid > 0) {
                                    if (item.rssKb > 0L) {
                                        String.format(Locale.getDefault(), "%.1f MB", item.rssKb / 1024.0)
                                    } else if (item.isSystemApp) "SYS" else "USER"
                                } else {
                                    if (item.isSystemApp) "SYS" else "USER"
                                }
                                Text(
                                    text = badgeTop,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = RdColors.AccentCyan
                                )
                                Text(
                                    text = if (item.pid > 0) "PID ${item.pid}" else "Tap attach",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    color = RdColors.TextSecondary
                                )
                            }
                            if (item.pid > 0) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(RdColors.BgInput)
                                        .border(1.dp, RdColors.Border, RoundedCornerShape(7.dp))
                                        .clickable { onKillApp(item) },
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
                }
            }
        }
    }
}

// =========================================================================
// TAB 1: MEMORY (SCAN)
// =========================================================================

@Composable
fun MemoryTab(
    state: OverlayUiState,
    onResetScan: () -> Unit,
    onUndo: () -> Unit,
    onToggleLive: () -> Unit,
    onRefreshResults: () -> Unit,
    onEditAll: () -> Unit,
    onCopySameCell: () -> Unit,
    onCopyAll: () -> Unit,
    onEntryClick: (MemEntry) -> Unit,
    onStopWatch: () -> Unit,
    onResultsScrollChanged: (Boolean) -> Unit,
    onScanValueChange: (String) -> Unit,
    onShowOperatorHint: () -> Unit,
    onOpenOperatorPicker: () -> Unit,
    onOpenDataTypes: () -> Unit,
    onNextScan: () -> Unit,
    onNewSearch: () -> Unit,
    onOpenBuiltInKeyboard: (KbFieldId) -> Unit,
    onRequestSystemFocus: () -> Unit,
    onRestoreNoFocus: () -> Unit
) {
    val listState = rememberLazyListState()
    LaunchedEffect(listState.isScrollInProgress) {
        onResultsScrollChanged(listState.isScrollInProgress)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Search Sub-bar: Search 1 + Undo Reset
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Search 1",
                color = RdColors.AccentCyan,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
            Box(
                modifier = Modifier
                    .padding(start = 10.dp)
                    .size(26.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onResetScan),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "+",
                    color = RdColors.AccentCyan,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            OverlayActionButton(
                text = "Undo",
                onClick = onUndo,
                height = 24.dp,
                containerColor = RdColors.BgInput,
                contentColor = RdColors.TextSecondary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.width(4.dp))
            OverlayActionButton(
                text = "Reset",
                onClick = onResetScan,
                height = 24.dp,
                containerColor = RdColors.BgInput,
                contentColor = RdColors.AccentRed,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Normal
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Matches Panel
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(10.dp),
            color = RdColors.BgCard,
            border = BorderStroke(1.dp, RdColors.Border)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = state.resultsCountText,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = RdColors.AccentCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        LiveBadgePill(
                            liveEnabled = state.liveAutoRefresh,
                            onClick = onToggleLive
                        )
                        Box(
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(24.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onRefreshResults),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "↻",
                                color = RdColors.TextSecondary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(5.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(30.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OverlayActionButton(
                            text = "Edit All",
                            onClick = onEditAll,
                            modifier = Modifier.weight(0.8f),
                            height = 30.dp,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.AccentAmber,
                            fontSize = 10.sp
                        )
                        OverlayActionButton(
                            text = "Copy cùng ô nhớ",
                            onClick = onCopySameCell,
                            enabled = !state.copySameCellBusy,
                            modifier = Modifier.weight(1.2f),
                            height = 30.dp,
                            containerColor = RdColors.TealActive,
                            contentColor = RdColors.AccentCyan,
                            borderColor = RdColors.TealBorder,
                            fontSize = 10.sp
                        )
                        OverlayActionButton(
                            text = "Copy toàn bộ",
                            onClick = onCopyAll,
                            enabled = !state.copyAllBusy,
                            modifier = Modifier.weight(1f),
                            height = 30.dp,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.AccentEmerald,
                            fontSize = 10.sp
                        )
                    }
                }

                HorizontalDivider(color = RdColors.Border, thickness = 1.dp)

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(6.dp)
                ) {
                    if (state.isWatchActive) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                        ) {
                            Text(
                                text = state.watchValuesText,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = RdColors.TextMono
                            )
                        }
                        OverlayActionButton(
                            text = "Dừng theo dõi",
                            onClick = onStopWatch,
                            modifier = Modifier.align(Alignment.BottomEnd),
                            height = 32.dp,
                            containerColor = RdColors.AccentCyan,
                            contentColor = RdColors.BgDark,
                            borderColor = RdColors.AccentCyan,
                            fontSize = 11.sp
                        )
                    } else if (state.scanResults.isEmpty()) {
                        Surface(
                            modifier = Modifier.align(Alignment.Center),
                            shape = RoundedCornerShape(10.dp),
                            color = RdColors.BgInput,
                            border = BorderStroke(1.dp, RdColors.Border)
                        ) {
                            Text(
                                text = state.memoryEmptyText,
                                color = RdColors.TextSecondary,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            itemsIndexed(
                                items = state.scanResults,
                                key = { index, entry -> "$index:${entry.addrHex}:${entry.typeName}" }
                            ) { _, entry ->
                                val key = "${entry.addrHex}:${entry.typeName}"
                                val changed = key in state.changedScanKeys
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onEntryClick(entry) },
                                    shape = RoundedCornerShape(8.dp),
                                    color = RdColors.BgPanel,
                                    border = BorderStroke(1.dp, RdColors.Border)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = entry.addrHex,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 11.5.sp,
                                                color = RdColors.TextMono
                                            )
                                            Text(
                                                text = entry.typeName.ifBlank { "INT" },
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = 10.sp,
                                                color = RdColors.TextSecondary
                                            )
                                        }
                                        Text(
                                            text = entry.valueStr,
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (changed) RdColors.AccentAmber else RdColors.AccentEmerald
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "+",
                                            color = RdColors.AccentCyan,
                                            fontSize = 14.sp,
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

        Spacer(modifier = Modifier.height(8.dp))

        // Bottom Search Control Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = RdColors.BgCard,
            border = BorderStroke(1.dp, RdColors.Border)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OverlayTextField(
                        fieldId = KbFieldId.SCAN_VALUE,
                        value = state.scanValue,
                        onValueChange = onScanValueChange,
                        placeholder = "Scan Value",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isActiveBuiltInField = state.kbVisible && state.activeKbField == KbFieldId.SCAN_VALUE,
                        kbCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = onOpenBuiltInKeyboard,
                        onRequestSystemFocus = onRequestSystemFocus,
                        onSystemImeDone = onRestoreNoFocus,
                        modifier = Modifier.weight(1f),
                        height = 40.dp,
                        fontSize = 12.5.sp,
                        fontFamily = JetBrainsMonoFontFamily
                    )

                    Box(
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .size(28.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onShowOperatorHint),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = "Info",
                            tint = RdColors.AccentCyan,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    OverlayActionButton(
                        text = "${state.scanOp.symbol} ▾",
                        onClick = onOpenOperatorPicker,
                        modifier = Modifier.width(64.dp),
                        height = 40.dp,
                        containerColor = RdColors.BgInput,
                        contentColor = RdColors.TextPrimary,
                        fontSize = 12.5.sp
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lightbulb,
                        contentDescription = "Hint",
                        tint = RdColors.AccentCyan,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = state.operatorHint,
                        color = RdColors.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        onClick = onOpenDataTypes,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        shape = RoundedCornerShape(8.dp),
                        color = RdColors.BgInput,
                        border = BorderStroke(1.dp, RdColors.BorderInput)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = state.selectedTypeLabel,
                                color = RdColors.TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = "Types",
                                tint = RdColors.AccentCyan,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }

                    OverlayActionButton(
                        text = "Next Scan",
                        onClick = onNextScan,
                        modifier = Modifier.weight(1f),
                        height = 36.dp,
                        containerColor = RdColors.BgInput,
                        contentColor = RdColors.TextSecondary,
                        fontSize = 11.sp
                    )

                    OverlayActionButton(
                        text = "New Search",
                        onClick = onNewSearch,
                        modifier = Modifier.weight(1f),
                        height = 36.dp,
                        containerColor = RdColors.AccentCyan,
                        contentColor = RdColors.BgDark,
                        borderColor = RdColors.AccentCyan,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}

// =========================================================================
// TAB 2: EDITOR
// =========================================================================

@Composable
fun EditorTab(
    state: OverlayUiState,
    onDeleteAll: () -> Unit,
    onEditAll: () -> Unit,
    onFreezeAll: () -> Unit,
    onUnfreezeAll: () -> Unit,
    onToggleLive: () -> Unit,
    onRefreshEditor: () -> Unit,
    onEntryClick: (MemEntry) -> Unit,
    onFreezeToggle: (MemEntry, Boolean) -> Unit,
    onDeleteEntry: (MemEntry) -> Unit,
    onEditorScrollChanged: (Boolean) -> Unit
) {
    val listState = rememberLazyListState()
    LaunchedEffect(listState.isScrollInProgress) {
        onEditorScrollChanged(listState.isScrollInProgress)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 4 Top Action Buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OverlayActionButton(
                text = "Delete All",
                onClick = onDeleteAll,
                enabled = state.editorDeleteAllEnabled,
                modifier = Modifier.weight(1f),
                height = 34.dp,
                containerColor = RdColors.BgCard,
                contentColor = RdColors.TextPrimary,
                borderColor = RdColors.Border,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
            OverlayActionButton(
                text = "Edit All",
                onClick = onEditAll,
                modifier = Modifier.weight(1f),
                height = 34.dp,
                containerColor = RdColors.BgCard,
                contentColor = RdColors.TextPrimary,
                borderColor = RdColors.Border,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
            OverlayActionButton(
                text = "Freeze All",
                onClick = onFreezeAll,
                modifier = Modifier.weight(1f),
                height = 34.dp,
                containerColor = RdColors.BgCard,
                contentColor = RdColors.TextPrimary,
                borderColor = RdColors.Border,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
            OverlayActionButton(
                text = "Unfreeze",
                onClick = onUnfreezeAll,
                modifier = Modifier.weight(1f),
                height = 34.dp,
                containerColor = RdColors.BgCard,
                contentColor = RdColors.TextPrimary,
                borderColor = RdColors.Border,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Live strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = state.editorCountText,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.5.sp,
                color = RdColors.TextSecondary,
                modifier = Modifier.weight(1f)
            )
            LiveBadgePill(
                liveEnabled = state.liveAutoRefresh,
                onClick = onToggleLive
            )
            Box(
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(24.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onRefreshEditor),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "↻",
                    color = RdColors.TextSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // 5-Column Table Header
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            color = RdColors.BgCard,
            border = BorderStroke(1.dp, RdColors.Border)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Address",
                    color = RdColors.TextPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1.35f)
                )
                Text(
                    text = "Type",
                    color = RdColors.TextPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(0.55f)
                )
                Text(
                    text = "Value",
                    color = RdColors.TextPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(0.75f)
                )
                Text(
                    text = "Freeze",
                    color = RdColors.TextPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(0.5f)
                )
                Text(
                    text = "Actions",
                    color = RdColors.TextPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(0.55f)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (state.editorEntries.isEmpty()) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = RdColors.BgCard,
                    border = BorderStroke(1.dp, RdColors.Border)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = "Empty",
                            tint = RdColors.TextSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "No addresses saved yet.",
                            color = RdColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Tap on results in the Memory tab to add them here.",
                            color = RdColors.TextSecondary,
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    itemsIndexed(
                        items = state.editorEntries,
                        key = { index, entry -> "$index:${entry.addrHex}:${entry.typeName}" }
                    ) { _, entry ->
                        val key = "${entry.addrHex}:${entry.typeName}"
                        val changed = key in state.changedEditorKeys
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onEntryClick(entry) },
                            shape = RoundedCornerShape(8.dp),
                            color = RdColors.BgCard,
                            border = BorderStroke(1.dp, RdColors.Border)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = entry.addrHex,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.5.sp,
                                    color = RdColors.TextMono,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1.35f)
                                )
                                Text(
                                    text = entry.typeName.ifBlank { "i32" },
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = RdColors.TextSecondary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.weight(0.55f)
                                )
                                Text(
                                    text = entry.valueStr,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (changed) RdColors.AccentAmber else RdColors.AccentEmerald,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(0.75f)
                                )
                                Box(
                                    modifier = Modifier.weight(0.5f),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Checkbox(
                                        checked = true,
                                        onCheckedChange = { checked -> onFreezeToggle(entry, checked) },
                                        modifier = Modifier.size(22.dp),
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = RdColors.AccentCyan,
                                            uncheckedColor = RdColors.TextSecondary,
                                            checkmarkColor = RdColors.BgDark
                                        )
                                    )
                                }
                                Box(
                                    modifier = Modifier.weight(0.55f),
                                    contentAlignment = Alignment.CenterEnd
                                ) {
                                    OverlayActionButton(
                                        text = "✕",
                                        onClick = { onDeleteEntry(entry) },
                                        modifier = Modifier.width(34.dp),
                                        height = 26.dp,
                                        containerColor = RdColors.BgInput,
                                        contentColor = RdColors.AccentRed,
                                        fontSize = 11.sp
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

// =========================================================================
// TAB 3: TURBO SPEEDHACK COCKPIT
// =========================================================================

private val SPEED_PRESETS_ARRAY = doubleArrayOf(0.1, 1.0, 3.0, 5.0, 10.0, 50.0, 500.0)

private fun speedRateToSliderPos(rate: Double): Float {
    val clamped = rate.coerceIn(0.1, 500.0)
    val minLog = log10(0.1)
    val maxLog = log10(500.0)
    return ((log10(clamped) - minLog) / (maxLog - minLog)).coerceIn(0.0, 1.0).toFloat()
}

private fun sliderPosToSpeedRate(pos: Float): Double {
    val minLog = log10(0.1)
    val maxLog = log10(500.0)
    val raw = 10.0.pow(minLog + pos.coerceIn(0f, 1f) * (maxLog - minLog))
    for (p in SPEED_PRESETS_ARRAY) {
        if (abs(raw - p) / p < 0.045) return p
    }
    return when {
        raw < 1.0 -> round(raw * 10.0) / 10.0
        raw < 10.0 -> round(raw * 2.0) / 2.0
        raw < 100.0 -> round(raw)
        else -> round(raw / 5.0) * 5.0
    }.coerceIn(0.1, 500.0)
}

@Composable
fun SpeedTab(
    state: OverlayUiState,
    onReset1x: () -> Unit,
    onEnableWrap: () -> Unit,
    onRefreshStatus: () -> Unit,
    onDisableWrap: () -> Unit,
    onApplyRate: (Double) -> Unit,
    onStepPreset: (Int) -> Unit,
    onSpeedPreviewChange: (Double?) -> Unit,
    onSpeedCustomChange: (String) -> Unit,
    onApplyCustomSpeed: () -> Unit,
    onSelectBurstRate: (Double) -> Unit,
    onToggleHoldTurbo: (Boolean) -> Unit,
    onToggleHookSleep: (Boolean) -> Unit,
    onToggleMiniHud: (Boolean) -> Unit,
    onSpeedBindAddrChange: (String) -> Unit,
    onBindAddr: () -> Unit,
    onUnbindAddr: () -> Unit,
    onBindFromEditor: () -> Unit,
    onOpenBuiltInKeyboard: (KbFieldId) -> Unit,
    onRequestSystemFocus: () -> Unit,
    onRestoreNoFocus: () -> Unit
) {
    val displayRate = state.speedPreviewRate ?: state.currentSpeedRate
    val displayLabel = formatSpeedRateLabel(displayRate)
    val (tierName, tierColor) = speedTierInfo(displayRate)
    val scrollState = rememberScrollState()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isLandscape = maxWidth > maxHeight
        val compact = !isLandscape
        val tight = compact && maxHeight < 580.dp

        val cardSpacing = when {
            tight -> 4.dp
            compact -> 6.dp
            else -> 8.dp
        }
        val heroPadV = if (tight) 7.dp else if (compact) 9.dp else 12.dp
        val cardPadV = if (tight) 6.dp else if (compact) 8.dp else 10.dp
        val btnHeight = if (tight) 30.dp else if (compact) 32.dp else 34.dp
        val presetRow1H = if (tight) 32.dp else if (compact) 35.dp else 40.dp
        val presetRow2H = if (tight) 34.dp else if (compact) 38.dp else 44.dp
        val sliderRowH = if (tight) 28.dp else if (compact) 30.dp else 34.dp
        val inputRowH = if (tight) 32.dp else if (compact) 34.dp else 36.dp
        val checkPadV = if (compact) 2.dp else 4.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (isLandscape) {
                        Modifier
                            .verticalScroll(scrollState)
                            .padding(bottom = 8.dp)
                    } else {
                        Modifier
                    }
                ),
            verticalArrangement = Arrangement.spacedBy(cardSpacing)
        ) {
            // Hero Speedometer Cockpit Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = RdColors.BgCardSelected,
                border = BorderStroke(1.dp, RdColors.TealBorder)
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = if (compact) 10.dp else 12.dp,
                        vertical = heroPadV
                    )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "⚡ TURBO SPEED ENGINE",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = if (compact) 10.5.sp else 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = RdColors.AccentCyan,
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(tierColor.copy(alpha = 0.16f))
                                .border(1.dp, tierColor.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = tierName,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = tierColor
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(if (compact) 2.dp else 4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = displayLabel,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = if (tight) 26.sp else if (compact) 29.sp else 34.sp,
                            fontWeight = FontWeight.Bold,
                            color = tierColor,
                            modifier = Modifier.weight(1f)
                        )
                        OverlayActionButton(
                            text = "↺ Reset 1x",
                            onClick = onReset1x,
                            height = btnHeight,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.AccentAmber,
                            fontSize = 11.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(2.dp))

                    Text(
                        text = state.speedTelemetryText,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = if (compact) 9.5.sp else 10.sp,
                        color = RdColors.TextSecondary,
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(if (compact) 5.dp else 8.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(btnHeight),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        OverlayActionButton(
                            text = "⚡ Tiêm nóng Speed Engine",
                            onClick = onEnableWrap,
                            enabled = !state.isSpeedInjectBusy,
                            modifier = Modifier.weight(1.5f),
                            height = btnHeight,
                            containerColor = RdColors.AccentCyan,
                            contentColor = RdColors.BgDark,
                            borderColor = RdColors.AccentCyan,
                            fontSize = 11.sp
                        )
                        OverlayActionButton(
                            text = "↻",
                            onClick = onRefreshStatus,
                            modifier = Modifier.width(36.dp),
                            height = btnHeight,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.AccentCyan,
                            fontSize = 14.sp
                        )
                        OverlayActionButton(
                            text = "Tắt Hook",
                            onClick = onDisableWrap,
                            enabled = !state.isSpeedInjectBusy,
                            height = btnHeight,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.AccentRed,
                            fontSize = 10.5.sp
                        )
                    }
                }
            }

            // Presets + Slider + Custom input Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = RdColors.BgCard,
                border = BorderStroke(1.dp, RdColors.Border)
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = cardPadV)) {
                    Text(
                        text = "MỨC TỐC ĐỘ NHANH (0.1x → 500x)",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = if (compact) 9.5.sp else 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = RdColors.TextSecondary
                    )
                    Spacer(modifier = Modifier.height(if (compact) 4.dp else 6.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(presetRow1H),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        SpeedPresetButton("0.1x", 0.1, state.currentSpeedRate, RdColors.AccentBlue, Modifier.weight(1f)) {
                            onApplyRate(0.1)
                        }
                        SpeedPresetButton("1x", 1.0, state.currentSpeedRate, RdColors.TextPrimary, Modifier.weight(1f)) {
                            onApplyRate(1.0)
                        }
                        SpeedPresetButton("3x", 3.0, state.currentSpeedRate, RdColors.AccentEmerald, Modifier.weight(1f)) {
                            onApplyRate(3.0)
                        }
                        SpeedPresetButton("5x", 5.0, state.currentSpeedRate, RdColors.AccentEmerald, Modifier.weight(1f)) {
                            onApplyRate(5.0)
                        }
                    }

                    Spacer(modifier = Modifier.height(if (compact) 4.dp else 6.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(presetRow2H),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SpeedPresetButton("10x", 10.0, state.currentSpeedRate, RdColors.AccentCyan, Modifier.weight(1f)) {
                            onApplyRate(10.0)
                        }
                        SpeedPresetButton("50x", 50.0, state.currentSpeedRate, RdColors.AccentAmber, Modifier.weight(1f)) {
                            onApplyRate(50.0)
                        }
                        SpeedPresetButton("⚡ 500x", 500.0, state.currentSpeedRate, RdColors.AccentRed, Modifier.weight(1.25f)) {
                            onApplyRate(500.0)
                        }
                    }

                    Spacer(modifier = Modifier.height(if (compact) 4.dp else 8.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(sliderRowH),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OverlayActionButton(
                            text = "−",
                            onClick = { onStepPreset(-1) },
                            modifier = Modifier.width(34.dp),
                            height = if (compact) 26.dp else 30.dp,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.AccentCyan,
                            fontSize = 15.sp
                        )
                        Slider(
                            value = speedRateToSliderPos(displayRate),
                            onValueChange = { pos -> onSpeedPreviewChange(sliderPosToSpeedRate(pos)) },
                            onValueChangeFinished = {
                                val target = state.speedPreviewRate ?: state.currentSpeedRate
                                onSpeedPreviewChange(null)
                                onApplyRate(target)
                            },
                            valueRange = 0f..1f,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp),
                            colors = SliderDefaults.colors(
                                thumbColor = RdColors.CyanBright,
                                activeTrackColor = RdColors.AccentCyan,
                                inactiveTrackColor = RdColors.BorderInput
                            )
                        )
                        OverlayActionButton(
                            text = "+",
                            onClick = { onStepPreset(+1) },
                            modifier = Modifier.width(34.dp),
                            height = if (compact) 26.dp else 30.dp,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.AccentCyan,
                            fontSize = 15.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(if (compact) 4.dp else 6.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(inputRowH),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OverlayTextField(
                            fieldId = KbFieldId.SPEED_CUSTOM,
                            value = state.speedCustomInput,
                            onValueChange = onSpeedCustomChange,
                            placeholder = "Tốc độ tùy chỉnh (0.1 - 500)",
                            useBuiltInKeyboard = state.useBuiltInKeyboard,
                            isActiveBuiltInField = state.kbVisible && state.activeKbField == KbFieldId.SPEED_CUSTOM,
                            kbCursor = state.kbCursor,
                            onOpenBuiltInKeyboard = onOpenBuiltInKeyboard,
                            onRequestSystemFocus = onRequestSystemFocus,
                            onSystemImeDone = onRestoreNoFocus,
                            modifier = Modifier.weight(1f),
                            height = inputRowH,
                            fontSize = 12.sp,
                            fontFamily = JetBrainsMonoFontFamily,
                            keyboardType = KeyboardType.Decimal
                        )
                        OverlayActionButton(
                            text = "Áp dụng",
                            onClick = onApplyCustomSpeed,
                            height = inputRowH,
                            containerColor = RdColors.TealActive,
                            contentColor = RdColors.AccentCyan,
                            borderColor = RdColors.TealBorder,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }

            // Card 2: Hold-to-Turbo Quick Speed Button
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = RdColors.BgCard,
                border = BorderStroke(1.dp, RdColors.Border)
            ) {
                val burstStr = formatSpeedRateLabel(state.speedBurstRate)
                val chipH = if (compact) 28.dp else 32.dp
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = cardPadV)) {
                    Text(
                        text = "⚡ GIỮ ĐỂ BẬT NHANH SPEED (BUÔNG TAY TỰ VỀ 1X)",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = if (compact) 9.5.sp else 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = RdColors.AccentAmber,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(if (compact) 4.dp else 6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(chipH),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "Tốc độ khi giữ:",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = RdColors.TextSecondary
                        )
                        BurstRateChip("50x", 50.0, state.speedBurstRate, RdColors.AccentAmber, Modifier.weight(1f), chipH) {
                            onSelectBurstRate(50.0)
                        }
                        BurstRateChip("100x", 100.0, state.speedBurstRate, RdColors.AccentCyan, Modifier.weight(1f), chipH) {
                            onSelectBurstRate(100.0)
                        }
                        BurstRateChip("500x", 500.0, state.speedBurstRate, RdColors.AccentRed, Modifier.weight(1f), chipH) {
                            onSelectBurstRate(500.0)
                        }
                    }
                    if (!compact) {
                        Spacer(modifier = Modifier.height(5.dp))
                        Text(
                            text = "Nhấn giữ nút ⚡ cạnh nút nổi để chạy $burstStr, buông tay lập tức về 1x",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = RdColors.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.height(if (compact) 2.dp else 4.dp))
                    OverlayCheckRow(
                        checked = state.speedHoldTurbo,
                        onCheckedChange = onToggleHoldTurbo,
                        label = "Hiện nút ⚡ cạnh nút nổi (giữ $burstStr, buông về 1x)",
                        checkColor = RdColors.AccentRed,
                        fontSize = if (compact) 10.sp else 10.5.sp,
                        verticalPadding = checkPadV
                    )
                }
            }

            // Card 3: Options & Zero-Restart TimeScale RAM Binding
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = RdColors.BgCard,
                border = BorderStroke(1.dp, RdColors.Border)
            ) {
                val bindRowH = if (compact) 30.dp else 34.dp
                val pickBtnH = if (compact) 28.dp else 32.dp
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = cardPadV)) {
                    OverlayCheckRow(
                        checked = state.speedHookSleep,
                        onCheckedChange = onToggleHookSleep,
                        label = "Đồng bộ Sleep/Delay (tăng tốc cả vòng lặp chờ)",
                        checkColor = RdColors.AccentCyan,
                        fontSize = if (compact) 10.5.sp else 11.sp,
                        verticalPadding = checkPadV
                    )
                    OverlayCheckRow(
                        checked = state.speedMiniHud,
                        onCheckedChange = onToggleMiniHud,
                        label = "Hiện thanh Mini Speed HUD cạnh nút nổi (chỉnh nhanh trong game)",
                        checkColor = RdColors.AccentEmerald,
                        fontSize = if (compact) 10.5.sp else 11.sp,
                        verticalPadding = checkPadV
                    )
                    HorizontalDivider(
                        color = RdColors.Border,
                        modifier = Modifier.padding(vertical = if (compact) 4.dp else 6.dp)
                    )
                    Text(
                        text = "GẮN Ô NHỚ TIMESCALE (KHÔNG CẦN RESTART GAME)",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = RdColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(if (compact) 4.dp else 5.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(bindRowH),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        OverlayTextField(
                            fieldId = KbFieldId.SPEED_BIND_ADDR,
                            value = state.speedBindAddrInput,
                            onValueChange = onSpeedBindAddrChange,
                            placeholder = "Địa chỉ hex (vd 0x7a123400)",
                            useBuiltInKeyboard = state.useBuiltInKeyboard,
                            isActiveBuiltInField = state.kbVisible && state.activeKbField == KbFieldId.SPEED_BIND_ADDR,
                            kbCursor = state.kbCursor,
                            onOpenBuiltInKeyboard = onOpenBuiltInKeyboard,
                            onRequestSystemFocus = onRequestSystemFocus,
                            onSystemImeDone = onRestoreNoFocus,
                            modifier = Modifier.weight(1f),
                            height = bindRowH,
                            fontSize = 11.sp,
                            textColor = RdColors.TextMono,
                            fontFamily = JetBrainsMonoFontFamily
                        )
                        OverlayActionButton(
                            text = "Gắn f32",
                            onClick = onBindAddr,
                            height = bindRowH,
                            containerColor = RdColors.TealActive,
                            contentColor = RdColors.AccentCyan,
                            borderColor = RdColors.TealBorder,
                            fontSize = 10.5.sp
                        )
                        OverlayActionButton(
                            text = "Gỡ",
                            onClick = onUnbindAddr,
                            height = bindRowH,
                            containerColor = RdColors.BgInput,
                            contentColor = RdColors.TextSecondary,
                            fontSize = 10.5.sp
                        )
                    }
                    Spacer(modifier = Modifier.height(if (compact) 4.dp else 5.dp))
                    OverlayActionButton(
                        text = "Lấy địa chỉ đầu tiên từ tab Editor làm TimeScale",
                        onClick = onBindFromEditor,
                        modifier = Modifier.fillMaxWidth(),
                        height = pickBtnH,
                        containerColor = RdColors.BgInput,
                        contentColor = RdColors.AccentEmerald,
                        fontSize = 10.5.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeedPresetButton(
    label: String,
    presetVal: Double,
    currentRate: Double,
    idleColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val isActive = abs(currentRate - presetVal) / max(presetVal, 0.1) < 0.02
    val isHyper = presetVal >= 100.0
    val containerColor = when {
        isActive && isHyper -> RdColors.AccentRed
        isActive -> RdColors.AccentCyan
        else -> RdColors.BgInput
    }
    val contentColor = when {
        isActive && isHyper -> Color.White
        isActive -> RdColors.BgDark
        else -> idleColor
    }
    val borderColor = when {
        isActive && isHyper -> RdColors.AccentAmber
        isActive -> RdColors.AccentCyan
        else -> RdColors.BorderInput
    }
    OverlayActionButton(
        text = label,
        onClick = onClick,
        modifier = modifier.fillMaxHeight(),
        height = 44.dp,
        containerColor = containerColor,
        contentColor = contentColor,
        borderColor = borderColor,
        fontSize = if (presetVal >= 10.0) 13.5.sp else 12.5.sp,
        fontFamily = JetBrainsMonoFontFamily
    )
}

@Composable
private fun BurstRateChip(
    label: String,
    rateVal: Double,
    currentBurst: Double,
    idleColor: Color,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 32.dp,
    onClick: () -> Unit
) {
    val active = abs(currentBurst - rateVal) < 1.0
    val container = when {
        active && rateVal >= 500.0 -> RdColors.AccentRed
        active -> RdColors.TealActive
        else -> RdColors.BgInput
    }
    val content = when {
        active && rateVal >= 500.0 -> Color.White
        active -> RdColors.AccentCyan
        else -> idleColor
    }
    val border = when {
        active && rateVal >= 500.0 -> RdColors.AccentAmber
        active -> RdColors.TealBorder
        else -> RdColors.BorderInput
    }
    OverlayActionButton(
        text = label,
        onClick = onClick,
        modifier = modifier,
        height = height,
        containerColor = container,
        contentColor = content,
        borderColor = border,
        fontSize = 10.5.sp,
        fontFamily = JetBrainsMonoFontFamily
    )
}

// =========================================================================
// TAB 4: SETTINGS & REGIONS
// =========================================================================

@Composable
fun SettingsTab(
    state: OverlayUiState,
    onToggleSubView: () -> Unit,
    onToggleAllRegions: () -> Unit,
    onToggleRegion: (Int, Boolean) -> Unit,
    onCustomRegionFilterChange: (String) -> Unit,
    onPackageChange: (String) -> Unit,
    onPidChange: (String) -> Unit,
    onTokenChange: (String) -> Unit,
    onAutoPid: () -> Unit,
    onPing: () -> Unit,
    onStartEngine: () -> Unit,
    onStopEngine: () -> Unit,
    onAntiDetectChange: (Boolean) -> Unit,
    onLiveRefreshChange: (Boolean) -> Unit,
    onBubbleSizeChange: (Int) -> Unit,
    onKeyboardModeChange: (Boolean) -> Unit,
    onCloseService: () -> Unit,
    onOpenBuiltInKeyboard: (KbFieldId) -> Unit,
    onRequestSystemFocus: () -> Unit,
    onRestoreNoFocus: () -> Unit
) {
    val mask = state.selectedRegionMask and 0x1FF
    val selectedCount = ALL_MEMORY_REGIONS.count { (mask and it.mask) != 0 }
    val selectedTotalBytes = ALL_MEMORY_REGIONS
        .filter { (mask and it.mask) != 0 }
        .sumOf { state.regionSizes[it.key] ?: 0L }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (state.showingScanEngineSettings) "Scan Engine" else "Memory Regions",
                color = RdColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold
            )

            if (!state.showingScanEngineSettings) {
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(RdColors.EmeraldBg)
                        .border(1.dp, RdColors.AccentEmerald.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "✓ %d • %.2f MB",
                            selectedCount,
                            selectedTotalBytes / (1024.0 * 1024.0)
                        ),
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = RdColors.AccentEmerald
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (!state.showingScanEngineSettings) {
                Text(
                    text = "ALL",
                    color = RdColors.AccentCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onToggleAllRegions)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }

            Spacer(modifier = Modifier.width(4.dp))

            Surface(
                onClick = onToggleSubView,
                modifier = Modifier.height(28.dp),
                shape = RoundedCornerShape(8.dp),
                color = RdColors.BgCard,
                border = BorderStroke(1.dp, RdColors.Border)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = "Scan Engine",
                        tint = RdColors.AccentCyan,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (state.showingScanEngineSettings) "Regions" else "Scan Engine",
                        color = RdColors.TextPrimary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (!state.showingScanEngineSettings) {
            // Sub-view A: Memory Regions List
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                ALL_MEMORY_REGIONS.forEach { region ->
                    val checked = (mask and region.mask) != 0
                    val szBytes = state.regionSizes[region.key] ?: 0L
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .clickable { onToggleRegion(region.mask, !checked) },
                        shape = RoundedCornerShape(9.dp),
                        color = if (checked) RdColors.BgCardSelected else RdColors.BgCard,
                        border = BorderStroke(1.dp, if (checked) RdColors.TealBorder else RdColors.Border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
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
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = region.label,
                                color = if (checked) RdColors.AccentCyan else RdColors.TextPrimary,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = String.format(Locale.US, "%.2f MB ⌄", szBytes / (1024.0 * 1024.0)),
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.5.sp,
                                color = RdColors.TextSecondary
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))

                OverlayTextField(
                    fieldId = KbFieldId.CUSTOM_REGION_FILTER,
                    value = state.customRegionFilter,
                    onValueChange = onCustomRegionFilterChange,
                    placeholder = "Custom Filter (vd: libil2cpp.so)",
                    useBuiltInKeyboard = state.useBuiltInKeyboard,
                    isActiveBuiltInField = state.kbVisible && state.activeKbField == KbFieldId.CUSTOM_REGION_FILTER,
                    kbCursor = state.kbCursor,
                    onOpenBuiltInKeyboard = onOpenBuiltInKeyboard,
                    onRequestSystemFocus = onRequestSystemFocus,
                    onSystemImeDone = onRestoreNoFocus,
                    modifier = Modifier.fillMaxWidth(),
                    height = 38.dp,
                    fontSize = 11.5.sp,
                    containerColor = RdColors.BgCard
                )
            }
        } else {
            // Sub-view B: Scan Engine & Overlay Settings
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "Package Name (tự động lấy PID)",
                    color = RdColors.TextSecondary,
                    fontSize = 11.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OverlayTextField(
                        fieldId = KbFieldId.OVERLAY_PACKAGE,
                        value = state.overlayPackage,
                        onValueChange = onPackageChange,
                        placeholder = "com.example.game",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isActiveBuiltInField = state.kbVisible && state.activeKbField == KbFieldId.OVERLAY_PACKAGE,
                        kbCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = onOpenBuiltInKeyboard,
                        onRequestSystemFocus = onRequestSystemFocus,
                        onSystemImeDone = onRestoreNoFocus,
                        modifier = Modifier.weight(1f),
                        height = 38.dp,
                        fontSize = 11.5.sp,
                        textColor = RdColors.TextMono,
                        fontFamily = JetBrainsMonoFontFamily
                    )
                    OverlayActionButton(
                        text = "Lấy PID",
                        onClick = onAutoPid,
                        height = 38.dp,
                        containerColor = RdColors.AccentCyan,
                        contentColor = RdColors.BgDark,
                        borderColor = RdColors.AccentCyan,
                        fontSize = 11.sp
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OverlayTextField(
                        fieldId = KbFieldId.OVERLAY_PID,
                        value = state.overlayPid,
                        onValueChange = onPidChange,
                        placeholder = "PID",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isActiveBuiltInField = state.kbVisible && state.activeKbField == KbFieldId.OVERLAY_PID,
                        kbCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = onOpenBuiltInKeyboard,
                        onRequestSystemFocus = onRequestSystemFocus,
                        onSystemImeDone = onRestoreNoFocus,
                        modifier = Modifier.weight(0.8f),
                        height = 36.dp,
                        fontSize = 11.5.sp,
                        keyboardType = KeyboardType.Number
                    )
                    OverlayTextField(
                        fieldId = KbFieldId.OVERLAY_TOKEN,
                        value = state.overlayToken,
                        onValueChange = onTokenChange,
                        placeholder = "Token",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isActiveBuiltInField = state.kbVisible && state.activeKbField == KbFieldId.OVERLAY_TOKEN,
                        kbCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = onOpenBuiltInKeyboard,
                        onRequestSystemFocus = onRequestSystemFocus,
                        onSystemImeDone = onRestoreNoFocus,
                        modifier = Modifier.weight(1.5f),
                        height = 36.dp,
                        fontSize = 10.5.sp,
                        textColor = RdColors.TextMono,
                        fontFamily = JetBrainsMonoFontFamily
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OverlayActionButton(
                        text = "Ping",
                        onClick = onPing,
                        modifier = Modifier.weight(1f),
                        height = 34.dp,
                        containerColor = RdColors.BgInput,
                        contentColor = RdColors.TextPrimary
                    )
                    OverlayActionButton(
                        text = "Start Engine",
                        onClick = onStartEngine,
                        modifier = Modifier.weight(1.1f),
                        height = 34.dp,
                        containerColor = RdColors.AccentCyan,
                        contentColor = RdColors.BgDark,
                        borderColor = RdColors.AccentCyan
                    )
                    OverlayActionButton(
                        text = "Stop",
                        onClick = onStopEngine,
                        modifier = Modifier.weight(1f),
                        height = 34.dp,
                        containerColor = RdColors.BgInput,
                        contentColor = RdColors.AccentRed
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                OverlayCheckRow(
                    checked = state.antiDetectMenu,
                    onCheckedChange = onAntiDetectChange,
                    label = "Chống phát hiện menu (ẩn Accessibility, cho phép chụp màn hình)",
                    labelColor = RdColors.AccentEmerald,
                    checkColor = RdColors.AccentCyan
                )
                OverlayCheckRow(
                    checked = state.liveAutoRefresh,
                    onCheckedChange = onLiveRefreshChange,
                    label = "Tự động làm mới giá trị trực tiếp (~500ms)",
                    labelColor = RdColors.AccentCyan,
                    checkColor = RdColors.AccentCyan
                )

                Spacer(modifier = Modifier.height(6.dp))

                val clampedSize = state.bubbleSizeDp.coerceIn(44, 112)
                Text(
                    text = "Kích thước nút nổi: $clampedSize dp",
                    color = RdColors.TextSecondary,
                    fontSize = 11.sp
                )
                Slider(
                    value = clampedSize.toFloat(),
                    onValueChange = { onBubbleSizeChange(it.roundToInt().coerceIn(44, 112)) },
                    valueRange = 44f..112f,
                    modifier = Modifier.fillMaxWidth(),
                    colors = SliderDefaults.colors(
                        thumbColor = RdColors.AccentCyan,
                        activeTrackColor = RdColors.AccentCyan,
                        inactiveTrackColor = RdColors.BorderInput
                    )
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = "Kiểu bàn phím trong menu nổi",
                    color = RdColors.AccentCyan,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )

                OverlayRadioRow(
                    selected = state.useBuiltInKeyboard,
                    onClick = { onKeyboardModeChange(true) },
                    label = "Bàn phím tích hợp trong menu (chặn bàn phím điện thoại)"
                )
                OverlayRadioRow(
                    selected = !state.useBuiltInKeyboard,
                    onClick = { onKeyboardModeChange(false) },
                    label = "Bàn phím điện thoại (IME hệ thống)"
                )

                Spacer(modifier = Modifier.height(10.dp))

                OverlayActionButton(
                    text = "Tắt hoàn toàn Service Nút Nổi",
                    onClick = onCloseService,
                    modifier = Modifier.fillMaxWidth(),
                    height = 36.dp,
                    containerColor = RdColors.BgInput,
                    contentColor = RdColors.AccentRed,
                    fontSize = 11.5.sp
                )
            }
        }
    }
}

@Composable
private fun OverlayCheckRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    labelColor: Color = RdColors.TextPrimary,
    checkColor: Color = RdColors.AccentCyan,
    fontSize: androidx.compose.ui.unit.TextUnit = 11.sp,
    verticalPadding: androidx.compose.ui.unit.Dp = 4.dp
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            modifier = Modifier.size(22.dp),
            colors = CheckboxDefaults.colors(
                checkedColor = checkColor,
                uncheckedColor = RdColors.TextSecondary,
                checkmarkColor = RdColors.BgDark
            )
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            color = labelColor,
            fontSize = fontSize,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun OverlayRadioRow(
    selected: Boolean,
    onClick: () -> Unit,
    label: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            modifier = Modifier.size(22.dp),
            colors = RadioButtonDefaults.colors(
                selectedColor = RdColors.AccentCyan,
                unselectedColor = RdColors.TextSecondary
            )
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            color = if (selected) RdColors.AccentCyan else RdColors.TextSecondary,
            fontSize = 11.sp,
            modifier = Modifier.weight(1f)
        )
    }
}
