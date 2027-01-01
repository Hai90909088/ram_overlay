package com.ramdaemon.overlay.ui.overlay

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.ActiveSheet
import com.ramdaemon.overlay.KbFieldId
import com.ramdaemon.overlay.KbMode
import com.ramdaemon.overlay.MemEntry
import com.ramdaemon.overlay.ScanOp
import com.ramdaemon.overlay.UserAppItem
import com.ramdaemon.overlay.formatSpeedRateLabel
import com.ramdaemon.overlay.ui.theme.JetBrainsMonoFontFamily
import com.ramdaemon.overlay.ui.theme.RdColors
import com.ramdaemon.overlay.ui.theme.speedTierInfo

interface OverlayMenuCallbacks {
    fun onMinimize()
    fun onSelectTab(index: Int)
    fun onRestoreNoFocus()
    fun onRequestSystemFocus()
    fun onOpenBuiltInKeyboard(fieldId: KbFieldId)
    fun onKbMoveCursor(delta: Int)
    fun onKbSelectMode(mode: KbMode)
    fun onKbKeyAction(action: String)
    fun onKbHide()

    // Processes tab
    fun onSelectApp(item: UserAppItem)
    fun onKillApp(item: UserAppItem)
    fun onDetachTarget()
    fun onProcessSearchChange(query: String)
    fun onRefreshProcesses()
    fun onFilterModeChange(mode: ProcessFilterMode)

    // Memory tab
    fun onResetScan()
    fun onUndoScan()
    fun onToggleLiveRefresh()
    fun onRefreshResults()
    fun onOpenBatchEditFromMemory()
    fun onCopySameCell()
    fun onCopyAllToEditor()
    fun onEntryClick(entry: MemEntry)
    fun onStopWatch()
    fun onResultsScrollChanged(scrolling: Boolean)
    fun onScanValueChange(value: String)
    fun onShowOperatorHint()
    fun onOpenOperatorPicker()
    fun onSelectScanOp(op: ScanOp)
    fun onCloseOperatorPicker()
    fun onOpenDataTypes()
    fun onNextScan()
    fun onNewSearch()

    // Editor tab
    fun onEditorDeleteAll()
    fun onOpenBatchEditFromEditor()
    fun onEditorFreezeAll()
    fun onEditorUnfreezeAll()
    fun onRefreshEditor()
    fun onEditorFreezeToggle(entry: MemEntry, checked: Boolean)
    fun onEditorDeleteEntry(entry: MemEntry)
    fun onEditorScrollChanged(scrolling: Boolean)

    // Speed tab
    fun onSpeedReset1x()
    fun onSpeedEnableWrap()
    fun onSpeedRefreshStatus()
    fun onSpeedDisableWrap()
    fun onApplySpeedRate(rate: Double)
    fun onStepSpeedPreset(delta: Int)
    fun onSpeedPreviewChange(rate: Double?)
    fun onSpeedCustomChange(value: String)
    fun onApplyCustomSpeed()
    fun onSelectBurstRate(rate: Double)
    fun onToggleHoldTurbo(enabled: Boolean)
    fun onToggleHookSleep(enabled: Boolean)
    fun onToggleMiniHud(enabled: Boolean)
    fun onSpeedBindAddrChange(value: String)
    fun onSpeedBindAddr()
    fun onSpeedUnbindAddr()
    fun onSpeedBindFromEditor()

    // Settings tab
    fun onToggleSettingsSubView()
    fun onToggleAllRegions()
    fun onToggleRegion(mask: Int, checked: Boolean)
    fun onCustomRegionFilterChange(value: String)
    fun onOverlayPackageChange(value: String)
    fun onOverlayPidChange(value: String)
    fun onOverlayTokenChange(value: String)
    fun onAutoPid()
    fun onPing()
    fun onStartEngine()
    fun onStopEngine()
    fun onAntiDetectChange(enabled: Boolean)
    fun onLiveRefreshChange(enabled: Boolean)
    fun onBubbleSizeChange(sizeDp: Int)
    fun onKeyboardModeChange(useBuiltIn: Boolean)
    fun onCloseService()

    // Action sheets
    fun onDismissSheet()
    fun onSheetNewValueChange(value: String)
    fun onBatchEditValueChange(value: String)
    fun onSheetFreeze()
    fun onSheetWatch()
    fun onSheetWrite()
    fun onSheetCopyAddr()
    fun onApplyBatchEdit()
    fun onToggleDraftDataType(key: String, checked: Boolean)
    fun onSelectTypePreset(keys: Set<String>)
    fun onConfirmDataTypes()
}

