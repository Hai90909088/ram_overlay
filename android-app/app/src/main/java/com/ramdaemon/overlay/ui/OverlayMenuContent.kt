package com.ramdaemon.overlay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.MemEntry
import com.ramdaemon.overlay.R
import com.ramdaemon.overlay.UserAppListAdapter
import java.util.Locale

@Composable
fun OverlayMenuContent(
    state: OverlayUiState,
    callbacks: OverlayMenuCallbacks
) {
    var showOperatorPicker by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RdColors.BgMenuTranslucent)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp)
        ) {
            // 1. Top Status Bar: [● PID: xxxx] [⚡ 1x] ... [✕]
            MenuHeaderBar(state = state, callbacks = callbacks)

            // 2. 5 Navigation Tabs (Apps | Scan | Editor | Speed | More)
            MenuTabBar(
                currentTabIndex = state.currentTabIndex,
                onSelectTab = callbacks::onSelectTab
            )

            // 3. Main Tab Body
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                when (state.currentTabIndex) {
                    0 -> ProcessesTabContent(state = state, callbacks = callbacks)
                    1 -> MemoryTabContent(
                        state = state,
                        callbacks = callbacks,
                        onOpenOperatorPicker = { showOperatorPicker = true }
                    )
                    2 -> EditorTabContent(state = state, callbacks = callbacks)
                    3 -> SpeedTabContent(state = state, callbacks = callbacks)
                    4 -> SettingsTabContent(state = state, callbacks = callbacks)
                }
            }
        }

        // Inline Operator Picker Sheet (avoids Popup/BadTokenException inside Service overlay)
        if (showOperatorPicker) {
            OperatorPickerOverlay(
                currentOp = state.currentScanOp,
                onSelect = { op ->
                    showOperatorPicker = false
                    callbacks.onSelectScanOp(op)
                },
                onDismiss = { showOperatorPicker = false }
            )
        }

        // Modal Action Sheet (Single Edit / Batch Edit / Data Types)
        OverlayActionSheet(state = state, callbacks = callbacks)

        // Docked Built-in Keyboard Overlay
        OverlayBuiltInKeyboard(
            state = state,
            callbacks = callbacks,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

@Composable
private fun MenuHeaderBar(
    state: OverlayUiState,
    callbacks: OverlayMenuCallbacks
) {
    val headerInteraction = remember { MutableInteractionSource() }
    val pidPillShape = RoundedCornerShape(999.dp)
    val speedPillShape = RoundedCornerShape(8.dp)
    val (_, tierColor) = speedTierNameAndColor(state.currentSpeedRate)
    val speedText = "⚡ ${formatSpeedRateLabel(state.currentSpeedRate)}"
    val dotColor = when (state.isConnected) {
        false -> RdColors.AccentAmber
        else -> RdColors.AccentEmerald
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clickable(interactionSource = headerInteraction, indication = null) {
                callbacks.onHeaderClick()
            }
            .padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .height(26.dp)
                .clip(pidPillShape)
                .background(RdColors.PillPidBg, pidPillShape)
                .border(1.dp, RdColors.PillPidBorder, pidPillShape)
                .clickable { callbacks.onSelectTab(0) }
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(dotColor, CircleShape)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = state.headerPidText,
                color = RdColors.AccentCyan,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        Row(
            modifier = Modifier
                .height(26.dp)
                .clip(speedPillShape)
                .background(RdColors.TealActive, speedPillShape)
                .border(1.dp, RdColors.TealBorder, speedPillShape)
                .clickable { callbacks.onSelectTab(3) }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = speedText,
                color = tierColor,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        Box(
            modifier = Modifier
                .padding(start = 6.dp)
                .size(28.dp)
                .clickable { callbacks.onMinimize() },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "✕",
                color = RdColors.TextPrimary,
                fontSize = 15.sp
            )
        }
    }
}

private data class NavTabSpec(
    val index: Int,
    val label: String,
    val iconRes: Int
)

private val NAV_TABS = listOf(
    NavTabSpec(0, "Apps", R.drawable.ic_tab_processes),
    NavTabSpec(1, "Scan", R.drawable.ic_tab_memory),
    NavTabSpec(2, "Editor", R.drawable.ic_tab_editor),
    NavTabSpec(3, "Speed", R.drawable.ic_tab_speed),
    NavTabSpec(4, "More", R.drawable.ic_tab_settings)
)

@Composable
private fun MenuTabBar(
    currentTabIndex: Int,
    onSelectTab: (Int) -> Unit
) {
    val tabShape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 8.dp)
            .height(34.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (tab in NAV_TABS) {
            val active = tab.index == currentTabIndex
            val tint = if (active) RdColors.AccentCyan else RdColors.TextSecondary
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(tabShape)
                    .background(if (active) RdColors.BgCardSelected else RdColors.BgCard, tabShape)
                    .border(
                        width = if (active) 1.2.dp else 1.dp,
                        color = if (active) RdColors.BorderSelected else RdColors.Border,
                        shape = tabShape
                    )
                    .clickable { onSelectTab(tab.index) }
                    .padding(horizontal = 3.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    painter = painterResource(id = tab.iconRes),
                    contentDescription = tab.label,
                    colorFilter = ColorFilter.tint(tint),
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = tab.label,
                    color = tint,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ProcessesTabContent(
    state: OverlayUiState,
    callbacks: OverlayMenuCallbacks
) {
    val selectedShape = RoundedCornerShape(12.dp)
    val glassShape = RoundedCornerShape(12.dp)
    val tealShape = RoundedCornerShape(8.dp)

    val allApps = state.allProcesses
    val allCount = allApps.size
    val userCount = remember(allApps) { allApps.count { !it.isSystemApp } }
    val filteredApps = remember(allApps, state.processFilterMode, state.processSearch) {
        val base = when (state.processFilterMode) {
            UserAppListAdapter.FilterMode.ALL -> allApps
            UserAppListAdapter.FilterMode.USER -> allApps.filter { !it.isSystemApp }
        }
        val q = state.processSearch.trim().lowercase(Locale.US)
        if (q.isEmpty()) {
            base
        } else {
            base.filter {
                it.appName.lowercase(Locale.US).contains(q) ||
                    it.packageName.lowercase(Locale.US).contains(q) ||
                    it.processName.lowercase(Locale.US).contains(q) ||
                    it.pid.toString().contains(q)
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Attached Target Banner
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(selectedShape)
                .background(RdColors.BgCardSelected, selectedShape)
                .border(1.5.dp, RdColors.BorderSelected, selectedShape)
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(tealShape)
                    .background(RdColors.TealActive, tealShape)
                    .border(1.dp, RdColors.TealBorder, tealShape),
                contentAlignment = Alignment.Center
            ) {
                RdCheckMark(
                    color = RdColors.AccentCyan,
                    strokeWidth = 2.2.dp,
                    modifier = Modifier.size(16.dp)
                )
            }

            if (state.attachedIcon != null) {
                Spacer(modifier = Modifier.width(8.dp))
                DrawableImage(
                    drawable = state.attachedIcon,
                    contentDescription = "App icon",
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = state.attachedTitle,
                color = RdColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 170.dp)
            )

            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(RdColors.BadgeEmeraldBg)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = state.attachedPidBadge,
                    color = RdColors.AccentEmerald,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clickable { callbacks.onDetachTarget() },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "✕",
                    color = RdColors.TextSecondary,
                    fontSize = 13.sp
                )
            }
        }

        // Search Processes Box
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(glassShape)
                .background(RdColors.BgCard, glassShape)
                .border(1.dp, RdColors.Border, glassShape)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_search_cyan),
                contentDescription = "Search",
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            RdInputBox(
                value = state.processSearch,
                onValueChange = { state.processSearch = it },
                placeholder = "Search processes",
                useBuiltInKeyboard = state.useBuiltInKeyboard,
                isBuiltInActive = state.kbVisible && state.activeKbField == KbFieldId.PROCESS_SEARCH,
                builtInCursor = state.kbCursor,
                onOpenBuiltInKeyboard = { callbacks.onOpenBuiltInKeyboard(KbFieldId.PROCESS_SEARCH) },
                onSystemFocusRequest = callbacks::onRequestSystemKeyboardFocus,
                onSystemDone = callbacks::onRestoreNoFocus,
                showBackground = false,
                horizontalPadding = 0.dp,
                fontSize = 12.5.sp,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clickable { callbacks.onRefreshProcesses() }
                    .padding(3.dp),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_refresh_cyan),
                    contentDescription = "Refresh",
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Filter Pills: ALL | USER
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val allActive = state.processFilterMode == UserAppListAdapter.FilterMode.ALL
            val userActive = state.processFilterMode == UserAppListAdapter.FilterMode.USER

            RdActionButton(
                text = "ALL ($allCount)",
                onClick = { callbacks.onSelectProcessFilter(UserAppListAdapter.FilterMode.ALL) },
                backgroundColor = if (allActive) RdColors.TealActive else RdColors.BgCard,
                borderColor = if (allActive) RdColors.TealBorder else RdColors.Border,
                cornerRadius = if (allActive) 8.dp else 12.dp,
                textColor = if (allActive) RdColors.TextPrimary else RdColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            RdActionButton(
                text = "USER ($userCount)",
                onClick = { callbacks.onSelectProcessFilter(UserAppListAdapter.FilterMode.USER) },
                backgroundColor = if (userActive) RdColors.TealActive else RdColors.BgCard,
                borderColor = if (userActive) RdColors.TealBorder else RdColors.Border,
                cornerRadius = if (userActive) 8.dp else 12.dp,
                textColor = if (userActive) RdColors.TextPrimary else RdColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            itemsIndexed(
                items = filteredApps,
                key = { idx, item -> "${item.pid}:${item.processName}:$idx" }
            ) { _, item ->
                UserAppRowCard(
                    item = item,
                    showKillButton = true,
                    onClick = { callbacks.onAttachProcess(item) },
                    onKillClick = { callbacks.onKillProcess(item) }
                )
            }
        }
    }
}

@Composable
private fun MemoryTabContent(
    state: OverlayUiState,
    callbacks: OverlayMenuCallbacks,
    onOpenOperatorPicker: () -> Unit
) {
    val glassShape = RoundedCornerShape(12.dp)
    val listState = rememberLazyListState()

    LaunchedEffect(listState.isScrollInProgress) {
        callbacks.onResultsScrollStateChanged(listState.isScrollInProgress)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Search Sub-bar: Search 1  +  [Undo] [Reset]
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
                    .clickable { callbacks.onAddSearchSlot() },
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
            RdActionButton(
                text = "Undo",
                onClick = callbacks::onUndoScan,
                textColor = RdColors.TextSecondary,
                fontSize = 10.5.sp,
                horizontalPadding = 8.dp,
                modifier = Modifier.height(24.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            RdActionButton(
                text = "Reset",
                onClick = callbacks::onResetScan,
                textColor = RdColors.AccentRed,
                fontSize = 10.5.sp,
                horizontalPadding = 8.dp,
                modifier = Modifier.height(24.dp)
            )
        }

        // Matches Panel
        Spacer(modifier = Modifier.height(6.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(glassShape)
                .background(RdColors.BgCard, glassShape)
                .border(1.dp, RdColors.Border, glassShape)
        ) {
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
                        color = RdColors.AccentCyan,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    LiveStatusBadge(
                        enabled = state.liveAutoRefresh,
                        onClick = callbacks::onToggleLiveRefresh
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "↻",
                        color = RdColors.TextSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clickable { callbacks.onRefreshResults() }
                            .padding(horizontal = 4.dp)
                    )
                }

                Spacer(modifier = Modifier.height(5.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    key("mem_edit_all") {
                        RdActionButton(
                            text = "Edit All",
                            onClick = callbacks::onMemoryEditAll,
                            textColor = RdColors.AccentAmber,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            horizontalPadding = 4.dp,
                            modifier = Modifier
                                .weight(0.8f)
                                .fillMaxHeight()
                        )
                    }
                    key("mem_copy_same") {
                        RdActionButton(
                            text = "Copy cùng ô nhớ",
                            onClick = callbacks::onMemoryCopySameCell,
                            backgroundColor = RdColors.TealActive,
                            borderColor = RdColors.TealBorder,
                            textColor = RdColors.AccentCyan,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            enabled = !state.copySameCellBusy,
                            horizontalPadding = 4.dp,
                            modifier = Modifier
                                .weight(1.2f)
                                .fillMaxHeight()
                        )
                    }
                    key("mem_copy_all") {
                        RdActionButton(
                            text = "Copy toàn bộ",
                            onClick = callbacks::onMemoryCopyAll,
                            textColor = RdColors.AccentEmerald,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            enabled = !state.copyAllBusy,
                            horizontalPadding = 4.dp,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    }
                }
            }

            HorizontalDivider(color = RdColors.Border, thickness = 1.dp)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(6.dp)
            ) {
                if (state.isWatching) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = state.watchValuesText.ifEmpty { "Đang chờ giá trị..." },
                            color = RdColors.TextMono,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        )
                    }
                    RdActionButton(
                        text = "Dừng theo dõi",
                        onClick = callbacks::onStopWatch,
                        backgroundColor = RdColors.CyanBright,
                        borderColor = null,
                        textColor = RdColors.BgDark,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        horizontalPadding = 12.dp,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .height(32.dp)
                    )
                } else if (state.scanResults.isEmpty()) {
                    Text(
                        text = state.memoryEmptyText,
                        color = RdColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp)
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        itemsIndexed(
                            items = state.scanResults,
                            key = { idx, item -> "${item.addrHex}:${item.typeName}:$idx" }
                        ) { index, entry ->
                            ScanResultRowCard(
                                entry = entry,
                                changed = index in state.changedResultPositions,
                                onClick = { callbacks.onResultClick(entry) }
                            )
                        }
                    }
                }
            }
        }

        // Bottom Search Control Card
        Spacer(modifier = Modifier.height(8.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(glassShape)
                .background(RdColors.BgCard, glassShape)
                .border(1.dp, RdColors.Border, glassShape)
                .padding(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RdInputBox(
                    value = state.scanValue,
                    onValueChange = { state.scanValue = it },
                    placeholder = "Scan Value",
                    useBuiltInKeyboard = state.useBuiltInKeyboard,
                    isBuiltInActive = state.kbVisible && state.activeKbField == KbFieldId.SCAN_VALUE,
                    builtInCursor = state.kbCursor,
                    onOpenBuiltInKeyboard = { callbacks.onOpenBuiltInKeyboard(KbFieldId.SCAN_VALUE) },
                    onSystemFocusRequest = callbacks::onRequestSystemKeyboardFocus,
                    onSystemDone = callbacks::onRestoreNoFocus,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clickable { callbacks.onOperatorInfoClick() }
                        .padding(3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_info_cyan),
                        contentDescription = "Info",
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                RdActionButton(
                    text = "${state.currentScanOp.symbol} ▾",
                    onClick = onOpenOperatorPicker,
                    backgroundColor = RdColors.BgInput,
                    borderColor = RdColors.BorderInput,
                    textColor = RdColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    horizontalPadding = 6.dp,
                    modifier = Modifier
                        .width(64.dp)
                        .fillMaxHeight()
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_bulb_cyan),
                    contentDescription = "Hint",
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
                val btnShape = RoundedCornerShape(8.dp)
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(btnShape)
                        .background(RdColors.BtnSecondaryBg, btnShape)
                        .border(1.dp, RdColors.BtnSecondaryBorder, btnShape)
                        .clickable { callbacks.onOpenDataTypesSheet() }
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
                    Image(
                        painter = painterResource(id = R.drawable.ic_sliders_cyan),
                        contentDescription = "Types",
                        modifier = Modifier.size(14.dp)
                    )
                }

                RdActionButton(
                    text = "Next Scan",
                    onClick = callbacks::onNextScan,
                    textColor = RdColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    horizontalPadding = 2.dp,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )

                RdActionButton(
                    text = "New Search",
                    onClick = callbacks::onNewSearch,
                    backgroundColor = RdColors.CyanBright,
                    borderColor = null,
                    textColor = RdColors.BgDark,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    horizontalPadding = 2.dp,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
    }
}

@Composable
private fun ScanResultRowCard(
    entry: MemEntry,
    changed: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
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
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.addrHex,
                color = RdColors.TextMono,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = entry.typeName.ifBlank { "INT" },
                color = RdColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp
            )
        }
        Text(
            text = entry.valueStr,
            color = if (changed) RdColors.AccentAmber else RdColors.AccentEmerald,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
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

@Composable
private fun EditorTabContent(
    state: OverlayUiState,
    callbacks: OverlayMenuCallbacks
) {
    val listState = rememberLazyListState()

    LaunchedEffect(listState.isScrollInProgress) {
        callbacks.onEditorScrollStateChanged(listState.isScrollInProgress)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 4 Top Action Buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            RdActionButton(
                text = "Delete All",
                onClick = callbacks::onEditorDeleteAll,
                backgroundColor = RdColors.BgCard,
                borderColor = RdColors.Border,
                cornerRadius = 12.dp,
                textColor = RdColors.TextPrimary,
                fontSize = 10.sp,
                enabled = state.editorDeleteAllEnabled,
                horizontalPadding = 2.dp,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            RdActionButton(
                text = "Edit All",
                onClick = callbacks::onEditorEditAll,
                backgroundColor = RdColors.BgCard,
                borderColor = RdColors.Border,
                cornerRadius = 12.dp,
                textColor = RdColors.TextPrimary,
                fontSize = 10.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            RdActionButton(
                text = "Freeze All",
                onClick = callbacks::onEditorFreezeAll,
                backgroundColor = RdColors.BgCard,
                borderColor = RdColors.Border,
                cornerRadius = 12.dp,
                textColor = RdColors.TextPrimary,
                fontSize = 10.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            RdActionButton(
                text = "Unfreeze",
                onClick = callbacks::onEditorUnfreezeAll,
                backgroundColor = RdColors.BgCard,
                borderColor = RdColors.Border,
                cornerRadius = 12.dp,
                textColor = RdColors.TextPrimary,
                fontSize = 10.sp,
                horizontalPadding = 2.dp,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }

        // Live Auto-Refresh Strip
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = state.editorCountText,
                color = RdColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1f)
            )
            LiveStatusBadge(
                enabled = state.liveAutoRefresh,
                onClick = callbacks::onToggleLiveRefresh
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "↻",
                color = RdColors.TextSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { callbacks.onRefreshEditor() }
                    .padding(horizontal = 4.dp)
            )
        }

        // 5-Column Table Header
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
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

        HorizontalDivider(color = RdColors.Border, thickness = 1.dp)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .weight(1f)
        ) {
            if (state.editorEntries.isEmpty()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_info_cyan),
                        contentDescription = "Empty",
                        colorFilter = ColorFilter.tint(RdColors.TextSecondary),
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "No addresses saved yet.",
                        color = RdColors.TextSecondary,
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
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    itemsIndexed(
                        items = state.editorEntries,
                        key = { idx, item -> "${item.addrHex}:${item.typeName}:$idx" }
                    ) { index, entry ->
                        FreezeEntryRowCard(
                            entry = entry,
                            changed = index in state.changedEditorPositions,
                            onItemClick = { callbacks.onEditorItemClick(entry) },
                            onFreezeToggle = { checked -> callbacks.onEditorFreezeToggle(entry, checked) },
                            onDeleteClick = { callbacks.onEditorDeleteEntry(entry) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FreezeEntryRowCard(
    entry: MemEntry,
    changed: Boolean,
    onItemClick: () -> Unit,
    onFreezeToggle: (Boolean) -> Unit,
    onDeleteClick: () -> Unit
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(RdColors.BgCard, shape)
            .border(1.dp, RdColors.Border, shape)
            .clickable(onClick = onItemClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = entry.addrHex,
            color = RdColors.TextMono,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.35f)
        )
        Text(
            text = entry.typeName.ifBlank { "i32" },
            color = RdColors.TextSecondary,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(0.55f)
        )
        Text(
            text = entry.valueStr,
            color = if (changed) RdColors.AccentAmber else RdColors.AccentEmerald,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.75f)
        )
        Box(
            modifier = Modifier
                .weight(0.5f)
                .clickable { onFreezeToggle(false) }
                .padding(vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            RdCheckSquare(checked = true)
        }
        RdActionButton(
            text = "✕",
            onClick = onDeleteClick,
            textColor = RdColors.AccentRed,
            fontSize = 11.sp,
            horizontalPadding = 0.dp,
            modifier = Modifier
                .weight(0.55f)
                .height(26.dp)
        )
    }
}

@Composable
private fun LiveStatusBadge(
    enabled: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(if (enabled) 999.dp else 8.dp)
    Box(
        modifier = Modifier
            .height(22.dp)
            .clip(shape)
            .background(if (enabled) RdColors.BadgeEmeraldBg else RdColors.BtnSecondaryBg, shape)
            .then(
                if (!enabled) Modifier.border(1.dp, RdColors.BtnSecondaryBorder, shape)
                else Modifier
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = if (enabled) "● LIVE" else "LIVE OFF",
            color = if (enabled) RdColors.AccentEmerald else RdColors.TextSecondary,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun OperatorPickerOverlay(
    currentOp: ScanOp,
    onSelect: (ScanOp) -> Unit,
    onDismiss: () -> Unit
) {
    val scrimInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }
    val cardShape = RoundedCornerShape(12.dp)
    val rowShape = RoundedCornerShape(8.dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RdColors.SheetScrim)
            .clickable(interactionSource = scrimInteraction, indication = null) { onDismiss() }
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(RdColors.BgPanel, cardShape)
                .border(1.dp, RdColors.BorderSelected, cardShape)
                .clickable(interactionSource = cardInteraction, indication = null) { }
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Chọn toán tử so sánh",
                color = RdColors.AccentCyan,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            for (op in ScanOp.values()) {
                val active = op == currentOp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(rowShape)
                        .background(if (active) RdColors.BgCardSelected else RdColors.BgCard, rowShape)
                        .border(
                            1.dp,
                            if (active) RdColors.BorderSelected else RdColors.Border,
                            rowShape
                        )
                        .clickable { onSelect(op) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = op.symbol,
                        color = RdColors.AccentCyan,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(28.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = op.name.lowercase(Locale.US),
                            color = if (active) RdColors.AccentCyan else RdColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = op.hint,
                            color = RdColors.TextSecondary,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
