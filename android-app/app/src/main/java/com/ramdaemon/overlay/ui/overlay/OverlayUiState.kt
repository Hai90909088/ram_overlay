package com.ramdaemon.overlay.ui.overlay

import android.graphics.drawable.Drawable
import com.ramdaemon.overlay.ActiveSheet
import com.ramdaemon.overlay.KbFieldId
import com.ramdaemon.overlay.KbMode
import com.ramdaemon.overlay.MemEntry
import com.ramdaemon.overlay.ScanOp
import com.ramdaemon.overlay.UserAppItem

enum class ProcessFilterMode { ALL, USER }

data class OverlayUiState(
    // Bubble state
    val bubbleSizeDp: Int = 68,
    val isConnected: Boolean? = null,
    val currentSpeedRate: Double = 1.0,
    val speedMiniHud: Boolean = false,
    val speedHoldTurbo: Boolean = true,
    val speedBurstRate: Double = 100.0,
    val isHoldTurboActive: Boolean = false,

    // Menu shell
    val isMenuVisible: Boolean = false,
    val currentTabIndex: Int = 1,
    val attachedPid: Int = 0,
    val attachedPackage: String = "",
    val attachedLabel: String = "",
    val attachedIcon: Drawable? = null,

    // Tab 0: Processes
    val allProcesses: List<UserAppItem> = emptyList(),
    val processSearch: String = "",
    val processFilterMode: ProcessFilterMode = ProcessFilterMode.ALL,

    // Tab 1: Memory
    val scanOp: ScanOp = ScanOp.EXACT,
    val operatorHint: String = ScanOp.EXACT.hint,
    val showOperatorPicker: Boolean = false,
    val scanValue: String = "",
    val selectedTypeLabel: String = "Type: INT",
    val scanResults: List<MemEntry> = emptyList(),
    val changedScanKeys: Set<String> = emptySet(),
    val resultsCountText: String = "0 matches",
    val memoryEmptyText: String = "No matches found.\nEnter target value and tap Search.",
    val isWatchActive: Boolean = false,
    val watchValuesText: String = "Đang chờ giá trị...",
    val copySameCellBusy: Boolean = false,
    val copyAllBusy: Boolean = false,

    // Tab 2: Editor
    val editorEntries: List<MemEntry> = emptyList(),
    val changedEditorKeys: Set<String> = emptySet(),
    val editorCountText: String = "0 saved",
    val editorDeleteAllEnabled: Boolean = true,

    // Shared Live badge
    val liveAutoRefresh: Boolean = true,

    // Tab 3: Speed
    val speedPreviewRate: Double? = null,
    val speedTelemetryText: String = "Chưa kích hoạt — Tiêm trực tiếp vào PID (không restart)",
    val isSpeedInjectBusy: Boolean = false,
    val speedCustomInput: String = "",
    val speedBindAddrInput: String = "",
    val speedHookSleep: Boolean = true,

    // Tab 4: Settings & Regions
    val showingScanEngineSettings: Boolean = false,
    val selectedRegionMask: Int = 0x0F,
    val regionSizes: Map<String, Long> = emptyMap(),
    val customRegionFilter: String = "",
    val overlayPackage: String = "",
    val overlayPid: String = "",
    val overlayToken: String = "",
    val antiDetectMenu: Boolean = true,
    val useBuiltInKeyboard: Boolean = true,

    // Action Sheets
    val activeSheet: ActiveSheet = ActiveSheet.NONE,
    val sheetTitle: String = "",
    val sheetSub: String = "",
    val sheetType: String = "INT",
    val sheetNewValue: String = "",
    val batchEditValue: String = "",
    val draftDataTypes: Set<String> = setOf("INT"),
    val dataTypesCountText: String = "1 / 10 selected",

    // Built-in keyboard
    val kbVisible: Boolean = false,
    val activeKbField: KbFieldId? = null,
    val kbMode: KbMode = KbMode.NUM,
    val kbShiftEnabled: Boolean = false,
    val kbCursor: Int = 0
)
