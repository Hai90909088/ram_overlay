package com.ramdaemon.overlay.ui

import android.graphics.drawable.Drawable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ramdaemon.overlay.MemEntry
import com.ramdaemon.overlay.UserAppItem
import com.ramdaemon.overlay.UserAppListAdapter

enum class ScanOp(val symbol: String, val hint: String) {
    EXACT("=", "Matches addresses equal to the input value"),
    CHANGED("!=", "Matches addresses whose value changed"),
    UNCHANGED("==", "Matches addresses whose value stayed unchanged"),
    INCREASED(">", "Matches addresses whose value increased"),
    DECREASED("<", "Matches addresses whose value decreased"),
    UNKNOWN("?", "Captures unknown initial snapshot across selected regions")
}

enum class KbMode { ABC, NUM, HEX }

enum class KbFieldId {
    PROCESS_SEARCH,
    SCAN_VALUE,
    SPEED_CUSTOM,
    SPEED_BIND_ADDR,
    CUSTOM_REGION_FILTER,
    OVERLAY_PACKAGE,
    OVERLAY_PID,
    OVERLAY_TOKEN,
    SHEET_NEW_VALUE,
    BATCH_EDIT_VALUE
}

enum class ActiveSheet {
    NONE,
    EDIT_SINGLE,
    BATCH_EDIT,
    DATA_TYPES
}

data class RegionDef(
    val mask: Int,
    val key: String,
    val label: String
)

data class DataTypeDef(
    val key: String,
    val subtitle: String
)

val ALL_MEMORY_REGIONS = listOf(
    RegionDef(1 shl 0, "anon", "Anonymous"),
    RegionDef(1 shl 1, "cpp_alloc", "C++ Alloc (malloc, scudo...)"),
    RegionDef(1 shl 2, "cpp_bss", "C++ BSS"),
    RegionDef(1 shl 3, "cpp_data", "C++ Data"),
    RegionDef(1 shl 4, "java_heap", "Java Heap"),
    RegionDef(1 shl 5, "stack", "Stack"),
    RegionDef(1 shl 6, "ashmem", "Ashmem"),
    RegionDef(1 shl 7, "native_libs", "Native Libraries"),
    RegionDef(1 shl 8, "files", "Files")
)

val ALL_DATA_TYPES = listOf(
    DataTypeDef("BYTE", "1 Byte • 8-bit int"),
    DataTypeDef("SHORT", "2 Bytes • 16-bit int"),
    DataTypeDef("FLOAT16", "2 Bytes • Half float"),
    DataTypeDef("INT", "4 Bytes • 32-bit int"),
    DataTypeDef("LONG", "8 Bytes • 64-bit int"),
    DataTypeDef("FLOAT", "4 Bytes • Single float"),
    DataTypeDef("DOUBLE", "8 Bytes • Double float"),
    DataTypeDef("BIGDOUBLE", "16 Bytes • Mantissa/Exp"),
    DataTypeDef("OBSCURED_INT", "8 Bytes • XOR-Pair Int"),
    DataTypeDef("OBSCURED_FLOAT", "8 Bytes • XOR-Pair Float")
)

class OverlayUiState {
    // Bubble state
    var bubbleSizeDp by mutableIntStateOf(68)
    var isConnected by mutableStateOf<Boolean?>(null)
    var currentSpeedRate by mutableDoubleStateOf(1.0)
    var speedMiniHud by mutableStateOf(false)
    var speedHoldTurbo by mutableStateOf(true)
    var speedBurstRate by mutableDoubleStateOf(100.0)
    var isHoldTurboActive by mutableStateOf(false)

    // Header & Tabs
    var currentTabIndex by mutableIntStateOf(1)
    var headerPidText by mutableStateOf("PID: ----")
    var attachedTitle by mutableStateOf("No Target Attached")
    var attachedIcon by mutableStateOf<Drawable?>(null)
    var attachedPidBadge by mutableStateOf("NONE")

    // Tab 0: Processes
    var processSearch by mutableStateOf("")
    var processFilterMode by mutableStateOf(UserAppListAdapter.FilterMode.ALL)
    var allProcesses by mutableStateOf<List<UserAppItem>>(emptyList())