private data class TabDef(
    val index: Int,
    val label: String,
    val icon: ImageVector
)

private val OVERLAY_TABS = listOf(
    TabDef(0, "Apps", Icons.Rounded.Apps),
    TabDef(1, "Scan", Icons.Rounded.Memory),
    TabDef(2, "Editor", Icons.Rounded.BookmarkBorder),
    TabDef(3, "Speed", Icons.Rounded.Speed),
    TabDef(4, "More", Icons.Rounded.Settings)
)

@Composable
fun OverlayMenuContent(
    state: OverlayUiState,
    callbacks: OverlayMenuCallbacks,
    kbPreviewText: String
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .background(RdColors.BgMenuTranslucent)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp)
        ) {
            // 1. Top Status Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { callbacks.onRestoreNoFocus() }
                    )
                    .padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = { callbacks.onSelectTab(0) },
                    modifier = Modifier.height(26.dp),
                    shape = RoundedCornerShape(13.dp),
                    color = RdColors.BgCardSolid,
                    border = BorderStroke(1.dp, RdColors.BorderInput)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (state.isConnected == false) RdColors.AccentAmber else RdColors.AccentEmerald
                                )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.attachedPid > 0) "PID: ${state.attachedPid}" else "PID: ----",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = RdColors.AccentCyan
                        )
                    }
                }

                Spacer(modifier = Modifier.width(6.dp))

                val (_, tierColor) = speedTierInfo(state.currentSpeedRate)
                Surface(
                    onClick = { callbacks.onSelectTab(3) },
                    modifier = Modifier.height(26.dp),
                    shape = RoundedCornerShape(13.dp),
                    color = RdColors.TealActive,
                    border = BorderStroke(1.dp, RdColors.TealBorder)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "⚡ ${formatSpeedRateLabel(state.currentSpeedRate)}",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = tierColor
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(RdColors.BgCard)
                        .border(1.dp, RdColors.Border, RoundedCornerShape(8.dp))
                        .clickable { callbacks.onMinimize() },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "✕",
                        color = RdColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // 2. Navigation Tabs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OVERLAY_TABS.forEach { tab ->
                    val active = state.currentTabIndex == tab.index
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) RdColors.BgCardSelected else RdColors.BgCard)
                            .border(
                                1.dp,
                                if (active) RdColors.AccentCyan else RdColors.Border,
                                RoundedCornerShape(8.dp)
                            )
                            .clickable { callbacks.onSelectTab(tab.index) }
                            .padding(horizontal = 3.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (active) RdColors.AccentCyan else RdColors.TextSecondary,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = tab.label,
                            color = if (active) RdColors.AccentCyan else RdColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 3. Main Body — all 5 tabs are preloaded and pre-measured in memory for instant switching
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clipToBounds()
            ) {
                KeepAliveTab(
                    isActive = state.currentTabIndex == 0,
                    state = state
                ) { tabState ->
                    ProcessesTab(
                        state = tabState,
                        onSelectApp = callbacks::onSelectApp,
                        onKillApp = callbacks::onKillApp,
                        onDetachTarget = callbacks::onDetachTarget,
                        onProcessSearchChange = callbacks::onProcessSearchChange,
                        onRefreshProcesses = callbacks::onRefreshProcesses,
                        onFilterModeChange = callbacks::onFilterModeChange,
                        onOpenBuiltInKeyboard = callbacks::onOpenBuiltInKeyboard,
                        onRequestSystemFocus = callbacks::onRequestSystemFocus,
                        onRestoreNoFocus = callbacks::onRestoreNoFocus
                    )
                }
                KeepAliveTab(
                    isActive = state.currentTabIndex == 1,
                    state = state
                ) { tabState ->
                    MemoryTab(
                        state = tabState,
                        onResetScan = callbacks::onResetScan,
                        onUndo = callbacks::onUndoScan,
                        onToggleLive = callbacks::onToggleLiveRefresh,
                        onRefreshResults = callbacks::onRefreshResults,
                        onEditAll = callbacks::onOpenBatchEditFromMemory,
                        onCopySameCell = callbacks::onCopySameCell,
                        onCopyAll = callbacks::onCopyAllToEditor,
                        onEntryClick = callbacks::onEntryClick,
                        onStopWatch = callbacks::onStopWatch,
                        onResultsScrollChanged = callbacks::onResultsScrollChanged,
                        onScanValueChange = callbacks::onScanValueChange,
                        onShowOperatorHint = callbacks::onShowOperatorHint,
                        onOpenOperatorPicker = callbacks::onOpenOperatorPicker,
                        onOpenDataTypes = callbacks::onOpenDataTypes,
                        onNextScan = callbacks::onNextScan,
                        onNewSearch = callbacks::onNewSearch,
                        onOpenBuiltInKeyboard = callbacks::onOpenBuiltInKeyboard,
                        onRequestSystemFocus = callbacks::onRequestSystemFocus,
                        onRestoreNoFocus = callbacks::onRestoreNoFocus
                    )
                }
                KeepAliveTab(
                    isActive = state.currentTabIndex == 2,
                    state = state
                ) { tabState ->
                    EditorTab(
                        state = tabState,
                        onDeleteAll = callbacks::onEditorDeleteAll,
                        onEditAll = callbacks::onOpenBatchEditFromEditor,
                        onFreezeAll = callbacks::onEditorFreezeAll,
                        onUnfreezeAll = callbacks::onEditorUnfreezeAll,
                        onToggleLive = callbacks::onToggleLiveRefresh,
                        onRefreshEditor = callbacks::onRefreshEditor,
                        onEntryClick = callbacks::onEntryClick,
                        onFreezeToggle = callbacks::onEditorFreezeToggle,
                        onDeleteEntry = callbacks::onEditorDeleteEntry,
                        onEditorScrollChanged = callbacks::onEditorScrollChanged
                    )
                }
                KeepAliveTab(
                    isActive = state.currentTabIndex == 3,
                    state = state
                ) { tabState ->
                    SpeedTab(
                        state = tabState,
                        onReset1x = callbacks::onSpeedReset1x,
                        onEnableWrap = callbacks::onSpeedEnableWrap,
                        onRefreshStatus = callbacks::onSpeedRefreshStatus,
                        onDisableWrap = callbacks::onSpeedDisableWrap,
                        onApplyRate = callbacks::onApplySpeedRate,
                        onStepPreset = callbacks::onStepSpeedPreset,
                        onSpeedPreviewChange = callbacks::onSpeedPreviewChange,
                        onSpeedCustomChange = callbacks::onSpeedCustomChange,
                        onApplyCustomSpeed = callbacks::onApplyCustomSpeed,
                        onSelectBurstRate = callbacks::onSelectBurstRate,
                        onToggleHoldTurbo = callbacks::onToggleHoldTurbo,
                        onToggleHookSleep = callbacks::onToggleHookSleep,
                        onToggleMiniHud = callbacks::onToggleMiniHud,
                        onSpeedBindAddrChange = callbacks::onSpeedBindAddrChange,
                        onBindAddr = callbacks::onSpeedBindAddr,
                        onUnbindAddr = callbacks::onSpeedUnbindAddr,
                        onBindFromEditor = callbacks::onSpeedBindFromEditor,
                        onOpenBuiltInKeyboard = callbacks::onOpenBuiltInKeyboard,
                        onRequestSystemFocus = callbacks::onRequestSystemFocus,
                        onRestoreNoFocus = callbacks::onRestoreNoFocus
                    )
                }
                KeepAliveTab(
                    isActive = state.currentTabIndex == 4,
                    state = state
                ) { tabState ->
                    SettingsTab(
                        state = tabState,
                        onToggleSubView = callbacks::onToggleSettingsSubView,
                        onToggleAllRegions = callbacks::onToggleAllRegions,
                        onToggleRegion = callbacks::onToggleRegion,
                        onCustomRegionFilterChange = callbacks::onCustomRegionFilterChange,
                        onPackageChange = callbacks::onOverlayPackageChange,
                        onPidChange = callbacks::onOverlayPidChange,
                        onTokenChange = callbacks::onOverlayTokenChange,
                        onAutoPid = callbacks::onAutoPid,
                        onPing = callbacks::onPing,
                        onStartEngine = callbacks::onStartEngine,
                        onStopEngine = callbacks::onStopEngine,
                        onAntiDetectChange = callbacks::onAntiDetectChange,
                        onLiveRefreshChange = callbacks::onLiveRefreshChange,
                        onBubbleSizeChange = callbacks::onBubbleSizeChange,
                        onKeyboardModeChange = callbacks::onKeyboardModeChange,
                        onCloseService = callbacks::onCloseService,
                        onOpenBuiltInKeyboard = callbacks::onOpenBuiltInKeyboard,
                        onRequestSystemFocus = callbacks::onRequestSystemFocus,
                        onRestoreNoFocus = callbacks::onRestoreNoFocus
                    )
                }
            }
        }

        // Preloaded Inline Operator Picker Overlay
        val lastScanOpRef = remember { arrayOf(state.scanOp) }
        val displayScanOp = if (state.showOperatorPicker) {
            lastScanOpRef[0] = state.scanOp
            state.scanOp
        } else {
            lastScanOpRef[0]
        }
        BufferedOverlayLayer(
            visible = state.showOperatorPicker,
            modifier = Modifier.fillMaxSize()
        ) {
            OperatorPickerOverlay(
                currentOp = displayScanOp,
                onSelectOp = callbacks::onSelectScanOp,
                onDismiss = callbacks::onCloseOperatorPicker
            )
        }

        // Preloaded Inline Modal Action Sheet (all 3 modes buffered inside)
        val sheetVisible = state.activeSheet != ActiveSheet.NONE
        val lastSheetStateRef = remember { arrayOf(state) }
        val displaySheetState = if (sheetVisible) {
            lastSheetStateRef[0] = state
            state
        } else {
            lastSheetStateRef[0]
        }
        BufferedOverlayLayer(
            visible = sheetVisible,
            modifier = Modifier.fillMaxSize()
        ) {
            ActionSheetOverlay(
                state = displaySheetState,
                onDismiss = callbacks::onDismissSheet,
                onSheetNewValueChange = callbacks::onSheetNewValueChange,
                onBatchEditValueChange = callbacks::onBatchEditValueChange,
                onOpenBuiltInKeyboard = callbacks::onOpenBuiltInKeyboard,
                onRequestSystemFocus = callbacks::onRequestSystemFocus,
                onRestoreNoFocus = callbacks::onRestoreNoFocus,
                onSheetFreeze = callbacks::onSheetFreeze,
                onSheetWatch = callbacks::onSheetWatch,
                onSheetWrite = callbacks::onSheetWrite,
                onSheetCopyAddr = callbacks::onSheetCopyAddr,
                onApplyBatchEdit = callbacks::onApplyBatchEdit,
                onToggleDraftDataType = callbacks::onToggleDraftDataType,
                onSelectTypePreset = callbacks::onSelectTypePreset,
                onConfirmDataTypes = callbacks::onConfirmDataTypes
            )
        }

        // Preloaded Docked Built-in Keyboard
        val lastKbPreviewRef = remember { arrayOf(kbPreviewText) }
        val lastKbCursorRef = remember { arrayOf(state.kbCursor) }
        val lastKbModeRef = remember { arrayOf(state.kbMode) }
        val lastKbShiftRef = remember { arrayOf(state.kbShiftEnabled) }
        if (state.kbVisible) {
            lastKbPreviewRef[0] = kbPreviewText
            lastKbCursorRef[0] = state.kbCursor
            lastKbModeRef[0] = state.kbMode
            lastKbShiftRef[0] = state.kbShiftEnabled
        }
        BufferedOverlayLayer(
            visible = state.kbVisible,
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            OverlayBuiltInKeyboard(
                previewText = lastKbPreviewRef[0],
                cursorPos = lastKbCursorRef[0],
                kbMode = lastKbModeRef[0],
                shiftEnabled = lastKbShiftRef[0],
                onMoveCursor = callbacks::onKbMoveCursor,
                onSelectMode = callbacks::onKbSelectMode,
                onKeyAction = callbacks::onKbKeyAction,
                onHide = callbacks::onKbHide
            )
        }
    }
}

@Composable
private fun KeepAliveTab(
    isActive: Boolean,
    state: OverlayUiState,
    content: @Composable (OverlayUiState) -> Unit
) {
    val lastComparableRef = remember { arrayOf(state.copy(currentTabIndex = 0, isMenuVisible = false)) }
    val lastDisplayedRef = remember { arrayOf(state) }
    val displayState = if (isActive) {
        val comparable = state.copy(currentTabIndex = 0, isMenuVisible = false)
        if (comparable != lastComparableRef[0]) {
            lastComparableRef[0] = comparable
            lastDisplayedRef[0] = state
        }
        lastDisplayedRef[0]
    } else {
        lastDisplayedRef[0]
    }
    BufferedOverlayLayer(
        visible = isActive,
        modifier = Modifier.fillMaxSize()
    ) {
        content(displayState)
    }
}
