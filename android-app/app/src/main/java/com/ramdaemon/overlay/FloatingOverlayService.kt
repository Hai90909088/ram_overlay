package com.ramdaemon.overlay

import android.annotation.SuppressLint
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
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.ramdaemon.overlay.ui.overlay.OverlayBubbleContent
import com.ramdaemon.overlay.ui.overlay.OverlayLifecycleOwner
import com.ramdaemon.overlay.ui.overlay.OverlayMenuCallbacks
import com.ramdaemon.overlay.ui.overlay.OverlayMenuContent
import com.ramdaemon.overlay.ui.overlay.OverlayUiState
import com.ramdaemon.overlay.ui.overlay.ProcessFilterMode
import com.ramdaemon.overlay.ui.theme.RamDaemonTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.log10

class FloatingOverlayService : Service(), OverlayMenuCallbacks {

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
    private val overlayLifecycleOwner = OverlayLifecycleOwner()

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: AppPrefs

    private var bubbleComposeView: ComposeView? = null
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private var dragStartBubbleX = 0
    private var dragStartBubbleY = 0
    private var dragInitialRawX = 0f
    private var dragInitialRawY = 0f
    private var dragMoved = false
    private var touchSlop = 16

    private var menuComposeView: ComposeView? = null
    private lateinit var menuParams: WindowManager.LayoutParams

    private val uiState = MutableStateFlow(OverlayUiState())

    private var isMenuVisible = false
    private val stealthWindowTokenSuffix = UUID.randomUUID().toString().replace("-", "").take(8)
    private var isMenuKeyboardFocused = false

    private var currentTabIndex: Int = 1
    private var isConnected: Boolean? = null
    private var currentScanOp: ScanOp = ScanOp.EXACT
    private var allProcesses: List<UserAppItem> = emptyList()
    private var scanResults: List<MemEntry> = emptyList()
    private var editorEntries: List<MemEntry> = emptyList()

    private var showingScanEngineSettings: Boolean = false
    private var cachedRegionSizes: Map<String, Long> = emptyMap()

    private var activeSheet: ActiveSheet = ActiveSheet.NONE
    private var selectedAddressForSheet: String? = null
    private var selectedTypeForSheet: String = "INT"
    private var batchEditFromEditor = false
    private var draftDataTypes: MutableSet<String> = mutableSetOf("INT")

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
    private var autoResolveJob: Job? = null
    private var selectionGeneration: Long = 0L
    private var isResultsScrolling = false
    private var isEditorScrolling = false
    private var lastProcessesLoadMs = 0L
    private var lastResultsFetchMs = 0L
    private var lastFreezeFetchMs = 0L
    private var lastSpeedFetchMs = 0L
    private var lastRegionsFetchMs = 0L
    private var lastVersionCheckMs = 0L