    // Tab 1: Memory
    var scanValue by mutableStateOf("")
    var currentScanOp by mutableStateOf(ScanOp.EXACT)
    var operatorHint by mutableStateOf(ScanOp.EXACT.hint)
    var selectedTypeLabel by mutableStateOf("Type: INT")
    var resultsCountText by mutableStateOf("0 matches")
    var memoryEmptyText by mutableStateOf("No matches found.\nEnter target value and tap Search.")
    var scanResults by mutableStateOf<List<MemEntry>>(emptyList())
    var changedResultPositions by mutableStateOf<Set<Int>>(emptySet())
    var isWatching by mutableStateOf(false)
    var watchValuesText by mutableStateOf("")
    var copySameCellBusy by mutableStateOf(false)
    var copyAllBusy by mutableStateOf(false)

    // Tab 2: Editor
    var editorEntries by mutableStateOf<List<MemEntry>>(emptyList())
    var changedEditorPositions by mutableStateOf<Set<Int>>(emptySet())
    var editorCountText by mutableStateOf("0 saved")
    var editorDeleteAllEnabled by mutableStateOf(true)

    // Live Auto-Refresh (shared across Memory / Editor / Settings)
    var liveAutoRefresh by mutableStateOf(true)

    // Tab 3: Speed
    var speedPreviewRate by mutableStateOf<Double?>(null)
    var speedTelemetryText by mutableStateOf("Chưa kích hoạt — Tiêm trực tiếp vào PID (không restart)")
    var speedInjectButtonsEnabled by mutableStateOf(true)
    var speedHookSleep by mutableStateOf(true)
    var speedCustomInput by mutableStateOf("")
    var speedBindAddrInput by mutableStateOf("")

    // Tab 4: Settings
    var showingScanEngineSettings by mutableStateOf(false)
    var selectedRegionMask by mutableIntStateOf(0x0F)
    var cachedRegionSizes by mutableStateOf<Map<String, Long>>(emptyMap())
    var customRegionFilter by mutableStateOf("")
    var overlayPackageInput by mutableStateOf("")
    var overlayPidInput by mutableStateOf("")
    var overlayTokenInput by mutableStateOf("")
    var antiDetectMenu by mutableStateOf(true)
    var useBuiltInKeyboard by mutableStateOf(true)

    // Action Sheet
    var activeSheet by mutableStateOf(ActiveSheet.NONE)
    var sheetTitle by mutableStateOf("Thao tác địa chỉ")
    var sheetSub by mutableStateOf("")
    var sheetNewValue by mutableStateOf("")
    var sheetWriteButtonText by mutableStateOf("Ghi 1 lần (Write)")
    var batchEditValue by mutableStateOf("")
    var draftDataTypes by mutableStateOf<Set<String>>(setOf("INT"))
    var dataTypesSummaryText by mutableStateOf("1 / 10 selected")

    // Built-in Keyboard
    var kbVisible by mutableStateOf(false)
    var activeKbField by mutableStateOf<KbFieldId?>(null)
    var activeKbMode by mutableStateOf(KbMode.NUM)
    var kbShiftEnabled by mutableStateOf(false)
    var kbCursor by mutableIntStateOf(0)

    fun getFieldText(field: KbFieldId): String = when (field) {
        KbFieldId.PROCESS_SEARCH -> processSearch
        KbFieldId.SCAN_VALUE -> scanValue
        KbFieldId.SPEED_CUSTOM -> speedCustomInput
        KbFieldId.SPEED_BIND_ADDR -> speedBindAddrInput
        KbFieldId.CUSTOM_REGION_FILTER -> customRegionFilter
        KbFieldId.OVERLAY_PACKAGE -> overlayPackageInput
        KbFieldId.OVERLAY_PID -> overlayPidInput
        KbFieldId.OVERLAY_TOKEN -> overlayTokenInput
        KbFieldId.SHEET_NEW_VALUE -> sheetNewValue
        KbFieldId.BATCH_EDIT_VALUE -> batchEditValue
    }

