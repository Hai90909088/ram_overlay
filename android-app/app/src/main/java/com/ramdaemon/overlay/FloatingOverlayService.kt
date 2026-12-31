package com.ramdaemon.overlay

import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.ramdaemon.overlay.ui.ALL_MEMORY_REGIONS
import com.ramdaemon.overlay.ui.ActiveSheet
import com.ramdaemon.overlay.ui.KbFieldId
import com.ramdaemon.overlay.ui.KbMode
import com.ramdaemon.overlay.ui.OverlayBubbleContent
import com.ramdaemon.overlay.ui.OverlayComposeLifecycleOwner
import com.ramdaemon.overlay.ui.OverlayMenuCallbacks
import com.ramdaemon.overlay.ui.OverlayMenuContent
import com.ramdaemon.overlay.ui.OverlayUiState
import com.ramdaemon.overlay.ui.RdTheme
import com.ramdaemon.overlay.ui.ScanOp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.log10

class FloatingOverlayService : Service() {

    companion object {
        @Volatile
        var isRunning: Boolean = false
            private set

        const val ACTION_UPDATE_BUBBLE_SIZE = "com.ramdaemon.overlay.ACTION_UPDATE_BUBBLE_SIZE"
        const val ACTION_UPDATE_STEALTH = "com.ramdaemon.overlay.ACTION_UPDATE_STEALTH"
        private const val LIVE_REFRESH_INTERVAL_MS = 500L
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager
    private lateinit var prefs: AppPrefs

    private val uiState = OverlayUiState()

    private var bubbleLifecycleOwner: OverlayComposeLifecycleOwner? = null
    private lateinit var bubbleComposeView: ComposeView
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private var dragStartBubbleX = 0
    private var dragStartBubbleY = 0

    private var menuLifecycleOwner: OverlayComposeLifecycleOwner? = null
    private var menuComposeView: ComposeView? = null
    private lateinit var menuParams: WindowManager.LayoutParams

    private var selectedAddressForSheet: String? = null
    private var selectedTypeForSheet: String = "INT"
    private var isMenuVisible = false
    private val stealthWindowTokenSuffix = UUID.randomUUID().toString().replace("-", "").take(8)
    private var isMenuKeyboardFocused = false
    private var batchEditFromEditor = false
    private var cachedAttachedPkg: String? = null
    private var cachedAttachedLabel: String = ""
    private var cachedAttachedIcon: Drawable? = null
    private var resolvingAttachedPkg: String? = null
    private var lastSyncedRegionMask: Int? = null
    private var lastSyncedSessionKey: String? = null
    private var isScanBusy = false
    private var liveRefreshJob: Job? = null
    private var watchJob: Job? = null
    private var processesLoadJob: Job? = null
    private var isResultsScrolling = false
    private var isEditorScrolling = false

    private val speedPresets = doubleArrayOf(0.1, 1.0, 3.0, 5.0, 10.0, 50.0, 500.0)
    private var lastSpeedStatus: SpeedStatus = SpeedStatus()
    private var lastSpeedError: String = ""
    private var lastSpeedCallsSnapshot: Long = 0L
    private var lastSpeedCallsTimeMs: Long = 0L
    private var lastSpeedCallsPerSec: Long = 0L
    private var isSpeedBusy = false
    private var holdTurboJob: Job? = null

    private val menuCallbacks = object : OverlayMenuCallbacks {
        override fun onMinimize() {
            mainHandler.post { hideMenu() }
        }
        override fun onHeaderClick() = restoreMenuNoFocus()
        override fun onSelectTab(index: Int) = selectMainTab(index)

        // Processes
        override fun onDetachTarget() {
            prefs.packageName = ""
            prefs.pid = 0
            prefs.token = ""
            uiState.overlayPackageInput = ""
            uiState.overlayPidInput = ""
            uiState.overlayTokenInput = ""
            syncHeaderAndFields(false)
        }

        override fun onRefreshProcesses() = loadProcessesList()

        override fun onSelectProcessFilter(mode: UserAppListAdapter.FilterMode) {
            uiState.processFilterMode = mode
        }

        override fun onAttachProcess(item: UserAppItem) {
            prefs.packageName = item.packageName
            prefs.pid = item.pid
            prefs.token = ""
            uiState.overlayPackageInput = prefs.packageName
            uiState.overlayPidInput = if (item.pid > 0) item.pid.toString() else ""
            uiState.overlayTokenInput = ""
            restoreMenuNoFocus()
            autoResolveAndStart()
        }

        override fun onKillProcess(item: UserAppItem) = killAppProcess(item)

        // Memory
        override fun onSelectScanOp(op: ScanOp) {
            uiState.currentScanOp = op
            uiState.operatorHint = op.hint
        }

        override fun onOperatorInfoClick() {
            uiState.operatorHint = uiState.currentScanOp.hint
        }

        override fun onOpenDataTypesSheet() = openDataTypesSheet()
        override fun onNewSearch() = performNewSearch()
        override fun onNextScan() = performNextScan()

        override fun onUndoScan() {
            runDaemonCommand("undo") { refreshResults() }
        }

        override fun onResetScan() = performResetScan()
        override fun onAddSearchSlot() = performResetScan()

        override fun onMemoryEditAll() {
            if (uiState.scanResults.isEmpty()) {
                logConsole("Chưa có kết quả tìm được để sửa")
                return
            }
            openBatchEditSheet(fromEditor = false)
        }

        override fun onMemoryCopySameCell() = copyResultsToEditor(onlySameCell = true)
        override fun onMemoryCopyAll() = copyResultsToEditor(onlySameCell = false)
        override fun onToggleLiveRefresh() = toggleLiveAutoRefresh()
        override fun onRefreshResults() = refreshResults()
        override fun onResultClick(entry: MemEntry) = openAddressActionSheet(entry)

        override fun onStopWatch() {
            stopWatchPolling()
            runDaemonCommand("watch_stop")
        }

        override fun onResultsScrollStateChanged(scrolling: Boolean) {
            isResultsScrolling = scrolling
        }

        // Editor
        override fun onEditorDeleteAll() = performEditorDeleteAll()
        override fun onEditorEditAll() = openBatchEditSheet(fromEditor = true)

        override fun onEditorFreezeAll() {
            runDaemonCommand("freeze_start") {
                refreshFreezeList()
            }
        }

        override fun onEditorUnfreezeAll() {
            runDaemonCommand("freeze_stop") { refreshFreezeList() }
        }

        override fun onRefreshEditor() = refreshFreezeList()
        override fun onEditorItemClick(entry: MemEntry) = openAddressActionSheet(entry)

        override fun onEditorFreezeToggle(entry: MemEntry, checked: Boolean) {
            if (checked) {
                runDaemonCommand("freeze_add ${entry.addrHex} ${entry.typeName.ifBlank { "i32" }} ${entry.valueStr}") {
                    runDaemonCommand("freeze_start")
                }
            } else {
                val tArg = entry.typeName.trim()
                val rmCmd = if (tArg.isNotEmpty()) "freeze_remove ${entry.addrHex} $tArg" else "freeze_remove ${entry.addrHex}"
                runDaemonCommand(rmCmd) { refreshFreezeList() }
            }
        }

        override fun onEditorDeleteEntry(entry: MemEntry) {
            val tArg = entry.typeName.trim()
            val rmCmd = if (tArg.isNotEmpty()) "freeze_remove ${entry.addrHex} $tArg" else "freeze_remove ${entry.addrHex}"
            runDaemonCommand(rmCmd) { refreshFreezeList() }
        }

        override fun onEditorScrollStateChanged(scrolling: Boolean) {
            isEditorScrolling = scrolling
        }

        // Speed
        override fun onApplySpeedPreset(rate: Double) = applySpeedRate(rate)
        override fun onSpeedStep(delta: Int) = stepSpeedPreset(delta)
        override fun onSpeedReset1x() = applySpeedRate(1.0)
        override fun onSpeedRefreshStatus() = refreshSpeedStatus()

        override fun onSpeedSliderPreview(rate: Double) {
            uiState.speedPreviewRate = rate
        }

        override fun onSpeedSliderCommit(rate: Double) {
            uiState.speedPreviewRate = null
            applySpeedRate(rate)
        }

        override fun onSpeedApplyCustom() {
            val raw = uiState.speedCustomInput.trim().replace(',', '.')
            val rate = raw.toDoubleOrNull()
            if (rate == null || rate < 0.05 || rate > 1000.0) {
                lastSpeedError = "Nhập tốc độ hợp lệ từ 0.1 đến 500 (tối đa 1000)"
                renderSpeedUi()
                return
            }
            applySpeedRate(rate)
        }

        override fun onSpeedHookSleepToggle(checked: Boolean) {
            uiState.speedHookSleep = checked
            if (prefs.speedHookSleep != checked) {
                prefs.speedHookSleep = checked
                if (lastSpeedStatus.clockActive) {
                    applySpeedRate(uiState.currentSpeedRate)
                }
            }
        }

        override fun onSpeedMiniHudToggle(checked: Boolean) {
            uiState.speedMiniHud = checked
            if (prefs.speedMiniHud != checked) {
                prefs.speedMiniHud = checked
            }
        }

        override fun onSpeedEnableWrap() = performSpeedEnableWrap()
        override fun onSpeedDisableWrap() = performSpeedDisableWrap()
        override fun onSpeedBindAddr() = performSpeedBindAddr()

        override fun onSpeedUnbindAddr() {
            runDaemonCommand("speed_unbind") {
                uiState.speedBindAddrInput = ""
                lastSpeedError = ""
                refreshSpeedStatus()
            }
        }

        override fun onSpeedBindFromEditor() = performSpeedBindFromEditor()

        override fun onSelectBurstRate(rate: Double) {
            prefs.speedBurstRate = rate
            uiState.speedBurstRate = rate
        }

        override fun onSpeedHoldTurboToggle(checked: Boolean) {
            uiState.speedHoldTurbo = checked
            prefs.speedHoldTurbo = checked
        }

        // Settings
        override fun onToggleSettingsSubView() {
            uiState.showingScanEngineSettings = !uiState.showingScanEngineSettings
            if (!uiState.showingScanEngineSettings) {
                refreshRegionSizesFromDaemon()
            }
        }

        override fun onToggleRegionMask(mask: Int, checked: Boolean) {
            val cur = uiState.selectedRegionMask and 0x1FF
            val next = if (checked) (cur or mask) else (cur and mask.inv())
            uiState.selectedRegionMask = next
            if (next > 0) {
                prefs.selectedRegionMask = next
                lastSyncedRegionMask = null
                if (prefs.pid > 0 && prefs.token.isNotBlank()) {
                    runDaemonCommand("set_regions $next") {
                        lastSyncedRegionMask = next
                        lastSyncedSessionKey = "${prefs.pid}:${prefs.token}"
                    }
                }
            }
        }

        override fun onToggleRegionsAll() {
            val allChecked = ALL_MEMORY_REGIONS.all { (uiState.selectedRegionMask and it.mask) != 0 }
            val targetMask = if (allChecked) 0x0F else 0x1FF
            uiState.selectedRegionMask = targetMask
            prefs.selectedRegionMask = targetMask
            lastSyncedRegionMask = null
            if (prefs.pid > 0 && prefs.token.isNotBlank()) {
                runDaemonCommand("set_regions $targetMask") {
                    lastSyncedRegionMask = targetMask
                    lastSyncedSessionKey = "${prefs.pid}:${prefs.token}"
                }
            }
        }

        override fun onOverlayAutoPid() {
            prefs.packageName = uiState.overlayPackageInput.trim()
            prefs.pid = uiState.overlayPidInput.trim().toIntOrNull() ?: 0
            autoResolveAndStart()
        }

        override fun onOverlayPing() {
            prefs.packageName = uiState.overlayPackageInput.trim()
            prefs.pid = uiState.overlayPidInput.trim().toIntOrNull() ?: 0
            prefs.token = uiState.overlayTokenInput.trim()
            syncHeaderAndFields()
            runDaemonCommand("ping")
        }

        override fun onDaemonStartRoot() {
            prefs.packageName = uiState.overlayPackageInput.trim()
            prefs.pid = uiState.overlayPidInput.trim().toIntOrNull() ?: 0
            autoResolveAndStart()
        }

        override fun onDaemonStopRoot() {
            val pid = uiState.overlayPidInput.trim().toIntOrNull() ?: prefs.pid
            if (pid <= 0) {
                logConsole("Chưa có PID để dừng.")
                return
            }
            serviceScope.launch {
                val reply = RamDaemonClient.stopDaemon(this@FloatingOverlayService, pid, prefs.useRoot)
                logConsole(reply.output)
                syncHeaderAndFields(false)
            }
        }

        override fun onAntiDetectToggle(checked: Boolean) {
            uiState.antiDetectMenu = checked
            prefs.antiDetectMenu = checked
            applyStealthProtection()
        }

        override fun onOverlayLiveRefreshToggle(checked: Boolean) {
            if (prefs.liveAutoRefresh != checked) {
                toggleLiveAutoRefresh(checked)
            }
        }

        override fun onBubbleSizeChange(sizeDp: Int) {
            val clamped = sizeDp.coerceIn(44, 112)
            prefs.bubbleSizeDp = clamped
            uiState.bubbleSizeDp = clamped
            updateBubbleWindowLayout()
        }

        override fun onKeyboardModeChange(useBuiltIn: Boolean) {
            prefs.useBuiltInKeyboard = useBuiltIn
            uiState.useBuiltInKeyboard = useBuiltIn
            if (useBuiltIn) {
                restoreMenuNoFocus()
            } else {
                hideBuiltInKeyboard()
            }
        }

        override fun onCloseService() {
            mainHandler.post { stopSelf() }
        }

        // Action Sheet
        override fun onDismissSheet() {
            hideBuiltInKeyboard()
            restoreMenuNoFocus()
            uiState.activeSheet = ActiveSheet.NONE
        }

        override fun onSheetFreeze() = performSheetFreeze()
        override fun onSheetWatch() = performSheetWatch()
        override fun onSheetWrite() = performSheetWrite()
        override fun onSheetCopyAddr() = performSheetCopyAddr()
        override fun onApplyBatchEdit() = performApplyBatchEdit()

        override fun onToggleDraftDataType(key: String) {
            val next = uiState.draftDataTypes.toMutableSet()
            if (key in next) next.remove(key) else next.add(key)
            uiState.draftDataTypes = next
            uiState.dataTypesSummaryText = "${next.size} / 10 selected"
        }

        override fun onApplyDataTypePreset(keys: Set<String>) {
            uiState.draftDataTypes = keys
            uiState.dataTypesSummaryText = "${keys.size} / 10 selected"
        }

        override fun onConfirmDataTypes() {
            val chosen = uiState.draftDataTypes.toList()
            if (chosen.isEmpty()) {
                uiState.dataTypesSummaryText = "Chọn ít nhất 1 kiểu!"
                return
            }
            prefs.selectedTypesCsv = chosen.joinToString(",")
            prefs.selectedType = chosen.first()
            updateRegionAndTypeUi()
            uiState.activeSheet = ActiveSheet.NONE
        }

        // Keyboard & Focus
        override fun onOpenBuiltInKeyboard(field: KbFieldId) = openBuiltInKeyboard(field)
        override fun onHideBuiltInKeyboard() = hideBuiltInKeyboard()

        override fun onKbModeChange(mode: KbMode) {
            uiState.activeKbMode = mode
        }

        override fun onKbCursorMove(delta: Int) = moveKbCursor(delta)
        override fun onKbKeyAction(action: String) = handleKbAction(action)
        override fun onRequestSystemKeyboardFocus() = enableMenuKeyboardFocus()
        override fun onRestoreNoFocus() = restoreMenuNoFocus()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_UPDATE_BUBBLE_SIZE && ::prefs.isInitialized) {
            val sizeDp = prefs.bubbleSizeDp
            uiState.bubbleSizeDp = sizeDp
            updateBubbleWindowLayout()
        } else if (intent?.action == ACTION_UPDATE_STEALTH && ::prefs.isInitialized) {
            uiState.antiDetectMenu = prefs.antiDetectMenu
            applyStealthProtection()
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        prefs.lastOverlayError = ""
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        initStateFromPrefs()

        try {
            RamDaemonClient.getWorkDir(this)
            setupBubble()
            isRunning = true
        } catch (t: Throwable) {
            isRunning = false
            val msg = "${t.javaClass.simpleName}: ${t.message ?: "Không thể bật nút nổi"}"
            prefs.lastOverlayError = msg
            stopSelf()
        }
    }

    private fun initStateFromPrefs() {
        uiState.bubbleSizeDp = prefs.bubbleSizeDp
        uiState.speedMiniHud = prefs.speedMiniHud
        uiState.speedHoldTurbo = prefs.speedHoldTurbo
        uiState.speedBurstRate = prefs.speedBurstRate
        uiState.speedHookSleep = prefs.speedHookSleep
        uiState.selectedRegionMask = prefs.selectedRegionMask and 0x1FF
        uiState.liveAutoRefresh = prefs.liveAutoRefresh
        uiState.antiDetectMenu = prefs.antiDetectMenu
        uiState.useBuiltInKeyboard = prefs.useBuiltInKeyboard
        uiState.overlayPackageInput = prefs.packageName
        uiState.overlayPidInput = if (prefs.pid > 0) prefs.pid.toString() else ""
        uiState.overlayTokenInput = prefs.token
        updateRegionAndTypeUi()
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        stopLiveRefreshLoop()
        watchJob?.cancel()
        holdTurboJob?.cancel()
        processesLoadJob?.cancel()
        serviceScope.cancel()
        destroyMenuView()
        val bubbleOwner = bubbleLifecycleOwner
        bubbleLifecycleOwner = null
        bubbleOwner?.onStop()
        try {
            if (::bubbleComposeView.isInitialized) {
                bubbleComposeView.disposeComposition()
                if (bubbleComposeView.isAttachedToWindow) {
                    windowManager.removeView(bubbleComposeView)
                }
            }
        } catch (_: Exception) {
        }
        bubbleOwner?.onDestroy()
    }

    private fun setupBubble() {
        val owner = OverlayComposeLifecycleOwner().also { it.onCreate() }
        bubbleLifecycleOwner = owner
        val themedContext = ContextThemeWrapper(this, R.style.Theme_RamDaemonOverlay)
        bubbleComposeView = ComposeView(themedContext).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            owner.attachToView(this)
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    owner.onResume()
                }

                override fun onViewDetachedFromWindow(v: View) {
                }
            })
            setContent {
                RdTheme {
                    OverlayBubbleContent(
                        state = uiState,
                        onBubbleDragStart = {
                            dragStartBubbleX = bubbleParams.x
                            dragStartBubbleY = bubbleParams.y
                        },
                        onBubbleDragDelta = { dx, dy ->
                            val screenW = resources.displayMetrics.widthPixels
                            val screenH = resources.displayMetrics.heightPixels
                            val bubbleW = bubbleComposeView.width.takeIf { it > 0 } ?: dpToPx(prefs.bubbleSizeDp)
                            val bubbleH = bubbleComposeView.height.takeIf { it > 0 } ?: dpToPx(prefs.bubbleSizeDp)
                            bubbleParams.x = (dragStartBubbleX + dx).coerceIn(0, (screenW - bubbleW).coerceAtLeast(0))
                            bubbleParams.y = (dragStartBubbleY + dy).coerceIn(0, (screenH - bubbleH).coerceAtLeast(0))
                            updateBubbleWindowLayout()
                        },
                        onBubbleDragEnd = { moved ->
                            if (moved) {
                                prefs.bubbleX = bubbleParams.x
                                prefs.bubbleY = bubbleParams.y
                            }
                        },
                        onBubbleTap = {
                            mainHandler.post { showMenu() }
                        },
                        onMiniSpeedDown = { stepSpeedPreset(-1) },
                        onMiniSpeedUp = { stepSpeedPreset(+1) },
                        onMiniSpeedReset = { applySpeedRate(1.0) },
                        onMiniSpeedOpenTab = {
                            mainHandler.post {
                                showMenu()
                                selectMainTab(3)
                            }
                        },
                        onHoldTurboStart = { startHoldTurbo() },
                        onHoldTurboStop = { stopHoldTurbo() }
                    )
                }
            }
        }

        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.bubbleX
            y = prefs.bubbleY
        }

        applyStealthToBubbleParams(menuIsOpen = false)
        applyAccessibilityStealth(bubbleComposeView, prefs.antiDetectMenu)
        windowManager.addView(bubbleComposeView, bubbleParams)
        if (bubbleComposeView.isAttachedToWindow) {
            owner.onResume()
        }
    }

    private fun dpToPx(dp: Int): Int {
        val clamped = dp.coerceIn(44, 112)
        return (clamped * resources.displayMetrics.density).toInt()
    }

    private fun updateBubbleWindowLayout() {
        if (!::bubbleComposeView.isInitialized || !::bubbleParams.isInitialized) return
        if (bubbleComposeView.isAttachedToWindow) {
            try {
                windowManager.updateViewLayout(bubbleComposeView, bubbleParams)
            } catch (_: Exception) {
            }
        }
    }

    private fun createFreshMenuView(): Pair<ComposeView, OverlayComposeLifecycleOwner> {
        val owner = OverlayComposeLifecycleOwner().also { it.onCreate() }
        val themedContext = ContextThemeWrapper(this, R.style.Theme_RamDaemonOverlay)
        val view = ComposeView(themedContext).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            owner.attachToView(this)
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    owner.onResume()
                }

                override fun onViewDetachedFromWindow(v: View) {
                }
            })
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    restoreMenuNoFocus()
                }
                false
            }
            setContent {
                RdTheme {
                    OverlayMenuContent(
                        state = uiState,
                        callbacks = menuCallbacks
                    )
                }
            }
        }

        menuParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        applyStealthToMenuParams(allowKeyboardFocus = false)
        applyAccessibilityStealth(view, prefs.antiDetectMenu)
        return view to owner
    }

    private fun destroyMenuView() {
        val mv = menuComposeView
        val owner = menuLifecycleOwner
        menuComposeView = null
        menuLifecycleOwner = null
        owner?.onStop()
        try {
            mv?.disposeComposition()
        } catch (_: Throwable) {
        }
        if (mv != null && mv.isAttachedToWindow) {
            try {
                windowManager.removeView(mv)
            } catch (_: Exception) {
            }
        }
        owner?.onDestroy()
    }

    private fun showMenu() {
        if (isMenuVisible) return
        try {
            destroyMenuView()
            val (mv, owner) = createFreshMenuView()
            menuComposeView = mv
            menuLifecycleOwner = owner
            syncHeaderAndFields()

            applyStealthToBubbleParams(menuIsOpen = true)
            bubbleComposeView.visibility = View.GONE
            updateBubbleWindowLayout()

            applyStealthToMenuParams(allowKeyboardFocus = false)
            applyAccessibilityStealth(mv, prefs.antiDetectMenu)
            windowManager.addView(mv, menuParams)
            if (mv.isAttachedToWindow) {
                owner.onResume()
            }
            isMenuVisible = true
            if (uiState.currentTabIndex == 0) {
                loadProcessesList()
            }
            updateLiveRefreshLoop()
        } catch (t: Throwable) {
            isMenuVisible = false
            destroyMenuView()
            applyStealthToBubbleParams(menuIsOpen = false)
            bubbleComposeView.visibility = View.VISIBLE
            updateBubbleWindowLayout()
            val msg = "Không mở được menu nổi: ${t.javaClass.simpleName}: ${t.message}"
            prefs.lastOverlayError = msg
            return
        }

        if (prefs.packageName.isNotBlank() && (prefs.pid <= 0 || prefs.token.isBlank())) {
            autoResolveAndStart()
        } else if (prefs.pid > 0 && prefs.token.isNotBlank()) {
            serviceScope.launch {
                val ver = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "version")
                if (!ver.ok || !RamDaemonClient.isValidDaemonVersion(ver.output)) {
                    autoResolveAndStart()
                } else {
                    syncHeaderAndFields(true)
                    when (uiState.currentTabIndex) {
                        1 -> refreshResults()
                        2 -> refreshFreezeList()
                        3 -> refreshSpeedStatus()
                    }
                    updateLiveRefreshLoop()
                }
            }
        }
    }

    private fun hideMenu() {
        if (!isMenuVisible && menuComposeView == null) return
        stopLiveRefreshLoop()
        hideBuiltInKeyboard()
        restoreMenuNoFocus()
        isMenuVisible = false
        uiState.activeSheet = ActiveSheet.NONE
        destroyMenuView()
        applyStealthToBubbleParams(menuIsOpen = false)
        bubbleComposeView.visibility = View.VISIBLE
        updateBubbleWindowLayout()
        bubbleComposeView.requestLayout()
    }

    private fun selectMainTab(index: Int) {
        uiState.currentTabIndex = index
        hideBuiltInKeyboard()

        when (index) {
            0 -> loadProcessesList()
            1 -> if (prefs.pid > 0 && prefs.token.isNotBlank()) refreshResults()
            2 -> if (prefs.pid > 0 && prefs.token.isNotBlank()) refreshFreezeList()
            3 -> if (prefs.pid > 0 && prefs.token.isNotBlank()) refreshSpeedStatus() else renderSpeedUi()
            4 -> if (!uiState.showingScanEngineSettings) refreshRegionSizesFromDaemon()
        }
        updateLiveRefreshLoop()
    }

    private fun startWatchPolling() {
        if (watchJob?.isActive == true) return
        uiState.isWatching = true
        uiState.watchValuesText = "Đang chờ giá trị..."
        watchJob = serviceScope.launch {
            while (isActive) {
                val pid = prefs.pid
                if (pid > 0) {
                    val rows = RamDaemonClient.readWatchSnapshot(this@FloatingOverlayService, pid)
                    uiState.watchValuesText = if (rows.isEmpty()) {
                        "Đang chờ giá trị..."
                    } else {
                        rows.joinToString("\n") { r ->
                            if (r.prev.isEmpty()) "${r.addrHex}  ${r.cur}"
                            else "${r.addrHex}  ${r.cur}   (cũ: ${r.prev})"
                        }
                    }
                }
                delay(16L)
            }
        }
    }

    private fun stopWatchPolling() {
        watchJob?.cancel()
        watchJob = null
        uiState.isWatching = false
        updateLiveRefreshLoop()
    }

    private fun stopLiveRefreshLoop() {
        liveRefreshJob?.cancel()
        liveRefreshJob = null
    }

    private fun toggleLiveAutoRefresh(newValue: Boolean = !prefs.liveAutoRefresh) {
        prefs.liveAutoRefresh = newValue
        uiState.liveAutoRefresh = newValue
        updateLiveRefreshLoop()
    }

    private fun updateLiveRefreshLoop() {
        val tab = uiState.currentTabIndex
        val shouldRun = isMenuVisible && (
            tab == 3 ||
                (prefs.liveAutoRefresh && (tab == 1 || tab == 2))
            )
        if (!shouldRun) {
            stopLiveRefreshLoop()
            return
        }
        if (liveRefreshJob?.isActive == true) return
        liveRefreshJob = serviceScope.launch {
            while (isActive) {
                delay(LIVE_REFRESH_INTERVAL_MS)
                if (!isMenuVisible) break
                if (prefs.pid <= 0 || prefs.token.isBlank()) continue
                if (uiState.activeSheet != ActiveSheet.NONE) continue

                when (uiState.currentTabIndex) {
                    1 -> {
                        if (!prefs.liveAutoRefresh) break
                        if (isScanBusy) continue
                        if (watchJob?.isActive == true) continue
                        if (isResultsScrolling) continue
                        if (uiState.scanResults.isEmpty()) continue
                        refreshResultsSilent()
                    }
                    2 -> {
                        if (!prefs.liveAutoRefresh) break
                        if (isScanBusy) continue
                        if (isEditorScrolling) continue
                        if (uiState.editorEntries.isEmpty()) continue
                        refreshFreezeListSilent()
                    }
                    3 -> {
                        if (isSpeedBusy || uiState.isHoldTurboActive) continue
                        refreshSpeedStatusSilent()
                    }
                    else -> break
                }
            }
        }
    }

    private fun killAppProcess(item: UserAppItem) {
        serviceScope.launch {
            val reply = RamDaemonClient.killProcess(prefs.useRoot, item.pid)
            logConsole(reply.output)
            if (reply.ok && prefs.pid == item.pid) {
                prefs.pid = 0
                prefs.token = ""
                prefs.packageName = ""
                uiState.overlayPidInput = ""
                uiState.overlayTokenInput = ""
                uiState.overlayPackageInput = ""
                syncHeaderAndFields(false)
            }
            loadProcessesList()
        }
    }

    private fun loadProcessesList() {
        processesLoadJob?.cancel()
        processesLoadJob = serviceScope.launch {
            val apps = UserAppHelper.loadRunningApps(
                this@FloatingOverlayService,
                useRoot = prefs.useRoot
            )
            uiState.allProcesses = apps
        }
    }

    private fun performNewSearch() {
        val selectedTypes = getSelectedDataTypesList()
        val typesCsv = selectedTypes.joinToString(",")
        if (uiState.currentScanOp == ScanOp.UNKNOWN) {
            val snapType = when {
                selectedTypes.size == 1 -> selectedTypes.first()
                "INT" in selectedTypes -> "INT"
                "FLOAT" in selectedTypes -> "FLOAT"
                "OBSCURED_INT" in selectedTypes -> "OBSCURED_INT"
                "LONG" in selectedTypes -> "LONG"
                "DOUBLE" in selectedTypes -> "DOUBLE"
                else -> selectedTypes.first()
            }
            runScanWithRegions("scan $snapType all") { out ->
                val mbMatch = Regex("snapshot\\s+([0-9.]+)\\s+MB", RegexOption.IGNORE_CASE).find(out)
                val mbText = mbMatch?.groupValues?.get(1)?.let { "$it MB" } ?: "OK"
                uiState.scanResults = emptyList()
                uiState.changedResultPositions = emptySet()
                uiState.resultsCountText = "Snapshot $mbText ($snapType)"
                uiState.memoryEmptyText =
                    "Đã chụp snapshot $mbText ($snapType).\nVào game làm giá trị thay đổi (hoặc giữ nguyên),\nrồi chọn toán tử (!=, ==, >, <, =) và bấm Next Scan."
            }
            return
        }
        val v = uiState.scanValue.trim()
        if (v.isEmpty()) {
            logConsole("Nhập giá trị cần tìm")
            return
        }
        uiState.memoryEmptyText = "No matches found.\nEnter target value and tap Search."
        runScanWithRegions("scan $typesCsv $v") { refreshResults() }
    }

    private fun performNextScan() {
        if (isScanBusy) return
        val cmd = when (uiState.currentScanOp) {
            ScanOp.EXACT -> {
                val v = uiState.scanValue.trim()
                if (v.isEmpty()) {
                    logConsole("Nhập giá trị mới để lọc")
                    return
                }
                "next $v"
            }
            ScanOp.CHANGED -> "next --changed"
            ScanOp.UNCHANGED -> "next --unchanged"
            ScanOp.INCREASED -> "next --increased"
            ScanOp.DECREASED -> "next --decreased"
            ScanOp.UNKNOWN -> "next --changed"
        }
        isScanBusy = true
        var gotResponse = false
        uiState.resultsCountText = "Đang lọc..."
        runDaemonCommand(cmd, onFinish = {
            isScanBusy = false
            if (!gotResponse && uiState.resultsCountText == "Đang lọc...") {
                uiState.resultsCountText = "${uiState.scanResults.size} matches"
            }
        }) { out ->
            gotResponse = true
            if (out.startsWith("Chua co scan") ||
                out.startsWith("Loi so sanh") ||
                out.startsWith("Dang o dang snapshot")
            ) {
                uiState.resultsCountText = "Chưa có dữ liệu"
                logConsole(out.lines().firstOrNull() ?: out)
            } else {
                refreshResults()
            }
        }
    }

    private fun performResetScan() {
        runDaemonCommand("reset") {
            uiState.scanResults = emptyList()
            uiState.changedResultPositions = emptySet()
            uiState.resultsCountText = "0 matches"
            uiState.memoryEmptyText = "No matches found.\nEnter target value and tap Search."
        }
    }

    private fun copyResultsToEditor(onlySameCell: Boolean) {
        val items = uiState.scanResults
        if (items.isEmpty()) {
            logConsole("Chưa có kết quả tìm được để copy sang Editor")
            return
        }
        if (prefs.pid <= 0) {
            logConsole("Chưa kết nối PID")
            return
        }
        if (uiState.copySameCellBusy || uiState.copyAllBusy) return
        if (onlySameCell) {
            uiState.copySameCellBusy = true
        } else {
            uiState.copyAllBusy = true
        }

        val modeArg = if (onlySameCell) "same" else "all"
        serviceScope.launch {
            try {
                if (prefs.token.isBlank()) {
                    reconnectDaemon(forceRestart = false)
                }
                if (prefs.pid <= 0 || prefs.token.isBlank()) {
                    logConsole("Chưa kết nối được daemon cho PID ${prefs.pid}")
                    return@launch
                }

                var reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "freeze_copy_results $modeArg")
                var reconnected = false
                if (!reply.ok && (prefs.packageName.isNotBlank() || prefs.pid > 0)) {
                    if (reconnectDaemon(forceRestart = false)) {
                        reconnected = true
                        reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "freeze_copy_results $modeArg")
                    }
                }
                logConsole(reply.output)
                syncHeaderAndFields(reply.ok)

                if (!reply.ok) return@launch

                val out = reply.output.trim()
                val daemonDidSame = onlySameCell && out.startsWith("Da copy ") && out.contains("cung o nho")
                val daemonDidAll = !onlySameCell && out.startsWith("Da copy toan bo")
                val daemonNoSame = onlySameCell && out.startsWith("Khong co ket qua nao cung o nho")

                if (daemonNoSame) {
                    logConsole("Không có kết quả nào cùng ô nhớ (chỉ có ô nhớ lẻ — hãy dùng Copy toàn bộ)")
                    return@launch
                }

                if (daemonDidSame || daemonDidAll) {
                    refreshFreezeList()
                    return@launch
                }

                val toCopy: List<MemEntry> = if (onlySameCell) {
                    val counts = HashMap<String, Int>()
                    for (entry in items) {
                        val key = entry.addrHex.lowercase(Locale.US)
                        counts[key] = (counts[key] ?: 0) + 1
                    }
                    items.filter { (counts[it.addrHex.lowercase(Locale.US)] ?: 0) >= 2 }
                        .map { it.copy(typeName = it.typeName.ifBlank { prefs.selectedType }) }
                } else {
                    items.map { it.copy(typeName = it.typeName.ifBlank { prefs.selectedType }) }
                }

                if (onlySameCell && toCopy.isEmpty()) {
                    logConsole("Không có kết quả nào cùng ô nhớ (chỉ có ô nhớ lẻ — hãy dùng Copy toàn bộ)")
                    return@launch
                }

                if (onlySameCell && !reconnected && out.startsWith("Da copy ")) {
                    RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "freeze_clear")
                }

                for (entry in toCopy) {
                    val rawVal = entry.valueStr.trim().let {
                        if (it.isEmpty() || it == "?") "0" else it
                    }
                    RamDaemonClient.sendSocketCommand(
                        prefs.pid,
                        prefs.token,
                        "freeze_add ${entry.addrHex} ${entry.typeName} $rawVal"
                    )
                }
                refreshFreezeList()
            } finally {
                if (onlySameCell) {
                    uiState.copySameCellBusy = false
                } else {
                    uiState.copyAllBusy = false
                }
            }
        }
    }

    private fun performEditorDeleteAll() {
        val prevItems = uiState.editorEntries
        uiState.editorEntries = emptyList()
        uiState.changedEditorPositions = emptySet()
        uiState.editorCountText = "0 saved"
        SavedFreezeStore.clear(this, prefs.packageName)
        if (prefs.pid <= 0) return

        uiState.editorDeleteAllEnabled = false
        serviceScope.launch {
            try {
                if (prefs.token.isBlank()) {
                    reconnectDaemon(forceRestart = false)
                }
                if (prefs.pid > 0 && prefs.token.isNotBlank()) {
                    var reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "freeze_clear")
                    if (!reply.ok && reconnectDaemon(forceRestart = false)) {
                        reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "freeze_clear")
                    }
                    if (reply.output.startsWith("Lenh khong hop le")) {
                        for (entry in prevItems) {
                            val tArg = entry.typeName.trim()
                            val rmCmd = if (tArg.isNotEmpty()) "freeze_remove ${entry.addrHex} $tArg" else "freeze_remove ${entry.addrHex}"
                            RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, rmCmd)
                        }
                        RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "freeze_stop")
                    }
                }
                refreshFreezeList()
            } finally {
                uiState.editorDeleteAllEnabled = true
            }
        }
    }

    private fun refreshRegionSizesFromDaemon() {
        if (prefs.pid > 0 && prefs.token.isNotBlank()) {
            serviceScope.launch {
                val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "regions_info")
                if (reply.ok) {
                    uiState.cachedRegionSizes = RamDaemonClient.parseRegionSizes(reply.output)
                }
            }
        }
    }

    private fun renderSpeedUi() {
        uiState.speedHookSleep = prefs.speedHookSleep
        uiState.speedMiniHud = prefs.speedMiniHud
        uiState.speedBurstRate = prefs.speedBurstRate
        uiState.speedHoldTurbo = prefs.speedHoldTurbo
        updateSpeedTelemetryText()
    }

    private fun startHoldTurbo() {
        if (prefs.pid <= 0 || uiState.isHoldTurboActive) return
        uiState.isHoldTurboActive = true
        val burstRate = prefs.speedBurstRate.coerceIn(5.0, 500.0)
        val sleepFlag = if (prefs.speedHookSleep) 1 else 0
        val rateStr = String.format(Locale.US, "%.2f", burstRate).trimEnd('0').trimEnd('.')
        holdTurboJob?.cancel()
        holdTurboJob = serviceScope.launch {
            if (prefs.token.isBlank()) {
                reconnectDaemon(forceRestart = false)
            }
            if (!uiState.isHoldTurboActive || prefs.pid <= 0 || prefs.token.isBlank()) return@launch
            val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "speed_set $rateStr $sleepFlag")
            val parsed = RamDaemonClient.parseSpeedReply(reply.output)
            if (reply.ok && parsed != null && uiState.isHoldTurboActive) {
                lastSpeedStatus = parsed
                uiState.currentSpeedRate = parsed.rate
                renderSpeedUi()
            } else if (!reply.ok || parsed == null) {
                uiState.isHoldTurboActive = false
                val err = reply.output.trim().removePrefix("SPEED_ERR").trim()
                    .ifEmpty { "Chưa kích hoạt Speed Engine hoặc chưa gắn TimeScale" }
                lastSpeedError = err
                renderSpeedUi()
            }
        }
    }

    private fun stopHoldTurbo() {
        if (!uiState.isHoldTurboActive) return
        uiState.isHoldTurboActive = false
        holdTurboJob?.cancel()
        val sleepFlag = if (prefs.speedHookSleep) 1 else 0
        uiState.currentSpeedRate = 1.0
        renderSpeedUi()
        if (prefs.pid <= 0 || prefs.token.isBlank()) return
        holdTurboJob = serviceScope.launch {
            val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "speed_set 1 $sleepFlag")
            val parsed = RamDaemonClient.parseSpeedReply(reply.output)
            if (reply.ok && parsed != null) {
                lastSpeedStatus = parsed
                uiState.currentSpeedRate = parsed.rate
                renderSpeedUi()
            }
        }
    }

    private fun stepSpeedPreset(delta: Int) {
        var nearestIdx = 1
        var bestDist = Double.MAX_VALUE
        for (i in speedPresets.indices) {
            val d = abs(log10(uiState.currentSpeedRate.coerceIn(0.1, 500.0)) - log10(speedPresets[i]))
            if (d < bestDist) {
                bestDist = d
                nearestIdx = i
            }
        }
        val nextIdx = (nearestIdx + delta).coerceIn(0, speedPresets.lastIndex)
        applySpeedRate(speedPresets[nextIdx])
    }

    private fun formatCallsCount(count: Long): String {
        return when {
            count >= 1_000_000L -> String.format(Locale.US, "%.2fM", count / 1_000_000.0)
            count >= 10_000L -> String.format(Locale.US, "%.1fk", count / 1_000.0)
            else -> String.format(Locale.US, "%,d", count)
        }
    }

    private fun updateSpeedCallsRate(newStatus: SpeedStatus) {
        val now = System.currentTimeMillis()
        if (!newStatus.clockActive) {
            lastSpeedCallsSnapshot = 0L
            lastSpeedCallsTimeMs = 0L
            lastSpeedCallsPerSec = 0L
            return
        }
        if (lastSpeedCallsTimeMs > 0L && newStatus.callsCount >= lastSpeedCallsSnapshot) {
            val dtMs = now - lastSpeedCallsTimeMs
            if (dtMs >= 200L) {
                val delta = newStatus.callsCount - lastSpeedCallsSnapshot
                lastSpeedCallsPerSec = (delta * 1000L) / dtMs
                lastSpeedCallsSnapshot = newStatus.callsCount
                lastSpeedCallsTimeMs = now
            }
        } else {
            lastSpeedCallsSnapshot = newStatus.callsCount
            lastSpeedCallsTimeMs = now
            lastSpeedCallsPerSec = 0L
        }
    }

    private fun updateSpeedTelemetryText() {
        val st = lastSpeedStatus
        val engineParts = mutableListOf<String>()
        if (st.clockActive) {
            val callsFmt = formatCallsCount(st.callsCount)
            val ratePart = if (lastSpeedCallsPerSec > 0L) " (+${formatCallsCount(lastSpeedCallsPerSec)}/s)" else ""
            val hooksPart = if (st.hookedLibs > 0L || st.hookedSyms > 0L) {
                " · ${st.hookedLibs} libs/${st.hookedSyms} hooks"
            } else ""
            engineParts.add("● LIVE GOT: ON$hooksPart · $callsFmt calls$ratePart")
        }
        if (st.boundActive && st.boundAddr.isNotBlank()) {
            engineParts.add("TimeScale: ${st.boundAddr} (base ${st.boundBase})")
        }
        uiState.speedTelemetryText = if (engineParts.isNotEmpty()) {
            "⚡ ${engineParts.joinToString(" · ")}"
        } else if (lastSpeedError.isNotBlank()) {
            if (lastSpeedError == "Không thể tăng tốc") {
                "⚠ Không thể tăng tốc"
            } else {
                "⚠ Lỗi tiêm (PID ${if (prefs.pid > 0) prefs.pid else "----"}): $lastSpeedError"
            }
        } else {
            "Chưa kích hoạt cho PID ${if (prefs.pid > 0) prefs.pid else "----"} — tiêm trực tiếp (không restart) hoặc gắn TimeScale"
        }
    }

    private suspend fun refreshSpeedStatusSilent() {
        if (prefs.pid <= 0 || prefs.token.isBlank()) return
        val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "speed_status")
        if (!isMenuVisible || uiState.currentTabIndex != 3 || isSpeedBusy || uiState.isHoldTurboActive) return
        if (reply.ok) {
            val parsed = RamDaemonClient.parseSpeedReply(reply.output)
            if (parsed != null) {
                val stateChanged = (parsed.clockActive != lastSpeedStatus.clockActive) ||
                    (parsed.boundActive != lastSpeedStatus.boundActive) ||
                    (abs(parsed.rate - uiState.currentSpeedRate) > 0.01 && (parsed.clockActive || parsed.boundActive))
                lastSpeedStatus = parsed
                updateSpeedCallsRate(parsed)
                if (stateChanged) {
                    if (parsed.clockActive || parsed.boundActive) {
                        uiState.currentSpeedRate = parsed.rate
                    }
                    renderSpeedUi()
                } else {
                    updateSpeedTelemetryText()
                }
            }
        }
    }

    private fun refreshSpeedStatus() {
        if (prefs.pid <= 0 || prefs.token.isBlank()) {
            renderSpeedUi()
            return
        }
        serviceScope.launch {
            val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "speed_status")
            if (reply.ok) {
                val parsed = RamDaemonClient.parseSpeedReply(reply.output)
                if (parsed != null) {
                    lastSpeedStatus = parsed
                    updateSpeedCallsRate(parsed)
                    if (parsed.clockActive || parsed.boundActive) {
                        uiState.currentSpeedRate = parsed.rate
                    }
                    renderSpeedUi()
                }
            }
        }
    }

    private fun applySpeedRate(rate: Double) {
        val clamped = rate.coerceIn(0.05, 1000.0)
        if (prefs.pid <= 0) {
            logConsole("Chưa gắn tiến trình! Chọn app ở tab Apps.")
            if (isMenuVisible) selectMainTab(0)
            return
        }
        if (isSpeedBusy) return
        isSpeedBusy = true
        serviceScope.launch {
            try {
                if (prefs.token.isBlank()) {
                    reconnectDaemon(forceRestart = false)
                }
                if (prefs.pid <= 0 || prefs.token.isBlank()) {
                    lastSpeedError = "Chưa kết nối được daemon cho PID ${prefs.pid}"
                    renderSpeedUi()
                    return@launch
                }
                val sleepFlag = if (prefs.speedHookSleep) 1 else 0
                val rateStr = String.format(Locale.US, "%.4f", clamped).trimEnd('0').trimEnd('.')
                var reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "speed_set $rateStr $sleepFlag")
                if (!reply.ok && (prefs.packageName.isNotBlank() || prefs.pid > 0)) {
                    if (reconnectDaemon(forceRestart = false)) {
                        reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "speed_set $rateStr $sleepFlag")
                    }
                }
                logConsole(reply.output)
                val out = reply.output.trim()
                val parsed = RamDaemonClient.parseSpeedReply(out)
                if (reply.ok && parsed != null) {
                    lastSpeedStatus = parsed
                    lastSpeedError = ""
                    uiState.currentSpeedRate = parsed.rate
                    renderSpeedUi()
                } else {
                    val errText = out.removePrefix("SPEED_ERR").trim().ifEmpty { "Chưa kích hoạt Speed Engine" }
                    lastSpeedError = errText
                    renderSpeedUi()
                }
            } finally {
                isSpeedBusy = false
            }
        }
    }

    private fun performSpeedEnableWrap() {
        val pkg = prefs.packageName.trim()
        if (prefs.pid <= 0 && pkg.isEmpty()) {
            logConsole("Hãy chọn app/game ở tab Apps trước!")
            selectMainTab(0)
            return
        }
        uiState.speedInjectButtonsEnabled = false
        uiState.speedTelemetryText =
            "Đang tiêm nóng Speed Engine vào PID ${if (prefs.pid > 0) prefs.pid else "..."} (không restart)..."
        serviceScope.launch {
            try {
                if (prefs.pid <= 0 || prefs.token.isBlank()) {
                    reconnectDaemon(forceRestart = false)
                }
                if (prefs.pid <= 0 || prefs.token.isBlank()) {
                    lastSpeedError = "Chưa kết nối được daemon cho tiến trình mục tiêu"
                    renderSpeedUi()
                    return@launch
                }

                var res = RamDaemonClient.enableLiveSpeedhack(
                    context = this@FloatingOverlayService,
                    pid = prefs.pid,
                    token = prefs.token,
                    packageName = pkg,
                    useRoot = prefs.useRoot,
                    hookSleep = prefs.speedHookSleep
                )
                if (res.output.contains("Lenh khong hop le")) {
                    if (reconnectDaemon(forceRestart = true)) {
                        res = RamDaemonClient.enableLiveSpeedhack(
                            context = this@FloatingOverlayService,
                            pid = prefs.pid,
                            token = prefs.token,
                            packageName = pkg,
                            useRoot = prefs.useRoot,
                            hookSleep = prefs.speedHookSleep
                        )
                    }
                }
                logConsole(res.output)
                val parsed = RamDaemonClient.parseSpeedReply(res.output)
                if (res.ok && parsed != null && parsed.clockActive) {
                    lastSpeedStatus = parsed
                    lastSpeedError = ""
                    uiState.currentSpeedRate = parsed.rate
                    renderSpeedUi()
                } else {
                    val errMsg = res.output.trim().removePrefix("SPEED_ERR").trim()
                        .ifEmpty { "Không thể tăng tốc" }
                    lastSpeedError = errMsg
                    renderSpeedUi()
                }
            } finally {
                uiState.speedInjectButtonsEnabled = true
            }
        }
    }

    private fun performSpeedDisableWrap() {
        if (prefs.pid <= 0) {
            logConsole("Chưa chọn tiến trình để tắt Hook")
            return
        }
        uiState.speedInjectButtonsEnabled = false
        uiState.speedTelemetryText = "Đang tắt Speed Engine an toàn trên PID ${prefs.pid}..."
        serviceScope.launch {
            try {
                if (prefs.token.isBlank()) {
                    reconnectDaemon(forceRestart = false)
                }
                val res = RamDaemonClient.disableLiveSpeedhack(prefs.pid, prefs.token)
                logConsole(res.output)
                lastSpeedStatus = SpeedStatus()
                lastSpeedError = ""
                uiState.currentSpeedRate = 1.0
                uiState.speedBindAddrInput = ""
                renderSpeedUi()
            } finally {
                uiState.speedInjectButtonsEnabled = true
            }
        }
    }

    private fun performSpeedBindAddr() {
        val addr = uiState.speedBindAddrInput.trim()
        if (addr.isEmpty()) {
            lastSpeedError = "Nhập địa chỉ hex TimeScale (vd 0x7a123400)"
            renderSpeedUi()
            return
        }
        runDaemonCommand("speed_bind $addr f32") { out ->
            if (out.startsWith("SPEED_BIND_OK")) {
                lastSpeedError = ""
                refreshSpeedStatus()
            } else {
                lastSpeedError = out.removePrefix("SPEED_ERR").trim()
                renderSpeedUi()
            }
        }
    }

    private fun performSpeedBindFromEditor() {
        val first = uiState.editorEntries.firstOrNull()
        if (first == null) {
            lastSpeedError = "Tab Editor đang trống — hãy tìm và thêm ô nhớ TimeScale vào Editor trước"
            renderSpeedUi()
            return
        }
        val typeArg = first.typeName.ifBlank { "f32" }
        uiState.speedBindAddrInput = first.addrHex
        runDaemonCommand("speed_bind ${first.addrHex} $typeArg") { out ->
            if (out.startsWith("SPEED_BIND_OK")) {
                lastSpeedError = ""
                refreshSpeedStatus()
            } else {
                lastSpeedError = out.removePrefix("SPEED_ERR").trim()
                renderSpeedUi()
            }
        }
    }

    private fun openAddressActionSheet(entry: MemEntry) {
        selectedAddressForSheet = entry.addrHex
        selectedTypeForSheet = entry.typeName.ifBlank { prefs.selectedType }
        uiState.sheetTitle = entry.addrHex
        uiState.sheetSub = "Value: ${entry.valueStr} ($selectedTypeForSheet)"
        uiState.sheetNewValue = entry.valueStr
        uiState.sheetWriteButtonText = "Ghi $selectedTypeForSheet 1 lần (Write)"
        uiState.activeSheet = ActiveSheet.EDIT_SINGLE
    }

    private fun openBatchEditSheet(fromEditor: Boolean = false) {
        batchEditFromEditor = fromEditor
        val editorCount = uiState.editorEntries.size
        uiState.sheetTitle = "Edit All Values"
        uiState.sheetSub = if (fromEditor && editorCount > 0) {
            "Sửa $editorCount mục trong tab Editor"
        } else {
            "Sửa tối đa 150 kết quả tìm được"
        }
        uiState.activeSheet = ActiveSheet.BATCH_EDIT
    }

    private fun performSheetFreeze() {
        val addr = selectedAddressForSheet ?: return
        val newVal = uiState.sheetNewValue.trim()
        if (newVal.isEmpty()) return
        val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
        hideBuiltInKeyboard()
        uiState.activeSheet = ActiveSheet.NONE
        runDaemonCommand("freeze_add $addr $targetType $newVal") {
            runDaemonCommand("freeze_start") {
                refreshResults()
                refreshFreezeList()
            }
        }
    }

    private fun performSheetWatch() {
        val addr = selectedAddressForSheet ?: return
        val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
        hideBuiltInKeyboard()
        uiState.activeSheet = ActiveSheet.NONE
        runDaemonCommand("watch $targetType $addr") {
            startWatchPolling()
        }
    }

    private fun performSheetWrite() {
        val addr = selectedAddressForSheet ?: return
        val newVal = uiState.sheetNewValue.trim()
        if (newVal.isEmpty()) return
        val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
        hideBuiltInKeyboard()
        uiState.activeSheet = ActiveSheet.NONE
        runDaemonCommand("write $addr $targetType $newVal") {
            refreshResults()
        }
    }

    private fun performSheetCopyAddr() {
        val addr = selectedAddressForSheet ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ram_addr", addr))
        hideBuiltInKeyboard()
        uiState.activeSheet = ActiveSheet.NONE
    }

    private fun performApplyBatchEdit() {
        val newVal = uiState.batchEditValue.trim()
        if (newVal.isEmpty()) {
            uiState.sheetSub = "Nhập giá trị mới"
            return
        }
        hideBuiltInKeyboard()
        uiState.activeSheet = ActiveSheet.NONE
        val editorItems = uiState.editorEntries
        if (batchEditFromEditor && editorItems.isNotEmpty()) {
            runDaemonCommand("freeze_edit_all $newVal") { out ->
                if (out.startsWith("Lenh khong hop le")) {
                    serviceScope.launch {
                        for (entry in editorItems) {
                            val targetType = entry.typeName.ifBlank { prefs.selectedType }
                            RamDaemonClient.sendSocketCommand(
                                prefs.pid,
                                prefs.token,
                                "write ${entry.addrHex} $targetType $newVal"
                            )
                            RamDaemonClient.sendSocketCommand(
                                prefs.pid,
                                prefs.token,
                                "freeze_add ${entry.addrHex} $targetType $newVal"
                            )
                        }
                        refreshResults()
                        refreshFreezeList()
                    }
                } else {
                    refreshResults()
                    refreshFreezeList()
                }
            }
        } else {
            runDaemonCommand("write_first 150 $newVal") {
                refreshResults()
                refreshFreezeList()
            }
        }
    }

    private fun normalizeTypeForScan(raw: String): String {
        val trimmed = raw.trim()
        return when (trimmed.lowercase(Locale.US)) {
            "i8", "u8", "i16", "u16", "i32", "u32", "i64", "u64", "f32", "f64" -> trimmed.lowercase(Locale.US)
            "byte" -> "BYTE"
            "short" -> "SHORT"
            "f16", "float16", "half" -> "FLOAT16"
            "int", "dword" -> "INT"
            "long", "qword" -> "LONG"
            "float" -> "FLOAT"
            "double" -> "DOUBLE"
            "bigdouble", "f128" -> "BIGDOUBLE"
            "obscured_int", "oint" -> "OBSCURED_INT"
            "obscured_float", "ofloat" -> "OBSCURED_FLOAT"
            else -> trimmed.uppercase(Locale.US).ifEmpty { "INT" }
        }
    }

    private fun normalizeTypeForSheetCheckbox(raw: String): String {
        return when (raw.trim().lowercase(Locale.US)) {
            "i8", "u8", "byte" -> "BYTE"
            "i16", "u16", "short" -> "SHORT"
            "f16", "float16", "half" -> "FLOAT16"
            "i32", "u32", "int", "dword" -> "INT"
            "i64", "u64", "long", "qword" -> "LONG"
            "f32", "float" -> "FLOAT"
            "f64", "double" -> "DOUBLE"
            "bigdouble", "f128" -> "BIGDOUBLE"
            "obscured_int", "oint" -> "OBSCURED_INT"
            "obscured_float", "ofloat" -> "OBSCURED_FLOAT"
            else -> raw.trim().uppercase(Locale.US).ifEmpty { "INT" }
        }
    }

    private fun getSelectedDataTypesList(): List<String> {
        val list = prefs.selectedTypesCsv
            .split(",")
            .map { normalizeTypeForScan(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        return if (list.isEmpty()) listOf(normalizeTypeForScan(prefs.selectedType)) else list
    }

    private fun updateRegionAndTypeUi() {
        val types = getSelectedDataTypesList()
        uiState.selectedTypeLabel = when {
            types.size == 1 -> "Type: ${types[0]}"
            types.size == 2 -> "Type: ${types[0]}, ${types[1]}"
            else -> "Type: ${types.size}/10"
        }
    }

    private fun openDataTypesSheet() {
        val savedSet = getSelectedDataTypesList().map { normalizeTypeForSheetCheckbox(it) }.toSet()
        uiState.sheetTitle = "Select Data Types"
        uiState.sheetSub = "Chọn kiểu dữ liệu tìm kiếm"
        uiState.draftDataTypes = savedSet
        uiState.dataTypesSummaryText = "${savedSet.size} / 10 selected"
        uiState.activeSheet = ActiveSheet.DATA_TYPES
    }

    private fun autoResolveAndStart() {
        val pkg = prefs.packageName
        val explicitPid = prefs.pid
        serviceScope.launch {
            val res = RamDaemonClient.autoConnectByPackageOrPid(
                this@FloatingOverlayService,
                pkg,
                explicitPid,
                prefs.useRoot,
                knownToken = prefs.token
            )
            if (res.pid > 0 && res.ok) {
                prefs.pid = res.pid
                uiState.overlayPidInput = res.pid.toString()
            } else {
                prefs.pid = 0
                prefs.token = ""
                uiState.overlayPidInput = ""
                uiState.overlayTokenInput = ""
            }
            if (res.token.isNotBlank() && res.ok) {
                prefs.token = res.token
                uiState.overlayTokenInput = res.token
            } else {
                prefs.token = ""
                uiState.overlayTokenInput = ""
            }
            syncHeaderAndFields(res.ok)
            if (res.ok) {
                when {
                    uiState.currentTabIndex == 1 -> refreshResults()
                    uiState.currentTabIndex == 2 -> refreshFreezeList()
                    uiState.currentTabIndex == 3 -> refreshSpeedStatus()
                    uiState.currentTabIndex == 4 && !uiState.showingScanEngineSettings -> refreshRegionSizesFromDaemon()
                }
            } else {
                prefs.pid = 0
                prefs.token = ""
                uiState.overlayPidInput = ""
                uiState.overlayTokenInput = ""
            }
        }
    }

    private fun sameRowIdentity(oldList: List<MemEntry>, newList: List<MemEntry>): Boolean {
        if (oldList.size != newList.size) return false
        for (i in oldList.indices) {
            if (oldList[i].addrHex != newList[i].addrHex ||
                oldList[i].typeName != newList[i].typeName
            ) {
                return false
            }
        }
        return true
    }

    private fun computeChangedPositions(
        prevItems: List<MemEntry>,
        newItems: List<MemEntry>,
        highlightChanges: Boolean
    ): Set<Int> {
        if (!highlightChanges || !sameRowIdentity(prevItems, newItems)) return emptySet()
        return buildSet {
            for (i in newItems.indices) {
                if (prevItems[i].valueStr != newItems[i].valueStr) {
                    add(i)
                }
            }
        }
    }

    private fun applyResultsOutput(output: String, highlightChanges: Boolean) {
        if (output.startsWith("Dang o dang snapshot")) {
            val mbMatch = Regex("([0-9.]+)\\s+MB").find(output)
            val mbText = mbMatch?.groupValues?.get(1)?.let { "$it MB" } ?: "OK"
            uiState.scanResults = emptyList()
            uiState.changedResultPositions = emptySet()
            uiState.resultsCountText = "Snapshot $mbText"
            uiState.memoryEmptyText =
                "Đã chụp snapshot $mbText.\nVào game làm giá trị thay đổi (hoặc giữ nguyên),\nrồi chọn toán tử (!=, ==, >, <, =) và bấm Next Scan."
            return
        }
        val (items, summary) = RamDaemonClient.parseAddressValueLines(output)
        val changed = computeChangedPositions(uiState.scanResults, items, highlightChanges)
        uiState.scanResults = items
        uiState.changedResultPositions = changed
        if (items.isEmpty()) {
            uiState.memoryEmptyText = "No matches found.\nEnter target value and tap Search."
        }
        val totalMatch = Regex("-- tong\\s+(\\d+)").find(output)?.groupValues?.get(1)?.toLongOrNull()
        uiState.resultsCountText = when {
            totalMatch != null && totalMatch > items.size ->
                "${items.size} / $totalMatch matches"
            summary.isNotEmpty() ->
                "${items.size} matches · ${summary.replace("\n", " ")}"
            else ->
                "${items.size} matches"
        }
    }

    private fun refreshResults() {
        runDaemonCommand("results") { output ->
            applyResultsOutput(output, highlightChanges = false)
            updateLiveRefreshLoop()
        }
    }

    private suspend fun refreshResultsSilent() {
        val pid = prefs.pid
        val token = prefs.token
        if (pid <= 0 || token.isBlank()) return
        val reply = RamDaemonClient.sendSocketCommand(pid, token, "results")
        if (!reply.ok) return
        if (!isMenuVisible || uiState.currentTabIndex != 1 || isScanBusy || isResultsScrolling) return
        if (watchJob?.isActive == true) return
        applyResultsOutput(reply.output, highlightChanges = true)
    }

    private fun applyFreezeListOutput(output: String, highlightChanges: Boolean) {
        val (items, _) = RamDaemonClient.parseAddressValueLines(output)
        val changed = computeChangedPositions(uiState.editorEntries, items, highlightChanges)
        uiState.editorEntries = items
        uiState.changedEditorPositions = changed
        uiState.editorCountText = "${items.size} saved"
    }

    private fun refreshFreezeList() {
        runDaemonCommand("freeze_list") { output ->
            applyFreezeListOutput(output, highlightChanges = false)
            updateLiveRefreshLoop()
        }
    }

    private suspend fun refreshFreezeListSilent() {
        val pid = prefs.pid
        val token = prefs.token
        if (pid <= 0 || token.isBlank()) return
        val reply = RamDaemonClient.sendSocketCommand(pid, token, "freeze_list")
        if (!reply.ok) return
        if (!isMenuVisible || uiState.currentTabIndex != 2 || isScanBusy || isEditorScrolling) return
        applyFreezeListOutput(reply.output, highlightChanges = true)
    }

    private suspend fun reconnectDaemon(forceRestart: Boolean = false): Boolean {
        val res = RamDaemonClient.autoConnectByPackageOrPid(
            this@FloatingOverlayService,
            prefs.packageName,
            prefs.pid,
            prefs.useRoot,
            forceRestart = forceRestart,
            knownToken = prefs.token
        )
        if (res.pid > 0) {
            prefs.pid = res.pid
            uiState.overlayPidInput = res.pid.toString()
        }
        if (res.token.isNotBlank()) {
            prefs.token = res.token
            uiState.overlayTokenInput = res.token
        }
        syncHeaderAndFields(res.ok)
        return res.ok
    }

    private fun runScanWithRegions(scanCommand: String, onSuccess: ((String) -> Unit)? = null) {
        if (prefs.pid <= 0) {
            if (prefs.packageName.isNotBlank()) {
                autoResolveAndStart()
                return
            }
            selectMainTab(0)
            return
        }
        if (isScanBusy) return
        isScanBusy = true
        uiState.resultsCountText = "Đang quét..."
        serviceScope.launch {
            try {
                val sessionKey = "${prefs.pid}:${prefs.token}"
                val mask = prefs.selectedRegionMask
                val needRegionsSync = lastSyncedRegionMask != mask || lastSyncedSessionKey != sessionKey
                var setRegReply = if (needRegionsSync) {
                    RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "set_regions $mask")
                } else {
                    DaemonReply(true, "")
                }
                var reply = if (setRegReply.ok) {
                    if (needRegionsSync) {
                        lastSyncedRegionMask = mask
                        lastSyncedSessionKey = sessionKey
                    }
                    RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, scanCommand)
                } else {
                    setRegReply
                }

                val needsUpgrade = setRegReply.output.startsWith("Lenh khong hop le") ||
                    reply.output.startsWith("Type khong hop le")
                val disconnected = !setRegReply.ok || !reply.ok

                if (needsUpgrade || disconnected) {
                    lastSyncedRegionMask = null
                    if (reconnectDaemon(forceRestart = needsUpgrade)) {
                        setRegReply = RamDaemonClient.sendSocketCommand(
                            prefs.pid,
                            prefs.token,
                            "set_regions ${prefs.selectedRegionMask}"
                        )
                        if (setRegReply.ok) {
                            lastSyncedRegionMask = prefs.selectedRegionMask
                            lastSyncedSessionKey = "${prefs.pid}:${prefs.token}"
                        }
                        reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, scanCommand)
                    }
                }

                syncHeaderAndFields(reply.ok)
                val scanFailed = !reply.ok ||
                    reply.output.startsWith("Scan loi") ||
                    reply.output.startsWith("Type khong hop le")
                if (!scanFailed) {
                    onSuccess?.invoke(reply.output)
                } else {
                    uiState.resultsCountText = "Scan lỗi"
                }
            } finally {
                isScanBusy = false
            }
        }
    }

    private fun runDaemonCommand(
        command: String,
        onFinish: (() -> Unit)? = null,
        onSuccess: ((String) -> Unit)? = null
    ) {
        if (prefs.pid <= 0) {
            onFinish?.invoke()
            if (prefs.packageName.isNotBlank()) {
                autoResolveAndStart()
                return
            }
            return
        }
        serviceScope.launch {
            try {
                val prevPid = prefs.pid
                val prevToken = prefs.token
                var reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, command)
                if (!reply.ok && (prefs.packageName.isNotBlank() || prefs.pid > 0)) {
                    if (reconnectDaemon(forceRestart = false)) {
                        val sameDaemon = (prefs.pid == prevPid && prefs.token == prevToken)
                        val cmdTrim = command.trim()
                        val statefulCmd = cmdTrim.startsWith("next") ||
                            cmdTrim == "results" ||
                            cmdTrim == "undo" ||
                            cmdTrim.startsWith("write_first")
                        if (statefulCmd && !sameDaemon) {
                            return@launch
                        }
                        reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, command)
                    }
                }
                syncHeaderAndFields(reply.ok)
                if (reply.ok) {
                    onSuccess?.invoke(reply.output)
                }
            } finally {
                onFinish?.invoke()
            }
        }
    }

    private fun resolveAttachedAppLabelAndIconAsync(pkg: String) {
        if (cachedAttachedPkg == pkg || resolvingAttachedPkg == pkg) return
        resolvingAttachedPkg = pkg
        val normalized = pkg.trim().substringBefore(':').substringBefore(' ')
        serviceScope.launch {
            val pair = withContext(Dispatchers.IO) {
                try {
                    val info = try {
                        packageManager.getApplicationInfo(normalized, 0)
                    } catch (_: Exception) {
                        val installed = packageManager.getInstalledApplications(0)
                        var best: android.content.pm.ApplicationInfo? = null
                        for (app in installed) {
                            val p = app.packageName
                            if (normalized == p || normalized.startsWith("$p:") || normalized.startsWith("$p.")) {
                                if (best == null || p.length > best.packageName.length) best = app
                            }
                        }
                        best ?: throw IllegalArgumentException("Application not found: $normalized")
                    }
                    packageManager.getApplicationLabel(info).toString() to packageManager.getApplicationIcon(info)
                } catch (_: Exception) {
                    normalized.substringAfterLast('.') to null
                }
            }
            cachedAttachedPkg = pkg
            cachedAttachedLabel = pair.first
            cachedAttachedIcon = pair.second
            if (resolvingAttachedPkg == pkg) {
                resolvingAttachedPkg = null
            }
            if (prefs.pid > 0 && prefs.packageName == pkg) {
                uiState.attachedTitle = pair.first
                uiState.attachedIcon = pair.second
            }
        }
    }

    private fun syncHeaderAndFields(connected: Boolean? = null) {
        if (connected != null) {
            uiState.isConnected = connected
        }
        uiState.headerPidText = if (prefs.pid > 0) "PID: ${prefs.pid}" else "PID: ----"
        if (prefs.pid > 0 && prefs.packageName.isNotBlank()) {
            val pkg = prefs.packageName
            if (cachedAttachedPkg == pkg) {
                uiState.attachedTitle = cachedAttachedLabel
                uiState.attachedIcon = cachedAttachedIcon
            } else {
                val quickName = pkg.trim().substringBefore(':').substringBefore(' ').substringAfterLast('.')
                uiState.attachedTitle = quickName.ifEmpty { pkg }
                uiState.attachedIcon = null
                resolveAttachedAppLabelAndIconAsync(pkg)
            }
        } else {
            uiState.attachedTitle = if (prefs.pid > 0) "Attached Target" else "No Target Attached"
            uiState.attachedIcon = null
        }
        uiState.attachedPidBadge = if (prefs.pid > 0) "PID ${prefs.pid}" else "NONE"

        if (uiState.overlayPackageInput.isBlank() && prefs.packageName.isNotBlank()) {
            uiState.overlayPackageInput = prefs.packageName
        }
        if (uiState.overlayPidInput.isBlank() && prefs.pid > 0) {
            uiState.overlayPidInput = prefs.pid.toString()
        }
        if (uiState.overlayTokenInput.isBlank() && prefs.token.isNotBlank()) {
            uiState.overlayTokenInput = prefs.token
        }
        uiState.antiDetectMenu = prefs.antiDetectMenu
        uiState.liveAutoRefresh = prefs.liveAutoRefresh
        uiState.useBuiltInKeyboard = prefs.useBuiltInKeyboard
        uiState.bubbleSizeDp = prefs.bubbleSizeDp
        uiState.selectedRegionMask = prefs.selectedRegionMask and 0x1FF
        updateRegionAndTypeUi()
        renderSpeedUi()
    }

    private fun applyAccessibilityStealth(root: View, enabled: Boolean) {
        root.importantForAccessibility = if (enabled) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            root.setAccessibilityDataSensitive(
                if (enabled) View.ACCESSIBILITY_DATA_SENSITIVE_YES
                else View.ACCESSIBILITY_DATA_SENSITIVE_AUTO
            )
        }
    }

    private fun applyStealthToBubbleParams(menuIsOpen: Boolean = isMenuVisible) {
        if (!::bubbleParams.isInitialized) return
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        if (menuIsOpen) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        bubbleParams.flags = flags
        bubbleParams.dimAmount = 0f
        bubbleParams.windowAnimations = 0
        bubbleParams.setTitle("sys_ui_orb_$stealthWindowTokenSuffix")
    }

    private fun applyStealthToMenuParams(allowKeyboardFocus: Boolean = false) {
        if (!::menuParams.isInitialized) return
        val forceNoImeFocus = prefs.useBuiltInKeyboard || !allowKeyboardFocus
        isMenuKeyboardFocused = !forceNoImeFocus
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (forceNoImeFocus && prefs.useBuiltInKeyboard) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        menuParams.flags = flags
        menuParams.dimAmount = 0f
        menuParams.windowAnimations = 0
        menuParams.setTitle("sys_ui_panel_$stealthWindowTokenSuffix")
    }

    private fun applyStealthProtection() {
        val enabled = prefs.antiDetectMenu
        if (::bubbleComposeView.isInitialized) {
            applyAccessibilityStealth(bubbleComposeView, enabled)
            applyStealthToBubbleParams(isMenuVisible)
            updateBubbleWindowLayout()
        }
        val mv = menuComposeView
        if (mv != null && ::menuParams.isInitialized) {
            applyAccessibilityStealth(mv, enabled)
            applyStealthToMenuParams(allowKeyboardFocus = false)
            if (mv.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(mv, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun enableMenuKeyboardFocus() {
        if (prefs.useBuiltInKeyboard || !::menuParams.isInitialized) return
        val mv = menuComposeView ?: return
        if (!isMenuKeyboardFocused) {
            applyStealthToMenuParams(allowKeyboardFocus = true)
            if (mv.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(mv, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun restoreMenuNoFocus() {
        val mv = menuComposeView ?: return
        if (!::menuParams.isInitialized) return
        val focused = mv.findFocus()
        if (focused != null) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(focused.windowToken, 0)
            focused.clearFocus()
        }
        if (isMenuKeyboardFocused || (prefs.useBuiltInKeyboard && (menuParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0)) {
            applyStealthToMenuParams(allowKeyboardFocus = false)
            if (mv.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(mv, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun preferredKbModeForField(field: KbFieldId): KbMode {
        return when (field) {
            KbFieldId.OVERLAY_TOKEN, KbFieldId.SPEED_BIND_ADDR -> KbMode.HEX
            KbFieldId.PROCESS_SEARCH, KbFieldId.OVERLAY_PACKAGE, KbFieldId.CUSTOM_REGION_FILTER -> KbMode.ABC
            else -> KbMode.NUM
        }
    }

    private fun openBuiltInKeyboard(field: KbFieldId) {
        restoreMenuNoFocus()
        val switchingTarget = uiState.activeKbField != field
        uiState.activeKbField = field
        if (switchingTarget || !uiState.kbVisible) {
            uiState.activeKbMode = preferredKbModeForField(field)
            uiState.kbShiftEnabled = false
        }
        val text = uiState.getFieldText(field)
        if (switchingTarget || uiState.kbCursor < 0 || uiState.kbCursor > text.length) {
            uiState.kbCursor = text.length
        }
        uiState.kbVisible = true
    }

    private fun hideBuiltInKeyboard() {
        uiState.kbVisible = false
        uiState.activeKbField = null
    }

    private fun moveKbCursor(delta: Int) {
        val field = uiState.activeKbField ?: return
        val len = uiState.getFieldText(field).length
        val current = uiState.kbCursor.coerceIn(0, len)
        uiState.kbCursor = (current + delta).coerceIn(0, len)
    }

    private fun handleKbAction(action: String) {
        val field = uiState.activeKbField ?: return
        val cur = uiState.getFieldText(field)
        val cursor = uiState.kbCursor.coerceIn(0, cur.length)

        when (action) {
            "SHIFT" -> {
                uiState.kbShiftEnabled = !uiState.kbShiftEnabled
                return
            }
            "CLR" -> {
                uiState.setFieldText(field, "")
                uiState.kbCursor = 0
            }
            "BACKSPACE" -> {
                if (cursor > 0) {
                    val next = cur.removeRange(cursor - 1, cursor)
                    uiState.setFieldText(field, next)
                    uiState.kbCursor = cursor - 1
                }
            }
            "SIGN" -> {
                if (cur.startsWith("-")) {
                    uiState.setFieldText(field, cur.substring(1))
                    uiState.kbCursor = (cursor - 1).coerceAtLeast(0)
                } else {
                    uiState.setFieldText(field, "-$cur")
                    uiState.kbCursor = (cursor + 1).coerceAtMost(cur.length + 1)
                }
            }
            "ENTER", "OK" -> {
                hideBuiltInKeyboard()
                return
            }
            "SPACE" -> {
                val next = cur.substring(0, cursor) + " " + cur.substring(cursor)
                uiState.setFieldText(field, next)
                uiState.kbCursor = cursor + 1
            }
            else -> {
                val next = cur.substring(0, cursor) + action + cur.substring(cursor)
                uiState.setFieldText(field, next)
                uiState.kbCursor = cursor + action.length
            }
        }
    }

    private fun logConsole(@Suppress("UNUSED_PARAMETER") msg: String) {
        // Tab Scripts/Console đã được gỡ bỏ theo yêu cầu.
    }
}