    private val speedPresets = doubleArrayOf(0.1, 1.0, 3.0, 5.0, 10.0, 50.0, 500.0)
    private var currentSpeedRate: Double = 1.0
    private var lastSpeedStatus: SpeedStatus = SpeedStatus()
    private var lastSpeedError: String = ""
    private var lastSpeedCallsSnapshot: Long = 0L
    private var lastSpeedCallsTimeMs: Long = 0L
    private var lastSpeedCallsPerSec: Long = 0L
    private var isSpeedBusy = false
    private var isSpeedInjectBusy = false
    private var isHoldTurboActive = false
    private var holdTurboJob: Job? = null
    private var copySameCellBusy = false
    private var copyAllBusy = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_UPDATE_BUBBLE_SIZE && ::prefs.isInitialized) {
            uiState.update { it.copy(bubbleSizeDp = prefs.bubbleSizeDp.coerceIn(44, 112)) }
            updateBubbleWindowLayout()
        } else if (intent?.action == ACTION_UPDATE_STEALTH && ::prefs.isInitialized) {
            uiState.update { it.copy(antiDetectMenu = prefs.antiDetectMenu) }
            applyStealthProtection()
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        prefs.lastOverlayError = ""
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        overlayLifecycleOwner.onCreate()

        uiState.update {
            it.copy(
                bubbleSizeDp = prefs.bubbleSizeDp.coerceIn(44, 112),
                speedMiniHud = prefs.speedMiniHud,
                speedHoldTurbo = prefs.speedHoldTurbo,
                speedBurstRate = prefs.speedBurstRate,
                speedHookSleep = prefs.speedHookSleep,
                selectedRegionMask = prefs.selectedRegionMask and 0x1FF,
                overlayPackage = prefs.packageName,
                overlayPid = if (prefs.pid > 0) prefs.pid.toString() else "",
                overlayToken = prefs.token,
                attachedPid = prefs.pid,
                attachedPackage = prefs.packageName,
                antiDetectMenu = prefs.antiDetectMenu,
                liveAutoRefresh = prefs.liveAutoRefresh,
                useBuiltInKeyboard = prefs.useBuiltInKeyboard,
                selectedTypeLabel = computeSelectedTypeLabel()
            )
        }

        try {
            RamDaemonClient.getWorkDir(this)
            setupBubble()
            isRunning = true
            mainHandler.post {
                if (isRunning && menuComposeView == null) {
                    runCatching { ensureMenuWindowPrepared(initiallyHidden = true) }
                }
            }
        } catch (t: Throwable) {
            isRunning = false
            val msg = "${t.javaClass.simpleName}: ${t.message ?: "Không thể bật nút nổi"}"
            prefs.lastOverlayError = msg
            stopSelf()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        stopLiveRefreshLoop()
        watchJob?.cancel()
        holdTurboJob?.cancel()
        processesLoadJob?.cancel()
        autoResolveJob?.cancel()
        serviceScope.cancel()
        destroyMenuView()
        try {
            val bv = bubbleComposeView
            bubbleComposeView = null
            if (bv != null && bv.isAttachedToWindow) {
                windowManager.removeView(bv)
            }
        } catch (_: Exception) {
        }
        overlayLifecycleOwner.onDestroy()
    }

    private fun attachViewTreeOwners(view: View) {
        view.setViewTreeLifecycleOwner(overlayLifecycleOwner)
        view.setViewTreeSavedStateRegistryOwner(overlayLifecycleOwner)
        view.setViewTreeViewModelStoreOwner(overlayLifecycleOwner)
    }

    private fun setupBubble() {
        val view = ComposeView(this).apply {
            attachViewTreeOwners(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides overlayLifecycleOwner) {
                    val state by uiState.collectAsStateWithLifecycle(lifecycleOwner = overlayLifecycleOwner)
                    RamDaemonTheme {
                    OverlayBubbleContent(
                        state = state,
                        onOrbDown = { rawX, rawY ->
                            dragStartBubbleX = bubbleParams.x
                            dragStartBubbleY = bubbleParams.y
                            dragInitialRawX = rawX
                            dragInitialRawY = rawY
                            dragMoved = false
                        },
                        onOrbMove = { rawX, rawY ->
                            val dx = (rawX - dragInitialRawX).toInt()
                            val dy = (rawY - dragInitialRawY).toInt()
                            if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                                dragMoved = true
                            }
                            if (dragMoved) {
                                val screenW = resources.displayMetrics.widthPixels
                                val screenH = resources.displayMetrics.heightPixels
                                val bubbleW = width.takeIf { it > 0 } ?: dpToPx(prefs.bubbleSizeDp)
                                val bubbleH = height.takeIf { it > 0 } ?: dpToPx(prefs.bubbleSizeDp)
                                bubbleParams.x = (dragStartBubbleX + dx).coerceIn(0, (screenW - bubbleW).coerceAtLeast(0))
                                bubbleParams.y = (dragStartBubbleY + dy).coerceIn(0, (screenH - bubbleH).coerceAtLeast(0))
                                updateBubbleWindowLayout()
                            }
                        },
                        onOrbUp = {
                            if (dragMoved) {
                                prefs.bubbleX = bubbleParams.x
                                prefs.bubbleY = bubbleParams.y
                            } else {
                                showMenu()
                            }
                        },
                        onStepSpeedDown = { stepSpeedPreset(-1) },
                        onStepSpeedUp = { stepSpeedPreset(+1) },
                        onResetSpeed1x = { applySpeedRate(1.0) },
                        onOpenSpeedTab = {
                            showMenu()
                            onSelectTab(3)
                        },
                        onStartHoldTurbo = { startHoldTurbo() },
                        onStopHoldTurbo = { stopHoldTurbo() }
                    )
                }
                }
            }
        }
        bubbleComposeView = view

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
        applyAccessibilityStealth(view, prefs.antiDetectMenu)
        windowManager.addView(view, bubbleParams)
    }

    private fun dpToPx(dp: Int): Int {
        val clamped = dp.coerceIn(44, 112)
        return (clamped * resources.displayMetrics.density).toInt()
    }

    private fun updateBubbleWindowLayout() {
        val bv = bubbleComposeView ?: return
        if (!::bubbleParams.isInitialized) return
        if (bv.isAttachedToWindow) {
            try {
                windowManager.updateViewLayout(bv, bubbleParams)
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createFreshMenuView(): ComposeView {
        val view = ComposeView(this).apply {
            attachViewTreeOwners(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    restoreMenuNoFocus()
                }
                false
            }
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides overlayLifecycleOwner) {
                    val state by uiState.collectAsStateWithLifecycle(lifecycleOwner = overlayLifecycleOwner)
                    val previewText = state.activeKbField?.let { getFieldText(state, it) }.orEmpty()
                    RamDaemonTheme {
                        OverlayMenuContent(
                            state = state,
                            callbacks = this@FloatingOverlayService,
                            kbPreviewText = previewText
                        )
                    }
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

        applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = true)
        applyAccessibilityStealth(view, prefs.antiDetectMenu)
        return view
    }

    private fun ensureMenuWindowPrepared(initiallyHidden: Boolean): ComposeView {
        val existing = menuComposeView
        if (existing != null) {
            if (!existing.isAttachedToWindow) {
                applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = initiallyHidden)
                applyAccessibilityStealth(existing, prefs.antiDetectMenu)
                existing.visibility = if (initiallyHidden) View.INVISIBLE else View.VISIBLE
                windowManager.addView(existing, menuParams)
            }
            return existing
        }
        val v = createFreshMenuView()
        menuComposeView = v
        v.visibility = if (initiallyHidden) View.INVISIBLE else View.VISIBLE
        applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = initiallyHidden)
        applyAccessibilityStealth(v, prefs.antiDetectMenu)
        windowManager.addView(v, menuParams)
        return v
    }

    private fun destroyMenuView() {
        val v = menuComposeView
        menuComposeView = null
        if (v != null && v.isAttachedToWindow) {
            try {
                windowManager.removeView(v)
            } catch (_: Exception) {
            }
        }
    }

    private fun showMenu() {
        if (isMenuVisible) return
        try {
            val wasPrepared = menuComposeView?.isAttachedToWindow == true
            val v = ensureMenuWindowPrepared(initiallyHidden = false)
            isMenuVisible = true
            if (wasPrepared) {
                applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = false)
                v.visibility = View.VISIBLE
                windowManager.updateViewLayout(v, menuParams)
            }

            // Hide bubble visually right away without blocking menu frame with a second WindowManager IPC
            bubbleComposeView?.visibility = View.INVISIBLE
        } catch (t: Throwable) {
            isMenuVisible = false
            destroyMenuView()
            applyStealthToBubbleParams(menuIsOpen = false)
            bubbleComposeView?.visibility = View.VISIBLE
            updateBubbleWindowLayout()
            val msg = "Không mở được menu nổi: ${t.javaClass.simpleName}: ${t.message}"
            prefs.lastOverlayError = msg
            return
        }

        mainHandler.post {
            if (!isRunning || !isMenuVisible) return@post
            applyStealthToBubbleParams(menuIsOpen = true)
            updateBubbleWindowLayout()
            syncMenuVisibleUi()

            val now = SystemClock.elapsedRealtime()
            if (currentTabIndex == 0 && (allProcesses.isEmpty() || now - lastProcessesLoadMs > 15_000L)) {
                loadProcessesList()
            }
            updateLiveRefreshLoop()

            if (prefs.packageName.isNotBlank() && (prefs.pid <= 0 || prefs.token.isBlank())) {
                autoResolveAndStart()
            } else if (prefs.pid > 0 && prefs.token.isNotBlank() && now - lastVersionCheckMs > 5_000L) {
                lastVersionCheckMs = now
                val gen = selectionGeneration
                val checkPid = prefs.pid
                val checkToken = prefs.token
                serviceScope.launch {
                    val ver = RamDaemonClient.sendSocketCommand(checkPid, checkToken, "version")
                    if (gen != selectionGeneration || !isRunning) return@launch
                    if (!ver.ok || !RamDaemonClient.isValidDaemonVersion(ver.output)) {
                        lastVersionCheckMs = 0L
                        autoResolveAndStart()
                    } else {
                        syncHeaderAndFields(true)
                        val innerNow = SystemClock.elapsedRealtime()
                        when (currentTabIndex) {
                            1 -> if (scanResults.isEmpty() || innerNow - lastResultsFetchMs > 5_000L) refreshResults()
                            2 -> if (editorEntries.isEmpty() || innerNow - lastFreezeFetchMs > 5_000L) refreshFreezeList()
                            3 -> if (innerNow - lastSpeedFetchMs > 5_000L) refreshSpeedStatus()
                        }
                        updateLiveRefreshLoop()
                    }
                }
            }
        }
    }

    private fun hideMenu() {
        if (!isMenuVisible) return
        stopLiveRefreshLoop()
        restoreMenuNoFocus(skipLayoutUpdate = true)
        isMenuVisible = false
        activeSheet = ActiveSheet.NONE

        uiState.update { st ->
            if (!st.isMenuVisible && !st.kbVisible && st.activeKbField == null &&
                !st.showOperatorPicker && st.activeSheet == ActiveSheet.NONE
            ) {
                st
            } else {
                st.copy(
                    isMenuVisible = false,
                    kbVisible = false,
                    activeKbField = null,
                    showOperatorPicker = false,
                    activeSheet = ActiveSheet.NONE
                )
            }
        }

        applyStealthToBubbleParams(menuIsOpen = false)
        bubbleComposeView?.visibility = View.VISIBLE
        updateBubbleWindowLayout()

        menuComposeView?.let { v ->
            v.visibility = View.INVISIBLE
            applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = true)
            if (v.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(v, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    // --- OverlayMenuCallbacks ---

    override fun onMinimize() = hideMenu()

    override fun onSelectTab(index: Int) {
        if (currentTabIndex == 1 && index != 1) isResultsScrolling = false
        if (currentTabIndex == 2 && index != 2) isEditorScrolling = false
        currentTabIndex = index
        uiState.update {
            it.copy(
                currentTabIndex = index,
                kbVisible = false,
                activeKbField = null
            )
        }
        val now = SystemClock.elapsedRealtime()
        when (index) {
            0 -> if (allProcesses.isEmpty() || now - lastProcessesLoadMs > 15_000L) {
                loadProcessesList()
            }
            1 -> if (prefs.pid > 0 && prefs.token.isNotBlank() &&
                (scanResults.isEmpty() || now - lastResultsFetchMs > 5_000L)
            ) {
                refreshResults()
            }
            2 -> if (prefs.pid > 0 && prefs.token.isNotBlank() &&
                (editorEntries.isEmpty() || now - lastFreezeFetchMs > 5_000L)
            ) {
                refreshFreezeList()
            }
            3 -> if (prefs.pid > 0 && prefs.token.isNotBlank()) {
                if (now - lastSpeedFetchMs > 5_000L) refreshSpeedStatus() else refreshSpeedUiState()
            } else {
                refreshSpeedUiState()
            }
            4 -> if (!showingScanEngineSettings &&
                (cachedRegionSizes.isEmpty() || now - lastRegionsFetchMs > 15_000L)
            ) {
                refreshRegionSizesFromDaemon()
            }
        }
        updateLiveRefreshLoop()
    }

    override fun onRestoreNoFocus() = restoreMenuNoFocus(skipLayoutUpdate = false)

    override fun onRequestSystemFocus() = enableMenuKeyboardFocus()

    override fun onOpenBuiltInKeyboard(fieldId: KbFieldId) {
        restoreMenuNoFocus()
        val curState = uiState.value
        val switchingTarget = curState.activeKbField != fieldId
        val nextMode = if (switchingTarget || !curState.kbVisible) {
            preferredModeForField(fieldId)
        } else {
            curState.kbMode
        }
        val text = getFieldText(curState, fieldId)
        val nextCursor = if (switchingTarget || curState.kbCursor < 0 || curState.kbCursor > text.length) {
            text.length
        } else {
            curState.kbCursor
        }
        uiState.update {
            it.copy(
                kbVisible = true,
                activeKbField = fieldId,
                kbMode = nextMode,
                kbShiftEnabled = if (switchingTarget || !curState.kbVisible) false else it.kbShiftEnabled,
                kbCursor = nextCursor
            )
        }
    }

    override fun onKbMoveCursor(delta: Int) {
        val st = uiState.value
        val field = st.activeKbField ?: return
        val len = getFieldText(st, field).length
        val next = (st.kbCursor.coerceIn(0, len) + delta).coerceIn(0, len)
        uiState.update { it.copy(kbCursor = next) }
    }

    override fun onKbSelectMode(mode: KbMode) {
        uiState.update { it.copy(kbMode = mode) }
    }

    override fun onKbKeyAction(action: String) {
        val st = uiState.value
        val field = st.activeKbField ?: return
        val cur = getFieldText(st, field)
        val cursor = st.kbCursor.coerceIn(0, cur.length)

        when (action) {
            "SHIFT" -> {
                uiState.update { it.copy(kbShiftEnabled = !it.kbShiftEnabled) }
            }
            "CLR" -> {
                updateFieldTextAndCursor(field, "", 0)
            }
            "BACKSPACE" -> {
                if (cursor > 0) {
                    val next = cur.removeRange(cursor - 1, cursor)
                    updateFieldTextAndCursor(field, next, cursor - 1)
                }
            }
            "SIGN" -> {
                if (cur.startsWith("-")) {
                    updateFieldTextAndCursor(field, cur.substring(1), (cursor - 1).coerceAtLeast(0))
                } else {
                    updateFieldTextAndCursor(field, "-$cur", (cursor + 1).coerceAtMost(cur.length + 1))
                }
            }
            "ENTER", "OK" -> {
                onKbHide()
            }
            "SPACE" -> {
                val next = cur.substring(0, cursor) + " " + cur.substring(cursor)
                updateFieldTextAndCursor(field, next, cursor + 1)
            }
            else -> {
                val next = cur.substring(0, cursor) + action + cur.substring(cursor)
                updateFieldTextAndCursor(field, next, cursor + action.length)
            }
        }
    }

    override fun onKbHide() {
        uiState.update { it.copy(kbVisible = false, activeKbField = null) }
    }

    private fun preferredModeForField(field: KbFieldId): KbMode {
        return when (field) {
            KbFieldId.OVERLAY_TOKEN, KbFieldId.SPEED_BIND_ADDR -> KbMode.HEX
            KbFieldId.PROCESS_SEARCH, KbFieldId.OVERLAY_PACKAGE, KbFieldId.CUSTOM_REGION_FILTER -> KbMode.ABC
            else -> KbMode.NUM
        }
    }

    private fun getFieldText(state: OverlayUiState, field: KbFieldId): String {
        return when (field) {
            KbFieldId.PROCESS_SEARCH -> state.processSearch
            KbFieldId.SCAN_VALUE -> state.scanValue
            KbFieldId.SPEED_CUSTOM -> state.speedCustomInput
            KbFieldId.SPEED_BIND_ADDR -> state.speedBindAddrInput
            KbFieldId.CUSTOM_REGION_FILTER -> state.customRegionFilter
            KbFieldId.OVERLAY_PACKAGE -> state.overlayPackage
            KbFieldId.OVERLAY_PID -> state.overlayPid
            KbFieldId.OVERLAY_TOKEN -> state.overlayToken
            KbFieldId.SHEET_NEW_VALUE -> state.sheetNewValue
            KbFieldId.BATCH_EDIT_VALUE -> state.batchEditValue
        }
    }

    private fun updateFieldTextAndCursor(field: KbFieldId, value: String, cursor: Int) {
        uiState.update { st ->
            val updated = when (field) {
                KbFieldId.PROCESS_SEARCH -> st.copy(processSearch = value)
                KbFieldId.SCAN_VALUE -> st.copy(scanValue = value)
                KbFieldId.SPEED_CUSTOM -> st.copy(speedCustomInput = value)
                KbFieldId.SPEED_BIND_ADDR -> st.copy(speedBindAddrInput = value)
                KbFieldId.CUSTOM_REGION_FILTER -> st.copy(customRegionFilter = value)
                KbFieldId.OVERLAY_PACKAGE -> st.copy(overlayPackage = value)
                KbFieldId.OVERLAY_PID -> st.copy(overlayPid = value)
                KbFieldId.OVERLAY_TOKEN -> st.copy(overlayToken = value)
                KbFieldId.SHEET_NEW_VALUE -> st.copy(sheetNewValue = value)
                KbFieldId.BATCH_EDIT_VALUE -> st.copy(batchEditValue = value)
            }
            updated.copy(kbCursor = cursor.coerceIn(0, value.length))
        }
    }

    // --- Tab 0: Processes ---

    override fun onSelectApp(item: UserAppItem) {
        autoResolveJob?.cancel()
        selectionGeneration++
        prefs.packageName = item.packageName
        prefs.pid = item.pid
        prefs.token = ""
        cachedAttachedPkg = item.packageName
        cachedAttachedLabel = item.appName
        cachedAttachedIcon = item.icon
        resolvingAttachedPkg = null
        val pidStr = if (item.pid > 0) item.pid.toString() else ""
        uiState.update {
            it.copy(
                overlayPackage = item.packageName,
                overlayPid = pidStr,
                overlayToken = "",
                attachedPackage = item.packageName,
                attachedPid = item.pid,
                attachedLabel = item.appName,
                attachedIcon = item.icon
            )
        }
        lastResultsFetchMs = 0L
        lastFreezeFetchMs = 0L
        lastSpeedFetchMs = 0L
        lastRegionsFetchMs = 0L
        lastVersionCheckMs = 0L
        restoreMenuNoFocus()
        autoResolveAndStart(debounceMs = 150L)
    }

    override fun onKillApp(item: UserAppItem) {
        serviceScope.launch {
            val reply = RamDaemonClient.killProcess(prefs.useRoot, item.pid)
            logConsole(reply.output)
            if (reply.ok && prefs.pid == item.pid) {
                autoResolveJob?.cancel()
                selectionGeneration++
                prefs.pid = 0
                prefs.token = ""
                prefs.packageName = ""
                cachedAttachedPkg = null
                cachedAttachedLabel = ""
                cachedAttachedIcon = null
                uiState.update {
                    it.copy(
                        overlayPid = "",
                        overlayToken = "",
                        overlayPackage = "",
                        attachedPid = 0,
                        attachedPackage = "",
                        attachedLabel = "",
                        attachedIcon = null
                    )
                }
                syncHeaderAndFields(false)
            }
            loadProcessesList()
        }
    }

    override fun onDetachTarget() {
        autoResolveJob?.cancel()
        selectionGeneration++
        prefs.packageName = ""
        prefs.pid = 0
        prefs.token = ""
        cachedAttachedPkg = null
        cachedAttachedLabel = ""
        cachedAttachedIcon = null
        uiState.update {
            it.copy(
                overlayPackage = "",
                overlayPid = "",
                overlayToken = "",
                attachedPackage = "",
                attachedPid = 0,
                attachedLabel = "",
                attachedIcon = null
            )
        }
        lastResultsFetchMs = 0L
        lastFreezeFetchMs = 0L
        lastSpeedFetchMs = 0L
        lastRegionsFetchMs = 0L
        lastVersionCheckMs = 0L
        syncHeaderAndFields(false)
    }

    override fun onProcessSearchChange(query: String) {
        uiState.update { it.copy(processSearch = query) }
    }

    override fun onRefreshProcesses() = loadProcessesList()

    override fun onFilterModeChange(mode: ProcessFilterMode) {
        uiState.update { it.copy(processFilterMode = mode) }
    }

    private fun loadProcessesList() {
        lastProcessesLoadMs = SystemClock.elapsedRealtime()
        processesLoadJob?.cancel()
        processesLoadJob = serviceScope.launch {
            val apps = UserAppHelper.loadRunningApps(
                this@FloatingOverlayService,
                useRoot = prefs.useRoot
            )
            allProcesses = apps
            lastProcessesLoadMs = SystemClock.elapsedRealtime()
            uiState.update { it.copy(allProcesses = apps) }
        }
    }

    // --- Tab 1: Memory ---

    override fun onResetScan() {
        runDaemonCommand("reset") {
            scanResults = emptyList()
            uiState.update {
                it.copy(
                    scanResults = emptyList(),
                    changedScanKeys = emptySet(),
                    resultsCountText = "0 matches",
                    memoryEmptyText = "No matches found.\nEnter target value and tap Search."
                )
            }
        }
    }

    override fun onUndoScan() {
        runDaemonCommand("undo") { refreshResults() }
    }

    override fun onToggleLiveRefresh() = toggleLiveAutoRefresh()

    override fun onRefreshResults() = refreshResults()

    override fun onOpenBatchEditFromMemory() {
        if (scanResults.isEmpty()) {
            logConsole("Chưa có kết quả tìm được để sửa")
            return
        }
        openBatchEditSheet(fromEditor = false)
    }

    override fun onCopySameCell() = copyResultsToEditor(onlySameCell = true)

    override fun onCopyAllToEditor() = copyResultsToEditor(onlySameCell = false)

    override fun onEntryClick(entry: MemEntry) = openAddressActionSheet(entry)

    override fun onStopWatch() {
        stopWatchPolling()
        runDaemonCommand("watch_stop")
    }

    override fun onResultsScrollChanged(scrolling: Boolean) {
        isResultsScrolling = scrolling
    }

    override fun onScanValueChange(value: String) {
        uiState.update { it.copy(scanValue = value) }
    }

    override fun onShowOperatorHint() {
        uiState.update { it.copy(operatorHint = currentScanOp.hint) }
    }

    override fun onOpenOperatorPicker() {
        uiState.update { it.copy(showOperatorPicker = true) }
    }

    override fun onSelectScanOp(op: ScanOp) {
        currentScanOp = op
        uiState.update {
            it.copy(
                scanOp = op,
                operatorHint = op.hint,
                showOperatorPicker = false
            )
        }
    }

    override fun onCloseOperatorPicker() {
        uiState.update { it.copy(showOperatorPicker = false) }
    }

    override fun onOpenDataTypes() = openDataTypesSheet()

    override fun onNextScan() {
        if (isScanBusy) return
        val cmd = when (currentScanOp) {
            ScanOp.EXACT -> {
                val v = uiState.value.scanValue.trim()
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
        uiState.update { it.copy(resultsCountText = "Đang lọc...") }
        runDaemonCommand(cmd, onFinish = {
            isScanBusy = false
            if (!gotResponse && uiState.value.resultsCountText == "Đang lọc...") {
                uiState.update { it.copy(resultsCountText = "${scanResults.size} matches") }
            }
        }) { out ->
            gotResponse = true
            if (out.startsWith("Chua co scan") ||
                out.startsWith("Loi so sanh") ||
                out.startsWith("Dang o dang snapshot")
            ) {
                uiState.update { it.copy(resultsCountText = "Chưa có dữ liệu") }
                logConsole(out.lines().firstOrNull() ?: out)
            } else {
                refreshResults()
            }
        }
    }

    override fun onNewSearch() {
        val selectedTypes = getSelectedDataTypesList()
        val typesCsv = selectedTypes.joinToString(",")
        if (currentScanOp == ScanOp.UNKNOWN) {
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
                scanResults = emptyList()
                uiState.update {
                    it.copy(
                        scanResults = emptyList(),
                        changedScanKeys = emptySet(),
                        resultsCountText = "Snapshot $mbText ($snapType)",
                        memoryEmptyText =
                            "Đã chụp snapshot $mbText ($snapType).\nVào game làm giá trị thay đổi (hoặc giữ nguyên),\nrồi chọn toán tử (!=, ==, >, <, =) và bấm Next Scan."
                    )
                }
            }
            return
        }
        val v = uiState.value.scanValue.trim()
        if (v.isEmpty()) {
            logConsole("Nhập giá trị cần tìm")
            return
        }
        uiState.update { it.copy(memoryEmptyText = "No matches found.\nEnter target value and tap Search.") }
        runScanWithRegions("scan $typesCsv $v") { refreshResults() }
    }

    private fun copyResultsToEditor(onlySameCell: Boolean) {
        val items = scanResults
        if (items.isEmpty()) {
            logConsole("Chưa có kết quả tìm được để copy sang Editor")
            return
        }
        if (prefs.pid <= 0) {
            logConsole("Chưa kết nối PID")
            return
        }
        if (copySameCellBusy || copyAllBusy) return
        if (onlySameCell) copySameCellBusy = true else copyAllBusy = true
        uiState.update { it.copy(copySameCellBusy = copySameCellBusy, copyAllBusy = copyAllBusy) }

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
                if (onlySameCell) copySameCellBusy = false else copyAllBusy = false
                uiState.update { it.copy(copySameCellBusy = copySameCellBusy, copyAllBusy = copyAllBusy) }
            }
        }
    }

    // --- Tab 2: Editor ---

    override fun onEditorDeleteAll() {
        val prevItems = editorEntries
        editorEntries = emptyList()
        SavedFreezeStore.clear(this, prefs.packageName)
        uiState.update {
            it.copy(
                editorEntries = emptyList(),
                changedEditorKeys = emptySet(),
                editorCountText = "0 saved"
            )
        }
        if (prefs.pid <= 0) return

        uiState.update { it.copy(editorDeleteAllEnabled = false) }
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
                uiState.update { it.copy(editorDeleteAllEnabled = true) }
            }
        }
    }

    override fun onOpenBatchEditFromEditor() = openBatchEditSheet(fromEditor = true)

    override fun onEditorFreezeAll() {
        runDaemonCommand("freeze_start") { refreshFreezeList() }
    }

    override fun onEditorUnfreezeAll() {
        runDaemonCommand("freeze_stop") { refreshFreezeList() }
    }

    override fun onRefreshEditor() = refreshFreezeList()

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

    override fun onEditorScrollChanged(scrolling: Boolean) {
        isEditorScrolling = scrolling
    }

    // --- Watch & Live Refresh ---

    private fun startWatchPolling() {
        if (watchJob?.isActive == true) return
        uiState.update { it.copy(isWatchActive = true, watchValuesText = "Đang chờ giá trị...") }
        watchJob = serviceScope.launch {
            while (isActive) {
                val pid = prefs.pid
                if (pid > 0) {
                    val rows = RamDaemonClient.readWatchSnapshot(this@FloatingOverlayService, pid)
                    val txt = if (rows.isEmpty()) {
                        "Đang chờ giá trị..."
                    } else {
                        rows.joinToString("\n") { r ->
                            if (r.prev.isEmpty()) "${r.addrHex}  ${r.cur}"
                            else "${r.addrHex}  ${r.cur}   (cũ: ${r.prev})"
                        }
                    }
                    uiState.update { it.copy(watchValuesText = txt) }
                }
                delay(16L)
            }
        }
    }

    private fun stopWatchPolling() {
        watchJob?.cancel()
        watchJob = null
        uiState.update { it.copy(isWatchActive = false) }
        updateLiveRefreshLoop()
    }

    private fun stopLiveRefreshLoop() {
        liveRefreshJob?.cancel()
        liveRefreshJob = null
    }

    private fun toggleLiveAutoRefresh(newValue: Boolean = !prefs.liveAutoRefresh) {
        prefs.liveAutoRefresh = newValue
        uiState.update { it.copy(liveAutoRefresh = newValue) }
        updateLiveRefreshLoop()
    }

    private fun updateLiveRefreshLoop() {
        val shouldRun = isMenuVisible && (
            currentTabIndex == 3 ||
                (prefs.liveAutoRefresh && (currentTabIndex == 1 || currentTabIndex == 2))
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
                if (activeSheet != ActiveSheet.NONE) continue

                when (currentTabIndex) {
                    1 -> {
                        if (!prefs.liveAutoRefresh) break
                        if (isScanBusy) continue
                        if (watchJob?.isActive == true) continue
                        if (isResultsScrolling) continue
                        if (scanResults.isEmpty()) continue
                        refreshResultsSilent()
                    }
                    2 -> {
                        if (!prefs.liveAutoRefresh) break
                        if (isScanBusy) continue
                        if (isEditorScrolling) continue
                        if (editorEntries.isEmpty()) continue
                        refreshFreezeListSilent()
                    }
                    3 -> {
                        if (isSpeedBusy || isHoldTurboActive) continue
                        refreshSpeedStatusSilent()
                    }
                    else -> break
                }
            }
        }
    }

    // --- Tab 3: Speed ---

    override fun onSpeedReset1x() = applySpeedRate(1.0)
    override fun onSpeedEnableWrap() = performSpeedEnableWrap()
    override fun onSpeedRefreshStatus() = refreshSpeedStatus()
    override fun onSpeedDisableWrap() = performSpeedDisableWrap()
    override fun onApplySpeedRate(rate: Double) = applySpeedRate(rate)
    override fun onStepSpeedPreset(delta: Int) = stepSpeedPreset(delta)

    override fun onSpeedPreviewChange(rate: Double?) {
        uiState.update { it.copy(speedPreviewRate = rate) }
    }

    override fun onSpeedCustomChange(value: String) {
        uiState.update { it.copy(speedCustomInput = value) }
    }

    override fun onApplyCustomSpeed() {
        val raw = uiState.value.speedCustomInput.trim().replace(',', '.')
        val rate = raw.toDoubleOrNull()
        if (rate == null || rate < 0.05 || rate > 1000.0) {
            lastSpeedError = "Nhập tốc độ hợp lệ từ 0.1 đến 500 (tối đa 1000)"
            refreshSpeedUiState()
            return
        }
        applySpeedRate(rate)
    }

    override fun onSelectBurstRate(rate: Double) {
        prefs.speedBurstRate = rate
        refreshSpeedUiState()
    }

    override fun onToggleHoldTurbo(enabled: Boolean) {
        prefs.speedHoldTurbo = enabled
        uiState.update { it.copy(speedHoldTurbo = enabled) }
    }

    override fun onToggleHookSleep(enabled: Boolean) {
        if (prefs.speedHookSleep != enabled) {
            prefs.speedHookSleep = enabled
            uiState.update { it.copy(speedHookSleep = enabled) }
            if (lastSpeedStatus.clockActive) {
                applySpeedRate(currentSpeedRate)
            }
        }
    }

    override fun onToggleMiniHud(enabled: Boolean) {
        if (prefs.speedMiniHud != enabled) {
            prefs.speedMiniHud = enabled
            uiState.update { it.copy(speedMiniHud = enabled) }
        }
    }

    override fun onSpeedBindAddrChange(value: String) {
        uiState.update { it.copy(speedBindAddrInput = value) }
    }

    override fun onSpeedBindAddr() {
        val addr = uiState.value.speedBindAddrInput.trim()
        if (addr.isEmpty()) {
            lastSpeedError = "Nhập địa chỉ hex TimeScale (vd 0x7a123400)"
            refreshSpeedUiState()
            return
        }
        runDaemonCommand("speed_bind $addr f32") { out ->
            if (out.startsWith("SPEED_BIND_OK")) {
                lastSpeedError = ""
                refreshSpeedStatus()
            } else {
                lastSpeedError = out.removePrefix("SPEED_ERR").trim()
                refreshSpeedUiState()
            }
        }
    }

    override fun onSpeedUnbindAddr() {
        runDaemonCommand("speed_unbind") {
            lastSpeedError = ""
            uiState.update { it.copy(speedBindAddrInput = "") }
            refreshSpeedStatus()
        }
    }

    override fun onSpeedBindFromEditor() {
        val first = editorEntries.firstOrNull()
        if (first == null) {
            lastSpeedError = "Tab Editor đang trống — hãy tìm và thêm ô nhớ TimeScale vào Editor trước"
            refreshSpeedUiState()
            return
        }
        val typeArg = first.typeName.ifBlank { "f32" }
        uiState.update { it.copy(speedBindAddrInput = first.addrHex) }
        runDaemonCommand("speed_bind ${first.addrHex} $typeArg") { out ->
            if (out.startsWith("SPEED_BIND_OK")) {
                lastSpeedError = ""
                refreshSpeedStatus()
            } else {
                lastSpeedError = out.removePrefix("SPEED_ERR").trim()
                refreshSpeedUiState()
            }
        }
    }

    private fun refreshSpeedUiState() {
        uiState.update {
            it.copy(
                currentSpeedRate = currentSpeedRate,
                speedTelemetryText = computeSpeedTelemetryText(),
                isSpeedInjectBusy = isSpeedInjectBusy,
                speedBurstRate = prefs.speedBurstRate,
                speedHoldTurbo = prefs.speedHoldTurbo,
                speedHookSleep = prefs.speedHookSleep,
                speedMiniHud = prefs.speedMiniHud,
                isHoldTurboActive = isHoldTurboActive
            )
        }
    }

    private fun startHoldTurbo() {
        if (prefs.pid <= 0 || isHoldTurboActive) return
        isHoldTurboActive = true
        refreshSpeedUiState()
        val burstRate = prefs.speedBurstRate.coerceIn(5.0, 500.0)
        val sleepFlag = if (prefs.speedHookSleep) 1 else 0
        val rateStr = String.format(Locale.US, "%.2f", burstRate).trimEnd('0').trimEnd('.')
        holdTurboJob?.cancel()
        holdTurboJob = serviceScope.launch {
            if (prefs.token.isBlank()) {
                reconnectDaemon(forceRestart = false)
            }
            if (!isHoldTurboActive || prefs.pid <= 0 || prefs.token.isBlank()) return@launch
            val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "speed_set $rateStr $sleepFlag")
            val parsed = RamDaemonClient.parseSpeedReply(reply.output)
            if (reply.ok && parsed != null && isHoldTurboActive) {
                lastSpeedStatus = parsed
                currentSpeedRate = parsed.rate
                refreshSpeedUiState()
            } else if (!reply.ok || parsed == null) {
                isHoldTurboActive = false
                val err = reply.output.trim().removePrefix("SPEED_ERR").trim()
                    .ifEmpty { "Chưa kích hoạt Speed Engine hoặc chưa gắn TimeScale" }
                lastSpeedError = err
                refreshSpeedUiState()
            }
        }
    }

    private fun stopHoldTurbo() {
        if (!isHoldTurboActive) return
        isHoldTurboActive = false
        holdTurboJob?.cancel()
        val sleepFlag = if (prefs.speedHookSleep) 1 else 0
        currentSpeedRate = 1.0
        refreshSpeedUiState()
        if (prefs.pid <= 0 || prefs.token.isBlank()) return
        holdTurboJob = serviceScope.launch {
            val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "speed_set 1 $sleepFlag")
            val parsed = RamDaemonClient.parseSpeedReply(reply.output)
            if (reply.ok && parsed != null) {
                lastSpeedStatus = parsed
                currentSpeedRate = parsed.rate
                refreshSpeedUiState()
            }
        }
    }

    private fun stepSpeedPreset(delta: Int) {
        var nearestIdx = 1
        var bestDist = Double.MAX_VALUE
        for (i in speedPresets.indices) {
            val d = abs(log10(currentSpeedRate.coerceIn(0.1, 500.0)) - log10(speedPresets[i]))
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

    private fun computeSpeedTelemetryText(): String {
        if (isSpeedInjectBusy) {
            return uiState.value.speedTelemetryText
        }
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
        return if (engineParts.isNotEmpty()) {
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
        if (!isMenuVisible || currentTabIndex != 3 || isSpeedBusy || isHoldTurboActive) return
        if (reply.ok) {
            val parsed = RamDaemonClient.parseSpeedReply(reply.output)
            if (parsed != null) {
                val stateChanged = (parsed.clockActive != lastSpeedStatus.clockActive) ||
                    (parsed.boundActive != lastSpeedStatus.boundActive) ||
                    (abs(parsed.rate - currentSpeedRate) > 0.01 && (parsed.clockActive || parsed.boundActive))
                lastSpeedStatus = parsed
                updateSpeedCallsRate(parsed)
                if (stateChanged && (parsed.clockActive || parsed.boundActive)) {
                    currentSpeedRate = parsed.rate
                }
                refreshSpeedUiState()
            }
        }
    }

    private fun refreshSpeedStatus() {
        if (prefs.pid <= 0 || prefs.token.isBlank()) {
            refreshSpeedUiState()
            return
        }
        lastSpeedFetchMs = SystemClock.elapsedRealtime()
        serviceScope.launch {
            val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "speed_status")
            if (reply.ok) {
                val parsed = RamDaemonClient.parseSpeedReply(reply.output)
                if (parsed != null) {
                    lastSpeedStatus = parsed
                    updateSpeedCallsRate(parsed)
                    if (parsed.clockActive || parsed.boundActive) {
                        currentSpeedRate = parsed.rate
                    }
                    lastSpeedFetchMs = SystemClock.elapsedRealtime()
                    refreshSpeedUiState()
                }
            }
        }
    }

    private fun applySpeedRate(rate: Double) {
        val clamped = rate.coerceIn(0.05, 1000.0)
        if (prefs.pid <= 0) {
            logConsole("Chưa gắn tiến trình! Chọn app ở tab Apps.")
            if (isMenuVisible) onSelectTab(0)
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
                    refreshSpeedUiState()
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
                    currentSpeedRate = parsed.rate
                    refreshSpeedUiState()
                } else {
                    val errText = out.removePrefix("SPEED_ERR").trim().ifEmpty { "Chưa kích hoạt Speed Engine" }
                    lastSpeedError = errText
                    refreshSpeedUiState()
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
            onSelectTab(0)
            return
        }
        isSpeedInjectBusy = true
        uiState.update {
            it.copy(
                isSpeedInjectBusy = true,
                speedTelemetryText = "Đang tiêm nóng Speed Engine vào PID ${if (prefs.pid > 0) prefs.pid else "..."} (không restart)..."
            )
        }
        serviceScope.launch {
            try {
                if (prefs.pid <= 0 || prefs.token.isBlank()) {
                    reconnectDaemon(forceRestart = false)
                }
                if (prefs.pid <= 0 || prefs.token.isBlank()) {
                    lastSpeedError = "Chưa kết nối được daemon cho tiến trình mục tiêu"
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
                    currentSpeedRate = parsed.rate
                } else {
                    lastSpeedError = res.output.trim().removePrefix("SPEED_ERR").trim()
                        .ifEmpty { "Không thể tăng tốc" }
                }
            } finally {
                isSpeedInjectBusy = false
                refreshSpeedUiState()
            }
        }
    }

    private fun performSpeedDisableWrap() {
        if (prefs.pid <= 0) {
            logConsole("Chưa chọn tiến trình để tắt Hook")
            return
        }
        isSpeedInjectBusy = true
        uiState.update {
            it.copy(
                isSpeedInjectBusy = true,
                speedTelemetryText = "Đang tắt Speed Engine an toàn trên PID ${prefs.pid}..."
            )
        }
        serviceScope.launch {
            try {
                if (prefs.token.isBlank()) {
                    reconnectDaemon(forceRestart = false)
                }
                val res = RamDaemonClient.disableLiveSpeedhack(prefs.pid, prefs.token)
                logConsole(res.output)
                lastSpeedStatus = SpeedStatus()
                lastSpeedError = ""
                currentSpeedRate = 1.0
                uiState.update { it.copy(speedBindAddrInput = "") }
            } finally {
                isSpeedInjectBusy = false
                refreshSpeedUiState()
            }
        }
    }

    // --- Tab 4: Settings & Regions ---

    override fun onToggleSettingsSubView() {
        showingScanEngineSettings = !showingScanEngineSettings
        uiState.update { it.copy(showingScanEngineSettings = showingScanEngineSettings) }
        if (!showingScanEngineSettings) {
            refreshRegionSizesFromDaemon()
        }
    }

    override fun onToggleAllRegions() {
        val cur = prefs.selectedRegionMask and 0x1FF
        val allChecked = ALL_MEMORY_REGIONS.all { (cur and it.mask) != 0 }
        val targetMask = if (allChecked) 0x0F else 0x1FF
        prefs.selectedRegionMask = targetMask
        uiState.update { it.copy(selectedRegionMask = targetMask) }
        syncRegionMaskToDaemon(targetMask)
    }

    override fun onToggleRegion(mask: Int, checked: Boolean) {
        val cur = prefs.selectedRegionMask and 0x1FF
        val next = if (checked) (cur or mask) else (cur and mask.inv())
        if (next > 0) {
            prefs.selectedRegionMask = next
            uiState.update { it.copy(selectedRegionMask = next) }
            syncRegionMaskToDaemon(next)
        }
    }

    override fun onCustomRegionFilterChange(value: String) {
        uiState.update { it.copy(customRegionFilter = value) }
    }

    override fun onOverlayPackageChange(value: String) {
        uiState.update { it.copy(overlayPackage = value) }
    }

    override fun onOverlayPidChange(value: String) {
        uiState.update { it.copy(overlayPid = value) }
    }

    override fun onOverlayTokenChange(value: String) {
        uiState.update { it.copy(overlayToken = value) }
    }

    override fun onAutoPid() {
        readEngineInputsIntoPrefs()
        autoResolveAndStart()
    }

    override fun onPing() {
        readEngineInputsIntoPrefs()
        prefs.token = uiState.value.overlayToken.trim()
        syncHeaderAndFields()
        runDaemonCommand("ping")
    }

    override fun onStartEngine() {
        readEngineInputsIntoPrefs()
        autoResolveAndStart()
    }

    override fun onStopEngine() {
        val pid = uiState.value.overlayPid.trim().toIntOrNull() ?: prefs.pid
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

    override fun onAntiDetectChange(enabled: Boolean) {
        prefs.antiDetectMenu = enabled
        uiState.update { it.copy(antiDetectMenu = enabled) }
        applyStealthProtection()
    }

    override fun onLiveRefreshChange(enabled: Boolean) {
        if (prefs.liveAutoRefresh != enabled) {
            toggleLiveAutoRefresh(enabled)
        }
    }

    override fun onBubbleSizeChange(sizeDp: Int) {
        val clamped = sizeDp.coerceIn(44, 112)
        prefs.bubbleSizeDp = clamped
        uiState.update { it.copy(bubbleSizeDp = clamped) }
        updateBubbleWindowLayout()
    }

    override fun onKeyboardModeChange(useBuiltIn: Boolean) {
        prefs.useBuiltInKeyboard = useBuiltIn
        uiState.update {
            it.copy(
                useBuiltInKeyboard = useBuiltIn,
                kbVisible = if (!useBuiltIn) false else it.kbVisible,
                activeKbField = if (!useBuiltIn) null else it.activeKbField
            )
        }
        if (useBuiltIn) {
            restoreMenuNoFocus()
        }
    }

    override fun onCloseService() {
        mainHandler.post { stopSelf() }
    }

    private fun readEngineInputsIntoPrefs() {
        val st = uiState.value
        val pkg = st.overlayPackage.trim()
        val pid = st.overlayPid.trim().toIntOrNull() ?: 0
        prefs.packageName = pkg
        prefs.pid = pid
        uiState.update {
            it.copy(
                overlayPackage = pkg,
                overlayPid = if (pid > 0) pid.toString() else "",
                attachedPackage = pkg,
                attachedPid = pid
            )
        }
    }

    private fun syncRegionMaskToDaemon(mask: Int) {
        lastSyncedRegionMask = null
        if (prefs.pid > 0 && prefs.token.isNotBlank()) {
            runDaemonCommand("set_regions $mask") {
                lastSyncedRegionMask = mask
                lastSyncedSessionKey = "${prefs.pid}:${prefs.token}"
            }
        }
    }

    private fun refreshRegionSizesFromDaemon() {
        if (prefs.pid > 0 && prefs.token.isNotBlank()) {
            lastRegionsFetchMs = SystemClock.elapsedRealtime()
            serviceScope.launch {
                val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "regions_info")
                if (reply.ok) {
                    cachedRegionSizes = RamDaemonClient.parseRegionSizes(reply.output)
                    lastRegionsFetchMs = SystemClock.elapsedRealtime()
                    uiState.update { it.copy(regionSizes = cachedRegionSizes) }
                }
            }
        }
    }

    // --- Action Sheets ---

    private fun openAddressActionSheet(entry: MemEntry) {
        selectedAddressForSheet = entry.addrHex
        selectedTypeForSheet = entry.typeName.ifBlank { prefs.selectedType }
        activeSheet = ActiveSheet.EDIT_SINGLE
        uiState.update {
            it.copy(
                activeSheet = ActiveSheet.EDIT_SINGLE,
                sheetTitle = entry.addrHex,
                sheetSub = "Value: ${entry.valueStr} ($selectedTypeForSheet)",
                sheetType = selectedTypeForSheet,
                sheetNewValue = entry.valueStr
            )
        }
    }

    private fun openBatchEditSheet(fromEditor: Boolean = false) {
        batchEditFromEditor = fromEditor
        val editorCount = editorEntries.size
        activeSheet = ActiveSheet.BATCH_EDIT
        val sub = if (fromEditor && editorCount > 0) {
            "Sửa $editorCount mục trong tab Editor"
        } else {
            "Sửa tối đa 150 kết quả tìm được"
        }
        uiState.update {
            it.copy(
                activeSheet = ActiveSheet.BATCH_EDIT,
                sheetTitle = "Edit All Values",
                sheetSub = sub
            )
        }
    }

    private fun openDataTypesSheet() {
        val allowedKeys = ALL_DATA_TYPES.map { it.key }.toSet()
        val savedSet = getSelectedDataTypesList()
            .map { normalizeTypeForSheetCheckbox(it) }
            .filter { it in allowedKeys }
            .ifEmpty { listOf("INT") }
            .toMutableSet()
        draftDataTypes = savedSet
        activeSheet = ActiveSheet.DATA_TYPES
        uiState.update {
            it.copy(
                activeSheet = ActiveSheet.DATA_TYPES,
                sheetTitle = "Select Data Types",
                sheetSub = "Chọn kiểu dữ liệu tìm kiếm",
                draftDataTypes = savedSet.toSet(),
                dataTypesCountText = "${savedSet.size} / ${ALL_DATA_TYPES.size} selected"
            )
        }
    }

    override fun onDismissSheet() {
        restoreMenuNoFocus()
        activeSheet = ActiveSheet.NONE
        uiState.update {
            it.copy(
                activeSheet = ActiveSheet.NONE,
                kbVisible = false,
                activeKbField = null
            )
        }
    }

    override fun onSheetNewValueChange(value: String) {
        uiState.update { it.copy(sheetNewValue = value) }
    }

    override fun onBatchEditValueChange(value: String) {
        uiState.update { it.copy(batchEditValue = value) }
    }

    override fun onSheetFreeze() {
        val addr = selectedAddressForSheet ?: return
        val newVal = uiState.value.sheetNewValue.trim()
        if (newVal.isEmpty()) return
        val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
        onDismissSheet()
        runDaemonCommand("freeze_add $addr $targetType $newVal") {
            runDaemonCommand("freeze_start") {
                refreshResults()
                refreshFreezeList()
            }
        }
    }

    override fun onSheetWatch() {
        val addr = selectedAddressForSheet ?: return
        val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
        onDismissSheet()
        runDaemonCommand("watch $targetType $addr") {
            startWatchPolling()
        }
    }

    override fun onSheetWrite() {
        val addr = selectedAddressForSheet ?: return
        val newVal = uiState.value.sheetNewValue.trim()
        if (newVal.isEmpty()) return
        val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
        onDismissSheet()
        runDaemonCommand("write $addr $targetType $newVal") {
            refreshResults()
        }
    }

    override fun onSheetCopyAddr() {
        val addr = selectedAddressForSheet ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ram_addr", addr))
        onDismissSheet()
    }

    override fun onApplyBatchEdit() {
        val newVal = uiState.value.batchEditValue.trim()
        if (newVal.isEmpty()) {
            uiState.update { it.copy(sheetSub = "Nhập giá trị mới") }
            return
        }
        onDismissSheet()
        val editorItems = editorEntries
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

    override fun onToggleDraftDataType(key: String, checked: Boolean) {
        if (checked) draftDataTypes.add(key) else draftDataTypes.remove(key)
        uiState.update {
            it.copy(
                draftDataTypes = draftDataTypes.toSet(),
                dataTypesCountText = "${draftDataTypes.size} / ${ALL_DATA_TYPES.size} selected"
            )
        }
    }

    override fun onSelectTypePreset(keys: Set<String>) {
        draftDataTypes = keys.toMutableSet()
        uiState.update {
            it.copy(
                draftDataTypes = draftDataTypes.toSet(),
                dataTypesCountText = "${draftDataTypes.size} / ${ALL_DATA_TYPES.size} selected"
            )
        }
    }

    override fun onConfirmDataTypes() {
        val chosen = draftDataTypes.toList()
        if (chosen.isEmpty()) {
            uiState.update { it.copy(dataTypesCountText = "Chọn ít nhất 1 kiểu!") }
            return
        }
        prefs.selectedTypesCsv = chosen.joinToString(",")
        prefs.selectedType = chosen.first()
        uiState.update { it.copy(selectedTypeLabel = computeSelectedTypeLabel()) }
        onDismissSheet()
    }

    // --- Types & Daemon Operations ---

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
        val allowedKeys = ALL_DATA_TYPES.map { it.key }.toSet()
        val list = prefs.selectedTypesCsv
            .split(",")
            .map { normalizeTypeForScan(it) }
            .filter { it in allowedKeys }
            .distinct()
        return if (list.isEmpty()) {
            val fallback = normalizeTypeForScan(prefs.selectedType)
            if (fallback in allowedKeys) listOf(fallback) else listOf("INT")
        } else {
            list
        }
    }

    private fun computeSelectedTypeLabel(): String {
        val types = getSelectedDataTypesList()
        return when {
            types.size == 1 -> "Type: ${types[0]}"
            types.size == 2 -> "Type: ${types[0]}, ${types[1]}"
            else -> "Type: ${types.size}/${ALL_DATA_TYPES.size}"
        }
    }

    private fun autoResolveAndStart(debounceMs: Long = 0L) {
        autoResolveJob?.cancel()
        val gen = ++selectionGeneration
        val pkg = prefs.packageName
        val explicitPid = prefs.pid
        val useRoot = prefs.useRoot
        val knownToken = prefs.token
        autoResolveJob = serviceScope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            if (gen != selectionGeneration || !isRunning) return@launch
            val res = RamDaemonClient.autoConnectByPackageOrPid(
                this@FloatingOverlayService,
                pkg,
                explicitPid,
                useRoot,
                knownToken = knownToken
            )
            if (gen != selectionGeneration || !isRunning) return@launch
            if (res.pid > 0 && res.ok) {
                prefs.pid = res.pid
            } else {
                prefs.pid = 0
                prefs.token = ""
            }
            if (res.token.isNotBlank() && res.ok) {
                prefs.token = res.token
            } else {
                prefs.token = ""
            }
            uiState.update {
                it.copy(
                    overlayPid = if (prefs.pid > 0) prefs.pid.toString() else "",
                    overlayToken = prefs.token
                )
            }
            syncHeaderAndFields(res.ok)
            if (res.ok) {
                when {
                    currentTabIndex == 1 -> refreshResults()
                    currentTabIndex == 2 -> refreshFreezeList()
                    currentTabIndex == 3 -> refreshSpeedStatus()
                    currentTabIndex == 4 && !showingScanEngineSettings -> refreshRegionSizesFromDaemon()
                }
            } else {
                prefs.pid = 0
                prefs.token = ""
                uiState.update {
                    it.copy(
                        overlayPid = "",
                        overlayToken = "",
                        attachedPid = 0
                    )
                }
            }
        }
    }

    private fun applyResultsOutput(output: String, highlightChanges: Boolean) {
        if (output.startsWith("Dang o dang snapshot")) {
            val mbMatch = Regex("([0-9.]+)\\s+MB").find(output)
            val mbText = mbMatch?.groupValues?.get(1)?.let { "$it MB" } ?: "OK"
            scanResults = emptyList()
            uiState.update {
                it.copy(
                    scanResults = emptyList(),
                    changedScanKeys = emptySet(),
                    resultsCountText = "Snapshot $mbText",
                    memoryEmptyText =
                        "Đã chụp snapshot $mbText.\nVào game làm giá trị thay đổi (hoặc giữ nguyên),\nrồi chọn toán tử (!=, ==, >, <, =) và bấm Next Scan."
                )
            }
            return
        }
        val prevMap = if (highlightChanges) {
            scanResults.associate { "${it.addrHex}:${it.typeName}" to it.valueStr }
        } else {
            emptyMap()
        }
        val (items, summary) = RamDaemonClient.parseAddressValueLines(output)
        val changed = if (highlightChanges && prevMap.isNotEmpty()) {
            items.mapNotNull { entry ->
                val k = "${entry.addrHex}:${entry.typeName}"
                val prev = prevMap[k]
                if (prev != null && prev != entry.valueStr) k else null
            }.toSet()
        } else {
            emptySet()
        }
        scanResults = items
        val totalMatch = Regex("-- tong\\s+(\\d+)").find(output)?.groupValues?.get(1)?.toLongOrNull()
        val countText = when {
            totalMatch != null && totalMatch > items.size ->
                "${items.size} / $totalMatch matches"
            summary.isNotEmpty() ->
                "${items.size} matches · ${summary.replace("\n", " ")}"
            else ->
                "${items.size} matches"
        }
        uiState.update {
            it.copy(
                scanResults = items,
                changedScanKeys = changed,
                resultsCountText = countText,
                memoryEmptyText = if (items.isEmpty()) {
                    "No matches found.\nEnter target value and tap Search."
                } else {
                    it.memoryEmptyText
                }
            )
        }
    }

    private fun refreshResults() {
        lastResultsFetchMs = SystemClock.elapsedRealtime()
        runDaemonCommand("results") { output ->
            lastResultsFetchMs = SystemClock.elapsedRealtime()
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
        if (!isMenuVisible || currentTabIndex != 1 || isScanBusy || isResultsScrolling) return
        if (watchJob?.isActive == true) return
        applyResultsOutput(reply.output, highlightChanges = true)
    }

    private fun applyFreezeListOutput(output: String, highlightChanges: Boolean) {
        val prevMap = if (highlightChanges) {
            editorEntries.associate { "${it.addrHex}:${it.typeName}" to it.valueStr }
        } else {
            emptyMap()
        }
        val (items, _) = RamDaemonClient.parseAddressValueLines(output)
        val changed = if (highlightChanges && prevMap.isNotEmpty()) {
            items.mapNotNull { entry ->
                val k = "${entry.addrHex}:${entry.typeName}"
                val prev = prevMap[k]
                if (prev != null && prev != entry.valueStr) k else null
            }.toSet()
        } else {
            emptySet()
        }
        editorEntries = items
        uiState.update {
            it.copy(
                editorEntries = items,
                changedEditorKeys = changed,
                editorCountText = "${items.size} saved"
            )
        }
    }

    private fun refreshFreezeList() {
        lastFreezeFetchMs = SystemClock.elapsedRealtime()
        runDaemonCommand("freeze_list") { output ->
            lastFreezeFetchMs = SystemClock.elapsedRealtime()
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
        if (!isMenuVisible || currentTabIndex != 2 || isScanBusy || isEditorScrolling) return
        applyFreezeListOutput(reply.output, highlightChanges = true)
    }

    private suspend fun reconnectDaemon(forceRestart: Boolean = false): Boolean {
        val gen = selectionGeneration
        val pkg = prefs.packageName
        val pid = prefs.pid
        val res = RamDaemonClient.autoConnectByPackageOrPid(
            this@FloatingOverlayService,
            pkg,
            pid,
            prefs.useRoot,
            forceRestart = forceRestart,
            knownToken = prefs.token
        )
        if (gen != selectionGeneration || !isRunning) return false
        if (res.pid > 0) {
            prefs.pid = res.pid
        }
        if (res.token.isNotBlank()) {
            prefs.token = res.token
        }
        uiState.update {
            it.copy(
                overlayPid = if (prefs.pid > 0) prefs.pid.toString() else it.overlayPid,
                overlayToken = prefs.token.ifBlank { it.overlayToken }
            )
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
            onSelectTab(0)
            return
        }
        if (isScanBusy) return
        isScanBusy = true
        uiState.update { it.copy(resultsCountText = "Đang quét...") }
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
                    uiState.update { it.copy(resultsCountText = "Scan lỗi") }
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
                uiState.update {
                    it.copy(
                        attachedLabel = cachedAttachedLabel,
                        attachedIcon = cachedAttachedIcon
                    )
                }
            }
        }
    }

    private fun syncMenuVisibleUi() {
        if (prefs.pid > 0 && prefs.packageName.isNotBlank() && cachedAttachedPkg != prefs.packageName) {
            resolveAttachedAppLabelAndIconAsync(prefs.packageName)
        }
        val pkgMatch = prefs.pid > 0 && prefs.packageName.isNotBlank() && cachedAttachedPkg == prefs.packageName
        uiState.update { st ->
            st.copy(
                isMenuVisible = true,
                currentTabIndex = currentTabIndex,
                attachedPid = prefs.pid,
                attachedPackage = prefs.packageName,
                attachedLabel = if (pkgMatch) cachedAttachedLabel else st.attachedLabel,
                attachedIcon = if (pkgMatch) cachedAttachedIcon else null,
                overlayPackage = st.overlayPackage.ifBlank { prefs.packageName },
                overlayPid = st.overlayPid.ifBlank { if (prefs.pid > 0) prefs.pid.toString() else "" },
                overlayToken = st.overlayToken.ifBlank { prefs.token },
                selectedTypeLabel = computeSelectedTypeLabel(),
                currentSpeedRate = currentSpeedRate,
                speedTelemetryText = computeSpeedTelemetryText()
            )
        }
    }

    private fun syncHeaderAndFields(connected: Boolean? = null) {
        if (connected != null) {
            isConnected = connected
        }
        if (prefs.pid > 0 && prefs.packageName.isNotBlank() && cachedAttachedPkg != prefs.packageName) {
            resolveAttachedAppLabelAndIconAsync(prefs.packageName)
        }
        val pkgMatch = prefs.pid > 0 && prefs.packageName.isNotBlank() && cachedAttachedPkg == prefs.packageName
        uiState.update { st ->
            st.copy(
                isConnected = isConnected,
                attachedPid = prefs.pid,
                attachedPackage = prefs.packageName,
                attachedLabel = if (pkgMatch) cachedAttachedLabel else st.attachedLabel,
                attachedIcon = if (pkgMatch) cachedAttachedIcon else null,
                overlayPackage = st.overlayPackage.ifBlank { prefs.packageName },
                overlayPid = st.overlayPid.ifBlank { if (prefs.pid > 0) prefs.pid.toString() else "" },
                overlayToken = st.overlayToken.ifBlank { prefs.token },
                selectedTypeLabel = computeSelectedTypeLabel(),
                currentSpeedRate = currentSpeedRate,
                speedTelemetryText = computeSpeedTelemetryText()
            )
        }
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

    private fun applyStealthToMenuParams(
        allowKeyboardFocus: Boolean = false,
        menuHidden: Boolean = !isMenuVisible
    ) {
        if (!::menuParams.isInitialized) return
        val forceNoImeFocus = menuHidden || prefs.useBuiltInKeyboard || !allowKeyboardFocus
        isMenuKeyboardFocused = !forceNoImeFocus
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (menuHidden) {
            flags = flags or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            if (forceNoImeFocus && prefs.useBuiltInKeyboard) {
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            }
        }
        menuParams.flags = flags
        menuParams.dimAmount = 0f
        menuParams.windowAnimations = 0
        menuParams.setTitle("sys_ui_panel_$stealthWindowTokenSuffix")
    }

    private fun applyStealthProtection() {
        val enabled = prefs.antiDetectMenu
        val bv = bubbleComposeView
        if (bv != null) {
            applyAccessibilityStealth(bv, enabled)
            applyStealthToBubbleParams(isMenuVisible)
            updateBubbleWindowLayout()
        }
        val mv = menuComposeView
        if (mv != null && ::menuParams.isInitialized) {
            applyAccessibilityStealth(mv, enabled)
            applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = !isMenuVisible)
            if (mv.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(mv, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun enableMenuKeyboardFocus() {
        if (prefs.useBuiltInKeyboard || !::menuParams.isInitialized || !isMenuVisible) return
        val mv = menuComposeView ?: return
        if (!isMenuKeyboardFocused) {
            applyStealthToMenuParams(allowKeyboardFocus = true, menuHidden = false)
            if (mv.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(mv, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun restoreMenuNoFocus(skipLayoutUpdate: Boolean = false) {
        val mv = menuComposeView ?: return
        if (!::menuParams.isInitialized) return
        val focused = mv.findFocus()
        if (focused != null) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(focused.windowToken, 0)
            focused.clearFocus()
        }
        if (isMenuKeyboardFocused || (prefs.useBuiltInKeyboard && (menuParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0)) {
            applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = !isMenuVisible)
            if (!skipLayoutUpdate && mv.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(mv, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun logConsole(@Suppress("UNUSED_PARAMETER") msg: String) {
        // Tab Scripts/Console đã được gỡ bỏ theo yêu cầu.
    }
}