    fun setFieldText(field: KbFieldId, value: String) {
        when (field) {
            KbFieldId.PROCESS_SEARCH -> processSearch = value
            KbFieldId.SCAN_VALUE -> scanValue = value
            KbFieldId.SPEED_CUSTOM -> speedCustomInput = value
            KbFieldId.SPEED_BIND_ADDR -> speedBindAddrInput = value
            KbFieldId.CUSTOM_REGION_FILTER -> customRegionFilter = value
            KbFieldId.OVERLAY_PACKAGE -> overlayPackageInput = value
            KbFieldId.OVERLAY_PID -> overlayPidInput = value
            KbFieldId.OVERLAY_TOKEN -> overlayTokenInput = value
            KbFieldId.SHEET_NEW_VALUE -> sheetNewValue = value
            KbFieldId.BATCH_EDIT_VALUE -> batchEditValue = value
        }
    }
}

interface OverlayMenuCallbacks {
    fun onMinimize()
    fun onHeaderClick()
    fun onSelectTab(index: Int)

    // Processes
    fun onDetachTarget()
    fun onRefreshProcesses()
    fun onSelectProcessFilter(mode: UserAppListAdapter.FilterMode)
    fun onAttachProcess(item: UserAppItem)
    fun onKillProcess(item: UserAppItem)

    // Memory
    fun onSelectScanOp(op: ScanOp)
    fun onOperatorInfoClick()
    fun onOpenDataTypesSheet()
    fun onNewSearch()
    fun onNextScan()
    fun onUndoScan()
    fun onResetScan()
    fun onAddSearchSlot()
    fun onMemoryEditAll()
    fun onMemoryCopySameCell()
    fun onMemoryCopyAll()
    fun onToggleLiveRefresh()
    fun onRefreshResults()
    fun onResultClick(entry: MemEntry)
    fun onStopWatch()
    fun onResultsScrollStateChanged(scrolling: Boolean)

    // Editor
    fun onEditorDeleteAll()
    fun onEditorEditAll()
    fun onEditorFreezeAll()
    fun onEditorUnfreezeAll()
    fun onRefreshEditor()
    fun onEditorItemClick(entry: MemEntry)
    fun onEditorFreezeToggle(entry: MemEntry, checked: Boolean)
    fun onEditorDeleteEntry(entry: MemEntry)
    fun onEditorScrollStateChanged(scrolling: Boolean)

    // Speed
    fun onApplySpeedPreset(rate: Double)
    fun onSpeedStep(delta: Int)
    fun onSpeedReset1x()
    fun onSpeedRefreshStatus()
    fun onSpeedSliderPreview(rate: Double)
    fun onSpeedSliderCommit(rate: Double)
    fun onSpeedApplyCustom()
    fun onSpeedHookSleepToggle(checked: Boolean)
    fun onSpeedMiniHudToggle(checked: Boolean)
    fun onSpeedEnableWrap()
    fun onSpeedDisableWrap()
    fun onSpeedBindAddr()
    fun onSpeedUnbindAddr()
    fun onSpeedBindFromEditor()
    fun onSelectBurstRate(rate: Double)
    fun onSpeedHoldTurboToggle(checked: Boolean)

    // Settings
    fun onToggleSettingsSubView()
    fun onToggleRegionMask(mask: Int, checked: Boolean)
    fun onToggleRegionsAll()
    fun onOverlayAutoPid()
    fun onOverlayPing()
    fun onDaemonStartRoot()
    fun onDaemonStopRoot()
    fun onAntiDetectToggle(checked: Boolean)
    fun onOverlayLiveRefreshToggle(checked: Boolean)
    fun onBubbleSizeChange(sizeDp: Int)
    fun onKeyboardModeChange(useBuiltIn: Boolean)
    fun onCloseService()

    // Action Sheet
    fun onDismissSheet()
    fun onSheetFreeze()
    fun onSheetWatch()
    fun onSheetWrite()
    fun onSheetCopyAddr()
    fun onApplyBatchEdit()
    fun onToggleDraftDataType(key: String)
    fun onApplyDataTypePreset(keys: Set<String>)
    fun onConfirmDataTypes()

    // Keyboard & Focus
    fun onOpenBuiltInKeyboard(field: KbFieldId)
    fun onHideBuiltInKeyboard()
    fun onKbModeChange(mode: KbMode)
    fun onKbCursorMove(delta: Int)
    fun onKbKeyAction(action: String)
    fun onRequestSystemKeyboardFocus()
    fun onRestoreNoFocus()
}
