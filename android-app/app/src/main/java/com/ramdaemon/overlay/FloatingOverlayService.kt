package com.ramdaemon.overlay

import android.annotation.SuppressLint
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.ramdaemon.overlay.databinding.OverlayBubbleBinding
import com.ramdaemon.overlay.databinding.OverlayMenuBinding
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
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round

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

    private lateinit var bubbleBinding: OverlayBubbleBinding
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private var dragStartBubbleX = 0
    private var dragStartBubbleY = 0
    private var dragInitialRawX = 0f
    private var dragInitialRawY = 0f
    private var dragMoved = false

    private var menuBinding: OverlayMenuBinding? = null
    private var kbHelper: OverlayKeyboardHelper? = null
    private lateinit var menuParams: WindowManager.LayoutParams

    private var processAdapter: UserAppListAdapter? = null
    private var resultAdapter: ResultAdapter? = null
    private var freezeAdapter: FreezeAdapter? = null

    private var isMenuVisible = false
    private val stealthWindowTokenSuffix = UUID.randomUUID().toString().replace("-", "").take(8)
    private var isMenuKeyboardFocused = false

    // Persistent UI & Domain State across menu reopen
    private var currentTabIndex: Int = 1
    private var isConnected: Boolean? = null
    private var currentScanOp: ScanOp = ScanOp.EXACT
    private var savedScanValue: String = ""
    private var savedProcessSearch: String = ""
    private var processFilterMode: UserAppListAdapter.FilterMode = UserAppListAdapter.FilterMode.ALL
    private var allProcesses: List<UserAppItem> = emptyList()
    private var scanResults: List<MemEntry> = emptyList()
    private var resultsCountText: String = "0 matches"
    private var memoryEmptyText: String = "No matches found.\nEnter target value and tap Search."
    private var editorEntries: List<MemEntry> = emptyList()
    private var editorCountText: String = "0 saved"
    private var editorDeleteAllEnabled: Boolean = true
    private var copySameCellBusy: Boolean = false
    private var copyAllBusy: Boolean = false

    private var showingScanEngineSettings: Boolean = false
    private var cachedRegionSizes: Map<String, Long> = emptyMap()
    private var savedCustomRegionFilter: String = ""
    private var savedOverlayPackage: String = ""
    private var savedOverlayPid: String = ""
    private var savedOverlayToken: String = ""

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
    private var isResultsScrolling = false
    private var isEditorScrolling = false

    private val speedPresets = doubleArrayOf(0.1, 1.0, 3.0, 5.0, 10.0, 50.0, 500.0)
    private var currentSpeedRate: Double = 1.0
    private var speedPreviewRate: Double? = null
    private var savedSpeedCustomInput: String = ""
    private var savedSpeedBindAddrInput: String = ""
    private var lastSpeedStatus: SpeedStatus = SpeedStatus()
    private var lastSpeedError: String = ""
    private var lastSpeedCallsSnapshot: Long = 0L
    private var lastSpeedCallsTimeMs: Long = 0L
    private var lastSpeedCallsPerSec: Long = 0L
    private var isSpeedBusy = false
    private var isSpeedInjectBusy = false
    private var isHoldTurboActive = false
    private var holdTurboJob: Job? = null

    private var suppressRegionListeners = false
    private var suppressSettingsListeners = false
    private var suppressSpeedSeekListener = false
    private var suppressSpeedCheckListeners = false
    private var suppressDataTypeListeners = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_UPDATE_BUBBLE_SIZE && ::prefs.isInitialized) {
            renderBubbleUi()
            updateBubbleWindowLayout()
        } else if (intent?.action == ACTION_UPDATE_STEALTH && ::prefs.isInitialized) {
            applyStealthProtection()
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        prefs.lastOverlayError = ""
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        savedOverlayPackage = prefs.packageName
        savedOverlayPid = if (prefs.pid > 0) prefs.pid.toString() else ""
        savedOverlayToken = prefs.token

        try {
            RamDaemonClient.getWorkDir(this)
            setupBubble()
            isRunning = true
            mainHandler.post {
                if (isRunning && menuBinding == null) {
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
        serviceScope.cancel()
        destroyMenuView()
        try {
            if (::bubbleBinding.isInitialized && bubbleBinding.root.isAttachedToWindow) {
                windowManager.removeView(bubbleBinding.root)
            }
        } catch (_: Exception) {
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBubble() {
        val themedContext = ContextThemeWrapper(this, R.style.Theme_RamDaemonOverlay)
        bubbleBinding = OverlayBubbleBinding.inflate(LayoutInflater.from(themedContext))

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        bubbleBinding.bubbleRoot.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartBubbleX = bubbleParams.x
                    dragStartBubbleY = bubbleParams.y
                    dragInitialRawX = event.rawX
                    dragInitialRawY = event.rawY
                    dragMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - dragInitialRawX).toInt()
                    val dy = (event.rawY - dragInitialRawY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        dragMoved = true
                    }
                    if (dragMoved) {
                        val screenW = resources.displayMetrics.widthPixels
                        val screenH = resources.displayMetrics.heightPixels
                        val bubbleW = bubbleBinding.root.width.takeIf { it > 0 } ?: dpToPx(prefs.bubbleSizeDp)
                        val bubbleH = bubbleBinding.root.height.takeIf { it > 0 } ?: dpToPx(prefs.bubbleSizeDp)
                        bubbleParams.x = (dragStartBubbleX + dx).coerceIn(0, (screenW - bubbleW).coerceAtLeast(0))
                        bubbleParams.y = (dragStartBubbleY + dy).coerceIn(0, (screenH - bubbleH).coerceAtLeast(0))
                        updateBubbleWindowLayout()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragMoved) {
                        prefs.bubbleX = bubbleParams.x
                        prefs.bubbleY = bubbleParams.y
                    } else {
                        showMenu()
                    }
                    true
                }
                else -> false
            }
        }

        bubbleBinding.btnMiniSpeedDown.setOnClickListener { stepSpeedPreset(-1) }
        bubbleBinding.btnMiniSpeedUp.setOnClickListener { stepSpeedPreset(+1) }
        bubbleBinding.btnMiniSpeedReset.setOnClickListener { applySpeedRate(1.0) }
        bubbleBinding.tvMiniSpeedValue.setOnClickListener {
            showMenu()
            selectMainTab(3)
        }

        bubbleBinding.btnMiniHoldTurbo.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    startHoldTurbo()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    stopHoldTurbo()
                    true
                }
                else -> true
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

        renderBubbleUi()
        applyStealthToBubbleParams(menuIsOpen = false)
        applyAccessibilityStealth(bubbleBinding.root, prefs.antiDetectMenu)
        windowManager.addView(bubbleBinding.root, bubbleParams)
    }

    private fun renderBubbleUi() {
        if (!::bubbleBinding.isInitialized) return
        val density = resources.displayMetrics.density
        val bubbleDp = prefs.bubbleSizeDp.coerceIn(44, 112)
        val bubblePx = (bubbleDp * density).toInt()
        val logoPx = (bubbleDp * 0.68f * density).toInt()
        val dotPx = (bubbleDp * 0.20f).coerceAtLeast(8f).let { (it * density).toInt() }

        bubbleBinding.bubbleRoot.layoutParams = bubbleBinding.bubbleRoot.layoutParams.apply {
            width = bubblePx
            height = bubblePx
        }
        bubbleBinding.bubbleLogo.layoutParams = bubbleBinding.bubbleLogo.layoutParams.apply {
            width = logoPx
            height = logoPx
        }
        bubbleBinding.bubbleStatusDot.layoutParams = bubbleBinding.bubbleStatusDot.layoutParams.apply {
            width = dotPx
            height = dotPx
        }

        val dotRes = when (isConnected) {
            true -> R.drawable.bg_dot_emerald_cyan_border
            false -> R.drawable.bg_dot_amber_cyan_border
            null -> R.drawable.bg_dot_bubble_cyan_border
        }
        bubbleBinding.bubbleStatusDot.setBackgroundResource(dotRes)

        val rateLabel = formatSpeedRateLabel(currentSpeedRate)
        val (_, tierColorRes) = speedTierNameAndColorRes(currentSpeedRate)
        val tierColor = ContextCompat.getColor(this, tierColorRes)

        val showSpeedBadge = abs(currentSpeedRate - 1.0) > 0.01
        bubbleBinding.tvBubbleSpeedBadge.visibility = if (showSpeedBadge) View.VISIBLE else View.GONE
        if (showSpeedBadge) {
            val isHyper = currentSpeedRate >= 100.0
            bubbleBinding.tvBubbleSpeedBadge.text = rateLabel
            bubbleBinding.tvBubbleSpeedBadge.setBackgroundResource(
                if (isHyper) R.drawable.bg_speed_preset_hyper else R.drawable.bg_speed_preset_active
            )
            bubbleBinding.tvBubbleSpeedBadge.setTextColor(
                if (isHyper) Color.WHITE else ContextCompat.getColor(this, R.color.rd_bg_dark)
            )
        }

        bubbleBinding.layoutBubbleMiniSpeed.visibility = if (prefs.speedMiniHud) View.VISIBLE else View.GONE
        bubbleBinding.tvMiniSpeedValue.text = rateLabel
        bubbleBinding.tvMiniSpeedValue.setTextColor(tierColor)

        bubbleBinding.layoutBubbleMiniHold.visibility = if (prefs.speedHoldTurbo) View.VISIBLE else View.GONE
        if (isHoldTurboActive) {
            bubbleBinding.btnMiniHoldTurbo.text = formatSpeedRateLabel(prefs.speedBurstRate)
            bubbleBinding.btnMiniHoldTurbo.setBackgroundResource(R.drawable.bg_hold_turbo_active)
            bubbleBinding.btnMiniHoldTurbo.setTextColor(Color.WHITE)
        } else {
            bubbleBinding.btnMiniHoldTurbo.text = "⚡"
            bubbleBinding.btnMiniHoldTurbo.background = null
            bubbleBinding.btnMiniHoldTurbo.setTextColor(ContextCompat.getColor(this, R.color.rd_accent_red))
        }
        bubbleBinding.bubbleRoot.requestLayout()
    }

    private fun dpToPx(dp: Int): Int {
        val clamped = dp.coerceIn(44, 112)
        return (clamped * resources.displayMetrics.density).toInt()
    }

    private fun updateBubbleWindowLayout() {
        if (!::bubbleBinding.isInitialized || !::bubbleParams.isInitialized) return
        if (bubbleBinding.root.isAttachedToWindow) {
            try {
                windowManager.updateViewLayout(bubbleBinding.root, bubbleParams)
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createFreshMenuView(): OverlayMenuBinding {
        val themedContext = ContextThemeWrapper(this, R.style.Theme_RamDaemonOverlay)
        val b = OverlayMenuBinding.inflate(LayoutInflater.from(themedContext))

        b.root.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                restoreMenuNoFocus()
            }
            false
        }

        val helper = OverlayKeyboardHelper(
            context = themedContext,
            binding = b,
            onRequestSystemFocus = { enableMenuKeyboardFocus() },
            onRestoreNoFocus = { restoreMenuNoFocus() },
            onProcessSearchChanged = { query ->
                savedProcessSearch = query
                processAdapter?.applyFilter(query)
            }
        )
        helper.bind()
        kbHelper = helper

        // Restore persisted text fields
        helper.setFieldTextProgrammatically(KbFieldId.PROCESS_SEARCH, savedProcessSearch)
        helper.setFieldTextProgrammatically(KbFieldId.SCAN_VALUE, savedScanValue)
        helper.setFieldTextProgrammatically(KbFieldId.SPEED_CUSTOM, savedSpeedCustomInput)
        helper.setFieldTextProgrammatically(KbFieldId.SPEED_BIND_ADDR, savedSpeedBindAddrInput)
        helper.setFieldTextProgrammatically(KbFieldId.CUSTOM_REGION_FILTER, savedCustomRegionFilter)
        helper.setFieldTextProgrammatically(KbFieldId.OVERLAY_PACKAGE, savedOverlayPackage)
        helper.setFieldTextProgrammatically(KbFieldId.OVERLAY_PID, savedOverlayPid)
        helper.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, savedOverlayToken)
        helper.applyKeyboardMode(prefs.useBuiltInKeyboard)

        // Header & Navigation
        b.menuHeader.setOnClickListener { restoreMenuNoFocus() }
        b.pillPidStatus.setOnClickListener { selectMainTab(0) }
        b.pillHeaderSpeed.setOnClickListener { selectMainTab(3) }
        b.btnMinimize.setOnClickListener { hideMenu() }

        b.btnTabProcesses.setOnClickListener { selectMainTab(0) }
        b.btnTabMemory.setOnClickListener { selectMainTab(1) }
        b.btnTabEditor.setOnClickListener { selectMainTab(2) }
        b.btnTabSpeed.setOnClickListener { selectMainTab(3) }
        b.btnTabSettings.setOnClickListener { selectMainTab(4) }

        // Tab 0: Processes
        val pAdapter = UserAppListAdapter(themedContext).apply {
            onKillClick = { item -> killAppProcess(item) }
            setFilterMode(processFilterMode)
            submitList(allProcesses)
            applyFilter(savedProcessSearch)
        }
        processAdapter = pAdapter
        b.lvProcesses.adapter = pAdapter
        b.lvProcesses.setOnItemClickListener { _, _, position, _ ->
            if (position in 0 until pAdapter.count) {
                val item = pAdapter.getItem(position)
                prefs.packageName = item.packageName
                prefs.pid = item.pid
                prefs.token = ""
                savedOverlayPackage = prefs.packageName
                savedOverlayPid = if (item.pid > 0) item.pid.toString() else ""
                savedOverlayToken = ""
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PACKAGE, savedOverlayPackage)
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PID, savedOverlayPid)
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, "")
                restoreMenuNoFocus()
                autoResolveAndStart()
            }
        }
        b.btnDetachTarget.setOnClickListener {
            prefs.packageName = ""
            prefs.pid = 0
            prefs.token = ""
            savedOverlayPackage = ""
            savedOverlayPid = ""
            savedOverlayToken = ""
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PACKAGE, "")
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PID, "")
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, "")
            syncHeaderAndFields(false)
        }
        b.btnRefreshProcesses.setOnClickListener { loadProcessesList() }
        b.btnFilterAll.setOnClickListener {
            processFilterMode = UserAppListAdapter.FilterMode.ALL
            processAdapter?.setFilterMode(processFilterMode)
            renderProcessesFilterButtons(b)
        }
        b.btnFilterUser.setOnClickListener {
            processFilterMode = UserAppListAdapter.FilterMode.USER
            processAdapter?.setFilterMode(processFilterMode)
            renderProcessesFilterButtons(b)
        }

        // Tab 1: Memory
        val rAdapter = ResultAdapter { entry -> openAddressActionSheet(entry) }
        resultAdapter = rAdapter
        b.rvResults.layoutManager = LinearLayoutManager(themedContext)
        b.rvResults.adapter = rAdapter
        b.rvResults.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                isResultsScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
            }
        })

        b.btnAddSearchSlot.setOnClickListener { performResetScan() }
        b.btnUndo.setOnClickListener { runDaemonCommand("undo") { refreshResults() } }
        b.btnResetScan.setOnClickListener { performResetScan() }
        b.btnToggleLiveMemory.setOnClickListener { toggleLiveAutoRefresh() }
        b.btnRefreshResults.setOnClickListener { refreshResults() }
        b.btnMemoryEditAll.setOnClickListener {
            if (scanResults.isEmpty()) {
                logConsole("Chưa có kết quả tìm được để sửa")
                return@setOnClickListener
            }
            openBatchEditSheet(fromEditor = false)
        }
        b.btnMemoryCopySameCell.setOnClickListener { copyResultsToEditor(onlySameCell = true) }
        b.btnMemoryCopyAll.setOnClickListener { copyResultsToEditor(onlySameCell = false) }
        b.btnWatchStop.setOnClickListener {
            stopWatchPolling()
            runDaemonCommand("watch_stop")
        }
        b.btnOperatorInfo.setOnClickListener {
            b.tvOperatorHint.text = currentScanOp.hint
        }
        b.btnScanOperator.setOnClickListener { showOperatorPicker() }
        b.btnOpenDataTypes.setOnClickListener { openDataTypesSheet() }
        b.btnNextScan.setOnClickListener { performNextScan() }
        b.btnNewSearch.setOnClickListener { performNewSearch() }

        // Inline Operator Picker Overlay
        b.operatorPickerOverlay.setOnClickListener { b.operatorPickerOverlay.visibility = View.GONE }
        b.operatorPickerCard.setOnClickListener { }
        b.btnOpPickerClose.setOnClickListener { b.operatorPickerOverlay.visibility = View.GONE }
        val opMapping = listOf(
            b.opItemExact to ScanOp.EXACT,
            b.opItemChanged to ScanOp.CHANGED,
            b.opItemUnchanged to ScanOp.UNCHANGED,
            b.opItemIncreased to ScanOp.INCREASED,
            b.opItemDecreased to ScanOp.DECREASED,
            b.opItemUnknown to ScanOp.UNKNOWN
        )
        opMapping.forEach { (row, op) ->
            row.setOnClickListener {
                currentScanOp = op
                b.operatorPickerOverlay.visibility = View.GONE
                renderMemoryOperatorUi(b)
            }
        }

        // Tab 2: Editor
        val fAdapter = FreezeAdapter(
            onDeleteClick = { entry ->
                val tArg = entry.typeName.trim()
                val rmCmd = if (tArg.isNotEmpty()) "freeze_remove ${entry.addrHex} $tArg" else "freeze_remove ${entry.addrHex}"
                runDaemonCommand(rmCmd) { refreshFreezeList() }
            },
            onItemClick = { entry -> openAddressActionSheet(entry) },
            onFreezeToggle = { entry, checked ->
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
        )
        freezeAdapter = fAdapter
        b.rvFreeze.layoutManager = LinearLayoutManager(themedContext)
        b.rvFreeze.adapter = fAdapter
        b.rvFreeze.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                isEditorScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
            }
        })

        b.btnEditorDeleteAll.setOnClickListener { performEditorDeleteAll() }
        b.btnEditorEditAll.setOnClickListener { openBatchEditSheet(fromEditor = true) }
        b.btnEditorFreezeAll.setOnClickListener {
            runDaemonCommand("freeze_start") { refreshFreezeList() }
        }
        b.btnEditorUnfreezeAll.setOnClickListener {
            runDaemonCommand("freeze_stop") { refreshFreezeList() }
        }
        b.btnToggleLiveEditor.setOnClickListener { toggleLiveAutoRefresh() }
        b.btnRefreshEditor.setOnClickListener { refreshFreezeList() }

        // Tab 3: Speed
        b.btnSpeedReset1x.setOnClickListener { applySpeedRate(1.0) }
        b.btnSpeedEnableWrap.setOnClickListener { performSpeedEnableWrap() }
        b.btnSpeedRefreshStatus.setOnClickListener { refreshSpeedStatus() }
        b.btnSpeedDisableWrap.setOnClickListener { performSpeedDisableWrap() }

        b.btnSpeedPreset01.setOnClickListener { applySpeedRate(0.1) }
        b.btnSpeedPreset1.setOnClickListener { applySpeedRate(1.0) }
        b.btnSpeedPreset3.setOnClickListener { applySpeedRate(3.0) }
        b.btnSpeedPreset5.setOnClickListener { applySpeedRate(5.0) }
        b.btnSpeedPreset10.setOnClickListener { applySpeedRate(10.0) }
        b.btnSpeedPreset50.setOnClickListener { applySpeedRate(50.0) }
        b.btnSpeedPreset500.setOnClickListener { applySpeedRate(500.0) }

        b.btnSpeedStepDown.setOnClickListener { stepSpeedPreset(-1) }
        b.btnSpeedStepUp.setOnClickListener { stepSpeedPreset(+1) }
        b.seekSpeedRate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (suppressSpeedSeekListener || !fromUser) return
                val rate = sliderPosToSpeedRate(progress / 1000f)
                speedPreviewRate = rate
                renderSpeedHeroDisplay(b)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val target = speedPreviewRate ?: currentSpeedRate
                speedPreviewRate = null
                applySpeedRate(target)
            }
        })

        b.btnSpeedApplyCustom.setOnClickListener {
            val raw = b.etSpeedCustom.text?.toString()?.trim()?.replace(',', '.') ?: ""
            savedSpeedCustomInput = raw
            val rate = raw.toDoubleOrNull()
            if (rate == null || rate < 0.05 || rate > 1000.0) {
                lastSpeedError = "Nhập tốc độ hợp lệ từ 0.1 đến 500 (tối đa 1000)"
                renderSpeedUi()
                return@setOnClickListener
            }
            applySpeedRate(rate)
        }

        b.btnBurstRate50.setOnClickListener { selectBurstRate(50.0) }
        b.btnBurstRate100.setOnClickListener { selectBurstRate(100.0) }
        b.btnBurstRate500.setOnClickListener { selectBurstRate(500.0) }
        b.cbSpeedHoldTurbo.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSpeedCheckListeners) return@setOnCheckedChangeListener
            prefs.speedHoldTurbo = isChecked
            renderBubbleUi()
        }
        b.cbSpeedHookSleep.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSpeedCheckListeners) return@setOnCheckedChangeListener
            if (prefs.speedHookSleep != isChecked) {
                prefs.speedHookSleep = isChecked
                if (lastSpeedStatus.clockActive) {
                    applySpeedRate(currentSpeedRate)
                }
            }
        }
        b.cbSpeedMiniHud.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSpeedCheckListeners) return@setOnCheckedChangeListener
            if (prefs.speedMiniHud != isChecked) {
                prefs.speedMiniHud = isChecked
                renderBubbleUi()
            }
        }
        b.btnSpeedBindAddr.setOnClickListener { performSpeedBindAddr() }
        b.btnSpeedUnbindAddr.setOnClickListener {
            runDaemonCommand("speed_unbind") {
                savedSpeedBindAddrInput = ""
                kbHelper?.setFieldTextProgrammatically(KbFieldId.SPEED_BIND_ADDR, "")
                lastSpeedError = ""
                refreshSpeedStatus()
            }
        }
        b.btnSpeedBindFromEditor.setOnClickListener { performSpeedBindFromEditor() }

        // Tab 4: Settings
        b.btnToggleSettingsSubView.setOnClickListener {
            showingScanEngineSettings = !showingScanEngineSettings
            renderSettingsSubView(b)
            if (!showingScanEngineSettings) {
                refreshRegionSizesFromDaemon()
            }
        }
        b.btnRegionsAll.setOnClickListener {
            val cur = prefs.selectedRegionMask and 0x1FF
            val allChecked = ALL_MEMORY_REGIONS.all { (cur and it.mask) != 0 }
            val targetMask = if (allChecked) 0x0F else 0x1FF
            prefs.selectedRegionMask = targetMask
            renderRegionsUi(b)
            syncRegionMaskToDaemon(targetMask)
        }
        bindRegionRows(b)

        b.btnOverlayAutoPid.setOnClickListener {
            readEngineInputsIntoPrefs(b)
            autoResolveAndStart()
        }
        b.btnOverlayPing.setOnClickListener {
            readEngineInputsIntoPrefs(b)
            prefs.token = b.etOverlayToken.text?.toString()?.trim().orEmpty()
            savedOverlayToken = prefs.token
            syncHeaderAndFields()
            runDaemonCommand("ping")
        }
        b.btnDaemonStartRoot.setOnClickListener {
            readEngineInputsIntoPrefs(b)
            autoResolveAndStart()
        }
        b.btnDaemonStopRoot.setOnClickListener {
            val pid = b.etOverlayPid.text?.toString()?.trim()?.toIntOrNull() ?: prefs.pid
            if (pid <= 0) {
                logConsole("Chưa có PID để dừng.")
                return@setOnClickListener
            }
            serviceScope.launch {
                val reply = RamDaemonClient.stopDaemon(this@FloatingOverlayService, pid, prefs.useRoot)
                logConsole(reply.output)
                syncHeaderAndFields(false)
            }
        }
        b.cbOverlayAntiDetect.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSettingsListeners) return@setOnCheckedChangeListener
            prefs.antiDetectMenu = isChecked
            applyStealthProtection()
        }
        b.cbOverlayLiveRefresh.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSettingsListeners) return@setOnCheckedChangeListener
            if (prefs.liveAutoRefresh != isChecked) {
                toggleLiveAutoRefresh(isChecked)
            }
        }
        b.seekOverlayBubbleSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val clamped = (44 + progress).coerceIn(44, 112)
                b.tvOverlayBubbleSize.text = "Kích thước nút nổi: $clamped dp"
                if (fromUser && !suppressSettingsListeners) {
                    prefs.bubbleSizeDp = clamped
                    renderBubbleUi()
                    updateBubbleWindowLayout()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        b.rgKeyboardMode.setOnCheckedChangeListener { _, checkedId ->
            if (suppressSettingsListeners) return@setOnCheckedChangeListener
            val useBuiltIn = checkedId == R.id.rbKeyboardBuiltIn
            prefs.useBuiltInKeyboard = useBuiltIn
            kbHelper?.applyKeyboardMode(useBuiltIn)
            renderKeyboardModeRadioColors(b)
            if (useBuiltIn) {
                restoreMenuNoFocus()
            } else {
                kbHelper?.hide()
            }
        }
        b.btnCloseService.setOnClickListener { mainHandler.post { stopSelf() } }

        // Action Sheet
        b.actionSheetOverlay.setOnClickListener { dismissSheet() }
        b.actionSheetCard.setOnClickListener { }
        b.btnSheetTopClose.setOnClickListener { dismissSheet() }
        b.btnSheetClose.setOnClickListener { dismissSheet() }
        b.btnSheetFreeze.setOnClickListener { performSheetFreeze() }
        b.btnSheetWatch.setOnClickListener { performSheetWatch() }
        b.btnSheetWriteRoot.setOnClickListener { performSheetWrite() }
        b.btnSheetCopyAddr.setOnClickListener { performSheetCopyAddr() }
        b.btnApplyBatchEdit.setOnClickListener { performApplyBatchEdit() }

        bindDataTypeSheet(b)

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
        applyAccessibilityStealth(b.root, prefs.antiDetectMenu)

        // Initial render of all sections
        renderTabs(b)
        renderHeader(b)
        renderProcessesTab(b)
        renderMemoryOperatorUi(b)
        renderMemoryResults(b)
        renderMemoryCopyButtons(b)
        renderLiveBadges(b)
        renderEditorTab(b)
        renderSpeedTab(b)
        renderSettingsTab(b)
        renderActionSheet(b)

        return b
    }

    private fun ensureMenuWindowPrepared(initiallyHidden: Boolean): OverlayMenuBinding {
        val existing = menuBinding
        if (existing != null) {
            if (!existing.root.isAttachedToWindow) {
                applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = initiallyHidden)
                applyAccessibilityStealth(existing.root, prefs.antiDetectMenu)
                existing.root.visibility = if (initiallyHidden) View.GONE else View.VISIBLE
                windowManager.addView(existing.root, menuParams)
            }
            return existing
        }
        val b = createFreshMenuView()
        menuBinding = b
        b.root.visibility = if (initiallyHidden) View.GONE else View.VISIBLE
        applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = initiallyHidden)
        applyAccessibilityStealth(b.root, prefs.antiDetectMenu)
        windowManager.addView(b.root, menuParams)
        return b
    }

    private fun destroyMenuView() {
        val b = menuBinding
        saveMenuInputsBeforeDestroy(b)
        menuBinding = null
        kbHelper = null
        processAdapter = null
        resultAdapter = null
        freezeAdapter = null
        if (b != null && b.root.isAttachedToWindow) {
            try {
                windowManager.removeView(b.root)
            } catch (_: Exception) {
            }
        }
    }

    private fun saveMenuInputsBeforeDestroy(b: OverlayMenuBinding?) {
        if (b == null) return
        savedProcessSearch = b.etProcessSearch.text?.toString().orEmpty()
        savedScanValue = b.etScanValue.text?.toString().orEmpty()
        savedSpeedCustomInput = b.etSpeedCustom.text?.toString().orEmpty()
        savedSpeedBindAddrInput = b.etSpeedBindAddr.text?.toString().orEmpty()
        savedCustomRegionFilter = b.etCustomRegionFilter.text?.toString().orEmpty()
        savedOverlayPackage = b.etOverlayPackage.text?.toString().orEmpty()
        savedOverlayPid = b.etOverlayPid.text?.toString().orEmpty()
        savedOverlayToken = b.etOverlayToken.text?.toString().orEmpty()
    }

    private fun showMenu() {
        if (isMenuVisible) return
        try {
            val wasPrepared = menuBinding?.root?.isAttachedToWindow == true
            val b = ensureMenuWindowPrepared(initiallyHidden = false)
            isMenuVisible = true
            if (wasPrepared) {
                applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = false)
                b.root.visibility = View.VISIBLE
                windowManager.updateViewLayout(b.root, menuParams)
            }

            applyStealthToBubbleParams(menuIsOpen = true)
            bubbleBinding.root.visibility = View.GONE
            updateBubbleWindowLayout()

            syncMenuVisibleUi(b)
            if (currentTabIndex == 0) {
                loadProcessesList()
            }
            updateLiveRefreshLoop()
        } catch (t: Throwable) {
            isMenuVisible = false
            destroyMenuView()
            applyStealthToBubbleParams(menuIsOpen = false)
            bubbleBinding.root.visibility = View.VISIBLE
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
                    when (currentTabIndex) {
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
        if (!isMenuVisible) return
        stopLiveRefreshLoop()
        kbHelper?.hide()
        restoreMenuNoFocus(skipLayoutUpdate = true)
        isMenuVisible = false
        activeSheet = ActiveSheet.NONE

        applyStealthToBubbleParams(menuIsOpen = false)
        bubbleBinding.root.visibility = View.VISIBLE
        updateBubbleWindowLayout()

        menuBinding?.let { b ->
            b.operatorPickerOverlay.visibility = View.GONE
            renderActionSheet(b)
            b.root.visibility = View.GONE
            applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = true)
            if (b.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(b.root, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun renderActiveTabUi(b: OverlayMenuBinding) {
        when (currentTabIndex) {
            0 -> renderProcessesTab(b)
            1 -> {
                renderMemoryOperatorUi(b)
                renderMemoryCopyButtons(b)
                renderLiveBadges(b)
            }
            2 -> {
                renderEditorTab(b)
                renderLiveBadges(b)
            }
            3 -> renderSpeedTab(b)
            4 -> renderSettingsTab(b)
        }
    }

    private fun selectMainTab(index: Int) {
        currentTabIndex = index
        kbHelper?.hide()
        menuBinding?.let { b ->
            renderTabs(b)
            renderActiveTabUi(b)
        }
        when (index) {
            0 -> loadProcessesList()
            1 -> if (prefs.pid > 0 && prefs.token.isNotBlank()) refreshResults()
            2 -> if (prefs.pid > 0 && prefs.token.isNotBlank()) refreshFreezeList()
            3 -> if (prefs.pid > 0 && prefs.token.isNotBlank()) refreshSpeedStatus() else renderSpeedUi()
            4 -> if (!showingScanEngineSettings) refreshRegionSizesFromDaemon()
        }
        updateLiveRefreshLoop()
    }

    private fun renderHeader(b: OverlayMenuBinding) {
        b.tvHeaderPid.text = if (prefs.pid > 0) "PID: ${prefs.pid}" else "PID: ----"
        b.dotPidStatus.setBackgroundResource(
            if (isConnected == false) R.drawable.bg_dot_amber else R.drawable.bg_dot_emerald
        )
        val (_, tierColorRes) = speedTierNameAndColorRes(currentSpeedRate)
        b.tvHeaderSpeed.text = "⚡ ${formatSpeedRateLabel(currentSpeedRate)}"
        b.tvHeaderSpeed.setTextColor(ContextCompat.getColor(this, tierColorRes))
    }

    private fun renderTabs(b: OverlayMenuBinding) {
        val tabSpecs = listOf(
            Triple(b.btnTabProcesses, b.ivTabProcesses, b.tvTabProcesses),
            Triple(b.btnTabMemory, b.ivTabMemory, b.tvTabMemory),
            Triple(b.btnTabEditor, b.ivTabEditor, b.tvTabEditor),
            Triple(b.btnTabSpeed, b.ivTabSpeed, b.tvTabSpeed),
            Triple(b.btnTabSettings, b.ivTabSettings, b.tvTabSettings)
        )
        val pages = listOf(b.tabProcesses, b.tabMemory, b.tabEditor, b.tabSpeed, b.tabSettings)
        val cyan = ContextCompat.getColor(this, R.color.rd_accent_cyan)
        val secondary = ContextCompat.getColor(this, R.color.rd_text_secondary)

        tabSpecs.forEachIndexed { i, (container, icon, label) ->
            val active = i == currentTabIndex
            container.setBackgroundResource(if (active) R.drawable.bg_card_selected else R.drawable.bg_card_glass)
            icon.setColorFilter(if (active) cyan else secondary)
            label.setTextColor(if (active) cyan else secondary)
            pages[i].visibility = if (active) View.VISIBLE else View.GONE
        }
    }

    private fun renderProcessesTab(b: OverlayMenuBinding) {
        b.tvAttachedTitle.text = when {
            prefs.pid > 0 && prefs.packageName.isNotBlank() -> {
                if (cachedAttachedPkg == prefs.packageName) cachedAttachedLabel
                else prefs.packageName.trim().substringBefore(':').substringBefore(' ').substringAfterLast('.')
                    .ifEmpty { prefs.packageName }
            }
            prefs.pid > 0 -> "Attached Target"
            else -> "No Target Attached"
        }
        val icon = if (prefs.pid > 0 && prefs.packageName.isNotBlank() && cachedAttachedPkg == prefs.packageName) {
            cachedAttachedIcon
        } else {
            null
        }
        if (icon != null) {
            b.ivAttachedIcon.setImageDrawable(icon)
            b.ivAttachedIcon.visibility = View.VISIBLE
        } else {
            b.ivAttachedIcon.visibility = View.GONE
        }
        b.tvAttachedPidBadge.text = if (prefs.pid > 0) "PID ${prefs.pid}" else "NONE"
        renderProcessesFilterButtons(b)
    }

    private fun renderProcessesFilterButtons(b: OverlayMenuBinding) {
        val allCount = allProcesses.size
        val userCount = allProcesses.count { !it.isSystemApp }
        b.btnFilterAll.text = "ALL ($allCount)"
        b.btnFilterUser.text = "USER ($userCount)"

        val allActive = processFilterMode == UserAppListAdapter.FilterMode.ALL
        b.btnFilterAll.setBackgroundResource(if (allActive) R.drawable.bg_pill_teal else R.drawable.bg_card_glass)
        b.btnFilterAll.setTextColor(
            ContextCompat.getColor(this, if (allActive) R.color.rd_text_primary else R.color.rd_text_secondary)
        )

        val userActive = processFilterMode == UserAppListAdapter.FilterMode.USER
        b.btnFilterUser.setBackgroundResource(if (userActive) R.drawable.bg_pill_teal else R.drawable.bg_card_glass)
        b.btnFilterUser.setTextColor(
            ContextCompat.getColor(this, if (userActive) R.color.rd_text_primary else R.color.rd_text_secondary)
        )
    }

    private fun showOperatorPicker() {
        val b = menuBinding ?: return
        val opRows = listOf(
            b.opItemExact to ScanOp.EXACT,
            b.opItemChanged to ScanOp.CHANGED,
            b.opItemUnchanged to ScanOp.UNCHANGED,
            b.opItemIncreased to ScanOp.INCREASED,
            b.opItemDecreased to ScanOp.DECREASED,
            b.opItemUnknown to ScanOp.UNKNOWN
        )
        opRows.forEach { (row, op) ->
            row.setBackgroundResource(
                if (op == currentScanOp) R.drawable.bg_card_selected else R.drawable.bg_input
            )
        }
        b.operatorPickerOverlay.visibility = View.VISIBLE
    }

    private fun renderMemoryOperatorUi(b: OverlayMenuBinding) {
        b.btnScanOperator.text = "${currentScanOp.symbol} ▾"
        b.tvOperatorHint.text = currentScanOp.hint
    }

    private fun renderMemoryResults(b: OverlayMenuBinding, highlightChanges: Boolean = false) {
        b.tvResultsCount.text = resultsCountText
        resultAdapter?.submit(scanResults, highlightChanges)
        val watching = watchJob?.isActive == true
        if (watching) {
            b.scrollWatchValues.visibility = View.VISIBLE
            b.btnWatchStop.visibility = View.VISIBLE
            b.rvResults.visibility = View.GONE
            b.tvMemoryEmpty.visibility = View.GONE
        } else if (scanResults.isEmpty()) {
            b.scrollWatchValues.visibility = View.GONE
            b.btnWatchStop.visibility = View.GONE
            b.rvResults.visibility = View.GONE
            b.tvMemoryEmpty.visibility = View.VISIBLE
            b.tvMemoryEmpty.text = memoryEmptyText
        } else {
            b.scrollWatchValues.visibility = View.GONE
            b.btnWatchStop.visibility = View.GONE
            b.rvResults.visibility = View.VISIBLE
            b.tvMemoryEmpty.visibility = View.GONE
        }
    }

    private fun renderMemoryCopyButtons(b: OverlayMenuBinding) {
        b.btnMemoryCopySameCell.isEnabled = !copySameCellBusy
        b.btnMemoryCopySameCell.alpha = if (copySameCellBusy) 0.55f else 1f
        b.btnMemoryCopyAll.isEnabled = !copyAllBusy
        b.btnMemoryCopyAll.alpha = if (copyAllBusy) 0.55f else 1f
    }

    private fun renderLiveBadges(b: OverlayMenuBinding) {
        val enabled = prefs.liveAutoRefresh
        val text = if (enabled) "● LIVE" else "○ PAUSED"
        val bgRes = if (enabled) R.drawable.bg_badge_emerald else R.drawable.bg_badge_inactive
        val color = ContextCompat.getColor(
            this,
            if (enabled) R.color.rd_accent_emerald else R.color.rd_text_secondary
        )
        b.btnToggleLiveMemory.text = text
        b.btnToggleLiveMemory.setBackgroundResource(bgRes)
        b.btnToggleLiveMemory.setTextColor(color)

        b.btnToggleLiveEditor.text = text
        b.btnToggleLiveEditor.setBackgroundResource(bgRes)
        b.btnToggleLiveEditor.setTextColor(color)
    }

    private fun renderEditorTab(b: OverlayMenuBinding, highlightChanges: Boolean = false) {
        b.tvEditorCount.text = editorCountText
        freezeAdapter?.submit(editorEntries, highlightChanges)
        val empty = editorEntries.isEmpty()
        b.layoutEditorEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        b.rvFreeze.visibility = if (empty) View.GONE else View.VISIBLE
        b.btnEditorDeleteAll.isEnabled = editorDeleteAllEnabled
        b.btnEditorDeleteAll.alpha = if (editorDeleteAllEnabled) 1f else 0.55f
    }

    private fun startWatchPolling() {
        if (watchJob?.isActive == true) return
        menuBinding?.let { b ->
            b.tvWatchValues.text = "Đang chờ giá trị..."
            renderMemoryResults(b)
        }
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
                    menuBinding?.tvWatchValues?.text = txt
                }
                delay(16L)
            }
        }
    }

    private fun stopWatchPolling() {
        watchJob?.cancel()
        watchJob = null
        menuBinding?.let { renderMemoryResults(it) }
        updateLiveRefreshLoop()
    }

    private fun stopLiveRefreshLoop() {
        liveRefreshJob?.cancel()
        liveRefreshJob = null
    }

    private fun toggleLiveAutoRefresh(newValue: Boolean = !prefs.liveAutoRefresh) {
        prefs.liveAutoRefresh = newValue
        menuBinding?.let { b ->
            renderLiveBadges(b)
            suppressSettingsListeners = true
            b.cbOverlayLiveRefresh.isChecked = newValue
            suppressSettingsListeners = false
        }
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

    private fun killAppProcess(item: UserAppItem) {
        serviceScope.launch {
            val reply = RamDaemonClient.killProcess(prefs.useRoot, item.pid)
            logConsole(reply.output)
            if (reply.ok && prefs.pid == item.pid) {
                prefs.pid = 0
                prefs.token = ""
                prefs.packageName = ""
                savedOverlayPid = ""
                savedOverlayToken = ""
                savedOverlayPackage = ""
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PID, "")
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, "")
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PACKAGE, "")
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
            allProcesses = apps
            processAdapter?.submitList(apps)
            menuBinding?.let { renderProcessesFilterButtons(it) }
        }
    }

    private fun performNewSearch() {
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
                resultsCountText = "Snapshot $mbText ($snapType)"
                memoryEmptyText =
                    "Đã chụp snapshot $mbText ($snapType).\nVào game làm giá trị thay đổi (hoặc giữ nguyên),\nrồi chọn toán tử (!=, ==, >, <, =) và bấm Next Scan."
                menuBinding?.let { renderMemoryResults(it) }
            }
            return
        }
        val v = (menuBinding?.etScanValue?.text?.toString() ?: savedScanValue).trim()
        savedScanValue = v
        if (v.isEmpty()) {
            logConsole("Nhập giá trị cần tìm")
            return
        }
        memoryEmptyText = "No matches found.\nEnter target value and tap Search."
        runScanWithRegions("scan $typesCsv $v") { refreshResults() }
    }

    private fun performNextScan() {
        if (isScanBusy) return
        val cmd = when (currentScanOp) {
            ScanOp.EXACT -> {
                val v = (menuBinding?.etScanValue?.text?.toString() ?: savedScanValue).trim()
                savedScanValue = v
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
        resultsCountText = "Đang lọc..."
        menuBinding?.tvResultsCount?.text = resultsCountText
        runDaemonCommand(cmd, onFinish = {
            isScanBusy = false
            if (!gotResponse && resultsCountText == "Đang lọc...") {
                resultsCountText = "${scanResults.size} matches"
                menuBinding?.tvResultsCount?.text = resultsCountText
            }
        }) { out ->
            gotResponse = true
            if (out.startsWith("Chua co scan") ||
                out.startsWith("Loi so sanh") ||
                out.startsWith("Dang o dang snapshot")
            ) {
                resultsCountText = "Chưa có dữ liệu"
                menuBinding?.tvResultsCount?.text = resultsCountText
                logConsole(out.lines().firstOrNull() ?: out)
            } else {
                refreshResults()
            }
        }
    }

    private fun performResetScan() {
        runDaemonCommand("reset") {
            scanResults = emptyList()
            resultsCountText = "0 matches"
            memoryEmptyText = "No matches found.\nEnter target value and tap Search."
            menuBinding?.let { renderMemoryResults(it) }
        }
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
        if (onlySameCell) {
            copySameCellBusy = true
        } else {
            copyAllBusy = true
        }
        menuBinding?.let { renderMemoryCopyButtons(it) }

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
                    copySameCellBusy = false
                } else {
                    copyAllBusy = false
                }
                menuBinding?.let { renderMemoryCopyButtons(it) }
            }
        }
    }

    private fun performEditorDeleteAll() {
        val prevItems = editorEntries
        editorEntries = emptyList()
        editorCountText = "0 saved"
        SavedFreezeStore.clear(this, prefs.packageName)
        menuBinding?.let { renderEditorTab(it) }
        if (prefs.pid <= 0) return

        editorDeleteAllEnabled = false
        menuBinding?.let { renderEditorTab(it) }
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
                editorDeleteAllEnabled = true
                menuBinding?.let { renderEditorTab(it) }
            }
        }
    }

    private fun refreshRegionSizesFromDaemon() {
        if (prefs.pid > 0 && prefs.token.isNotBlank()) {
            serviceScope.launch {
                val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "regions_info")
                if (reply.ok) {
                    cachedRegionSizes = RamDaemonClient.parseRegionSizes(reply.output)
                    menuBinding?.let { renderRegionsUi(it) }
                }
            }
        }
    }

    private fun speedRateToSliderProgress(rate: Double): Int {
        val clamped = rate.coerceIn(0.1, 500.0)
        val minLog = log10(0.1)
        val maxLog = log10(500.0)
        val pos = ((log10(clamped) - minLog) / (maxLog - minLog)).coerceIn(0.0, 1.0)
        return (pos * 1000.0).toInt()
    }

    private fun sliderPosToSpeedRate(pos: Float): Double {
        val minLog = log10(0.1)
        val maxLog = log10(500.0)
        val raw = 10.0.pow(minLog + pos.coerceIn(0f, 1f) * (maxLog - minLog))
        for (p in speedPresets) {
            if (abs(raw - p) / p < 0.045) return p
        }
        return when {
            raw < 1.0 -> round(raw * 10.0) / 10.0
            raw < 10.0 -> round(raw * 2.0) / 2.0
            raw < 100.0 -> round(raw)
            else -> (round(raw / 5.0) * 5.0)
        }.coerceIn(0.1, 500.0)
    }

    private fun renderSpeedHeroDisplay(b: OverlayMenuBinding) {
        val displayRate = speedPreviewRate ?: currentSpeedRate
        val displayLabel = formatSpeedRateLabel(displayRate)
        val (tierName, tierColorRes) = speedTierNameAndColorRes(displayRate)
        val tierColor = ContextCompat.getColor(this, tierColorRes)
        b.tvSpeedTierBadge.text = tierName
        b.tvSpeedTierBadge.setTextColor(tierColor)
        b.tvSpeedHeroValue.text = displayLabel
        b.tvSpeedHeroValue.setTextColor(tierColor)
    }

    private fun renderSpeedTab(b: OverlayMenuBinding) {
        renderSpeedHeroDisplay(b)
        b.tvSpeedTelemetry.text = computeSpeedTelemetryText()

        b.btnSpeedEnableWrap.isEnabled = !isSpeedInjectBusy
        b.btnSpeedEnableWrap.alpha = if (isSpeedInjectBusy) 0.55f else 1f
        b.btnSpeedDisableWrap.isEnabled = !isSpeedInjectBusy
        b.btnSpeedDisableWrap.alpha = if (isSpeedInjectBusy) 0.55f else 1f

        val presetButtons = listOf(
            Triple(b.btnSpeedPreset01, 0.1, R.color.rd_accent_blue),
            Triple(b.btnSpeedPreset1, 1.0, R.color.rd_text_primary),
            Triple(b.btnSpeedPreset3, 3.0, R.color.rd_accent_emerald),
            Triple(b.btnSpeedPreset5, 5.0, R.color.rd_accent_emerald),
            Triple(b.btnSpeedPreset10, 10.0, R.color.rd_accent_cyan),
            Triple(b.btnSpeedPreset50, 50.0, R.color.rd_accent_amber),
            Triple(b.btnSpeedPreset500, 500.0, R.color.rd_accent_red)
        )
        presetButtons.forEach { (btn, presetVal, idleColorRes) ->
            val isActive = abs(currentSpeedRate - presetVal) / max(presetVal, 0.1) < 0.02
            if (isActive) {
                val isHyper = presetVal >= 100.0
                btn.setBackgroundResource(
                    if (isHyper) R.drawable.bg_speed_preset_hyper else R.drawable.bg_speed_preset_active
                )
                btn.setTextColor(
                    if (isHyper) Color.WHITE else ContextCompat.getColor(this, R.color.rd_bg_dark)
                )
            } else {
                btn.setBackgroundResource(R.drawable.bg_speed_preset_normal)
                btn.setTextColor(ContextCompat.getColor(this, idleColorRes))
            }
        }

        val displayRate = speedPreviewRate ?: currentSpeedRate
        suppressSpeedSeekListener = true
        b.seekSpeedRate.progress = speedRateToSliderProgress(displayRate)
        suppressSpeedSeekListener = false

        val burst = prefs.speedBurstRate
        val burstButtons = listOf(
            Triple(b.btnBurstRate50, 50.0, R.color.rd_accent_amber),
            Triple(b.btnBurstRate100, 100.0, R.color.rd_accent_cyan),
            Triple(b.btnBurstRate500, 500.0, R.color.rd_accent_red)
        )
        burstButtons.forEach { (btn, rateVal, idleColorRes) ->
            val active = abs(burst - rateVal) < 1.0
            if (active && rateVal >= 500.0) {
                btn.setBackgroundResource(R.drawable.bg_speed_preset_hyper)
                btn.setTextColor(Color.WHITE)
            } else if (active) {
                btn.setBackgroundResource(R.drawable.bg_pill_teal)
                btn.setTextColor(ContextCompat.getColor(this, R.color.rd_accent_cyan))
            } else {
                btn.setBackgroundResource(R.drawable.bg_button_secondary)
                btn.setTextColor(ContextCompat.getColor(this, idleColorRes))
            }
        }

        val burstStr = formatSpeedRateLabel(burst)
        b.tvHoldTurboHint.text = "Nhấn giữ nút ⚡ cạnh nút nổi để chạy $burstStr, buông tay lập tức về 1x"
        b.cbSpeedHoldTurbo.text = "Hiện nút ⚡ cạnh nút nổi (giữ $burstStr, buông về 1x)"

        suppressSpeedCheckListeners = true
        b.cbSpeedHoldTurbo.isChecked = prefs.speedHoldTurbo
        b.cbSpeedHookSleep.isChecked = prefs.speedHookSleep
        b.cbSpeedMiniHud.isChecked = prefs.speedMiniHud
        suppressSpeedCheckListeners = false
    }

    private fun renderSpeedUi() {
        renderBubbleUi()
        menuBinding?.let { b ->
            renderHeader(b)
            renderSpeedTab(b)
        }
    }

    private fun selectBurstRate(rate: Double) {
        prefs.speedBurstRate = rate
        renderSpeedUi()
    }

    private fun startHoldTurbo() {
        if (prefs.pid <= 0 || isHoldTurboActive) return
        isHoldTurboActive = true
        renderBubbleUi()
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
                renderSpeedUi()
            } else if (!reply.ok || parsed == null) {
                isHoldTurboActive = false
                val err = reply.output.trim().removePrefix("SPEED_ERR").trim()
                    .ifEmpty { "Chưa kích hoạt Speed Engine hoặc chưa gắn TimeScale" }
                lastSpeedError = err
                renderSpeedUi()
            }
        }
    }

    private fun stopHoldTurbo() {
        if (!isHoldTurboActive) return
        isHoldTurboActive = false
        holdTurboJob?.cancel()
        val sleepFlag = if (prefs.speedHookSleep) 1 else 0
        currentSpeedRate = 1.0
        renderSpeedUi()
        if (prefs.pid <= 0 || prefs.token.isBlank()) return
        holdTurboJob = serviceScope.launch {
            val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "speed_set 1 $sleepFlag")
            val parsed = RamDaemonClient.parseSpeedReply(reply.output)
            if (reply.ok && parsed != null) {
                lastSpeedStatus = parsed
                currentSpeedRate = parsed.rate
                renderSpeedUi()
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
            return menuBinding?.tvSpeedTelemetry?.text?.toString()
                ?: "Đang xử lý Speed Engine..."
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
                if (stateChanged) {
                    if (parsed.clockActive || parsed.boundActive) {
                        currentSpeedRate = parsed.rate
                    }
                    renderSpeedUi()
                } else {
                    menuBinding?.tvSpeedTelemetry?.text = computeSpeedTelemetryText()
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
                        currentSpeedRate = parsed.rate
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
                    currentSpeedRate = parsed.rate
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
        isSpeedInjectBusy = true
        menuBinding?.let { b ->
            b.tvSpeedTelemetry.text =
                "Đang tiêm nóng Speed Engine vào PID ${if (prefs.pid > 0) prefs.pid else "..."} (không restart)..."
            b.btnSpeedEnableWrap.isEnabled = false
            b.btnSpeedEnableWrap.alpha = 0.55f
            b.btnSpeedDisableWrap.isEnabled = false
            b.btnSpeedDisableWrap.alpha = 0.55f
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
                renderSpeedUi()
            }
        }
    }

    private fun performSpeedDisableWrap() {
        if (prefs.pid <= 0) {
            logConsole("Chưa chọn tiến trình để tắt Hook")
            return
        }
        isSpeedInjectBusy = true
        menuBinding?.let { b ->
            b.tvSpeedTelemetry.text = "Đang tắt Speed Engine an toàn trên PID ${prefs.pid}..."
            b.btnSpeedEnableWrap.isEnabled = false
            b.btnSpeedEnableWrap.alpha = 0.55f
            b.btnSpeedDisableWrap.isEnabled = false
            b.btnSpeedDisableWrap.alpha = 0.55f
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
                savedSpeedBindAddrInput = ""
                kbHelper?.setFieldTextProgrammatically(KbFieldId.SPEED_BIND_ADDR, "")
            } finally {
                isSpeedInjectBusy = false
                renderSpeedUi()
            }
        }
    }

    private fun performSpeedBindAddr() {
        val addr = (menuBinding?.etSpeedBindAddr?.text?.toString() ?: savedSpeedBindAddrInput).trim()
        savedSpeedBindAddrInput = addr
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
        val first = editorEntries.firstOrNull()
        if (first == null) {
            lastSpeedError = "Tab Editor đang trống — hãy tìm và thêm ô nhớ TimeScale vào Editor trước"
            renderSpeedUi()
            return
        }
        val typeArg = first.typeName.ifBlank { "f32" }
        savedSpeedBindAddrInput = first.addrHex
        kbHelper?.setFieldTextProgrammatically(KbFieldId.SPEED_BIND_ADDR, first.addrHex)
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

    // --- Tab 4: Settings & Regions ---

    private data class RegionUiTriple(
        val mask: Int,
        val key: String,
        val row: LinearLayout,
        val cb: CheckBox,
        val tvSize: TextView
    )

    private fun regionTriples(b: OverlayMenuBinding): List<RegionUiTriple> = listOf(
        RegionUiTriple(1 shl 0, "anon", b.rowRegAnon, b.cbRegAnon, b.tvRegSizeAnon),
        RegionUiTriple(1 shl 1, "cpp_alloc", b.rowRegCppAlloc, b.cbRegCppAlloc, b.tvRegSizeCppAlloc),
        RegionUiTriple(1 shl 2, "cpp_bss", b.rowRegCppBss, b.cbRegCppBss, b.tvRegSizeCppBss),
        RegionUiTriple(1 shl 3, "cpp_data", b.rowRegCppData, b.cbRegCppData, b.tvRegSizeCppData),
        RegionUiTriple(1 shl 4, "java_heap", b.rowRegJavaHeap, b.cbRegJavaHeap, b.tvRegSizeJavaHeap),
        RegionUiTriple(1 shl 5, "stack", b.rowRegStack, b.cbRegStack, b.tvRegSizeStack),
        RegionUiTriple(1 shl 6, "ashmem", b.rowRegAshmem, b.cbRegAshmem, b.tvRegSizeAshmem),
        RegionUiTriple(1 shl 7, "native_libs", b.rowRegNativeLibs, b.cbRegNativeLibs, b.tvRegSizeNativeLibs),
        RegionUiTriple(1 shl 8, "files", b.rowRegFiles, b.cbRegFiles, b.tvRegSizeFiles)
    )

    private fun bindRegionRows(b: OverlayMenuBinding) {
        regionTriples(b).forEach { triple ->
            triple.cb.setOnCheckedChangeListener { _, isChecked ->
                if (suppressRegionListeners) return@setOnCheckedChangeListener
                onToggleRegionMask(triple.mask, isChecked)
            }
            triple.row.setOnClickListener {
                triple.cb.isChecked = !triple.cb.isChecked
            }
        }
    }

    private fun onToggleRegionMask(mask: Int, checked: Boolean) {
        val cur = prefs.selectedRegionMask and 0x1FF
        val next = if (checked) (cur or mask) else (cur and mask.inv())
        if (next > 0) {
            prefs.selectedRegionMask = next
            syncRegionMaskToDaemon(next)
        }
        menuBinding?.let { renderRegionsUi(it) }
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

    private fun renderRegionsUi(b: OverlayMenuBinding) {
        val mask = prefs.selectedRegionMask and 0x1FF
        val selectedCount = ALL_MEMORY_REGIONS.count { (mask and it.mask) != 0 }
        val selectedTotalBytes = ALL_MEMORY_REGIONS
            .filter { (mask and it.mask) != 0 }
            .sumOf { cachedRegionSizes[it.key] ?: 0L }
        b.tvRegionsSummary.text = String.format(
            Locale.US,
            "✓ %d • %.2f MB",
            selectedCount,
            selectedTotalBytes / (1024.0 * 1024.0)
        )

        val cyan = ContextCompat.getColor(this, R.color.rd_accent_cyan)
        val primary = ContextCompat.getColor(this, R.color.rd_text_primary)
        suppressRegionListeners = true
        regionTriples(b).forEach { t ->
            val checked = (mask and t.mask) != 0
            t.cb.isChecked = checked
            t.cb.setTextColor(if (checked) cyan else primary)
            t.row.setBackgroundResource(if (checked) R.drawable.bg_card_selected else R.drawable.bg_card_glass)
            val szBytes = cachedRegionSizes[t.key] ?: 0L
            t.tvSize.text = String.format(Locale.US, "%.2f MB ⌄", szBytes / (1024.0 * 1024.0))
        }
        suppressRegionListeners = false
    }

    private fun renderSettingsSubView(b: OverlayMenuBinding) {
        val showEngine = showingScanEngineSettings
        b.tvSettingsHeaderTitle.text = if (showEngine) "Scan Engine" else "Memory Regions"
        b.tvRegionsSummary.visibility = if (showEngine) View.GONE else View.VISIBLE
        b.btnRegionsAll.visibility = if (showEngine) View.GONE else View.VISIBLE
        b.tvToggleSettingsLabel.text = if (showEngine) "Regions" else "Scan Engine"
        b.layoutSettingsRegions.visibility = if (showEngine) View.GONE else View.VISIBLE
        b.layoutSettingsEngine.visibility = if (showEngine) View.VISIBLE else View.GONE
    }

    private fun renderKeyboardModeRadioColors(b: OverlayMenuBinding) {
        val cyan = ContextCompat.getColor(this, R.color.rd_accent_cyan)
        val secondary = ContextCompat.getColor(this, R.color.rd_text_secondary)
        val useBuiltIn = prefs.useBuiltInKeyboard
        b.rbKeyboardBuiltIn.setTextColor(if (useBuiltIn) cyan else secondary)
        b.rbKeyboardSystem.setTextColor(if (!useBuiltIn) cyan else secondary)
    }

    private fun renderSettingsTab(b: OverlayMenuBinding) {
        renderSettingsSubView(b)
        renderRegionsUi(b)

        suppressSettingsListeners = true
        b.cbOverlayAntiDetect.isChecked = prefs.antiDetectMenu
        b.cbOverlayLiveRefresh.isChecked = prefs.liveAutoRefresh
        val bubbleDp = prefs.bubbleSizeDp.coerceIn(44, 112)
        b.tvOverlayBubbleSize.text = "Kích thước nút nổi: $bubbleDp dp"
        b.seekOverlayBubbleSize.progress = bubbleDp - 44
        if (prefs.useBuiltInKeyboard) {
            b.rbKeyboardBuiltIn.isChecked = true
        } else {
            b.rbKeyboardSystem.isChecked = true
        }
        renderKeyboardModeRadioColors(b)
        suppressSettingsListeners = false
    }

    private fun readEngineInputsIntoPrefs(b: OverlayMenuBinding) {
        val pkg = b.etOverlayPackage.text?.toString()?.trim().orEmpty()
        val pid = b.etOverlayPid.text?.toString()?.trim()?.toIntOrNull() ?: 0
        savedOverlayPackage = pkg
        savedOverlayPid = if (pid > 0) pid.toString() else ""
        prefs.packageName = pkg
        prefs.pid = pid
    }

    // --- Action Sheets ---

    private fun openAddressActionSheet(entry: MemEntry) {
        selectedAddressForSheet = entry.addrHex
        selectedTypeForSheet = entry.typeName.ifBlank { prefs.selectedType }
        activeSheet = ActiveSheet.EDIT_SINGLE
        menuBinding?.let { b ->
            b.tvSheetTitle.text = entry.addrHex
            b.tvSheetSub.text = "Value: ${entry.valueStr} ($selectedTypeForSheet)"
            b.tvSheetSub.visibility = View.VISIBLE
            kbHelper?.setFieldTextProgrammatically(KbFieldId.SHEET_NEW_VALUE, entry.valueStr)
            b.btnSheetWriteRoot.text = "Ghi $selectedTypeForSheet 1 lần (Write)"
            renderActionSheet(b)
        }
    }

    private fun openBatchEditSheet(fromEditor: Boolean = false) {
        batchEditFromEditor = fromEditor
        val editorCount = editorEntries.size
        activeSheet = ActiveSheet.BATCH_EDIT
        menuBinding?.let { b ->
            b.tvSheetTitle.text = "Edit All Values"
            b.tvSheetSub.text = if (fromEditor && editorCount > 0) {
                "Sửa $editorCount mục trong tab Editor"
            } else {
                "Sửa tối đa 150 kết quả tìm được"
            }
            b.tvSheetSub.visibility = View.VISIBLE
            renderActionSheet(b)
        }
    }

    private fun openDataTypesSheet() {
        val savedSet = getSelectedDataTypesList().map { normalizeTypeForSheetCheckbox(it) }.toMutableSet()
        draftDataTypes = savedSet
        activeSheet = ActiveSheet.DATA_TYPES
        menuBinding?.let { b ->
            b.tvSheetTitle.text = "Select Data Types"
            b.tvSheetSub.text = "Chọn kiểu dữ liệu tìm kiếm"
            b.tvSheetSub.visibility = View.VISIBLE
            renderDataTypeCheckboxes(b)
            renderActionSheet(b)
        }
    }

    private fun dismissSheet() {
        kbHelper?.hide()
        restoreMenuNoFocus()
        activeSheet = ActiveSheet.NONE
        menuBinding?.let { renderActionSheet(it) }
    }

    private fun renderActionSheet(b: OverlayMenuBinding) {
        when (activeSheet) {
            ActiveSheet.NONE -> {
                b.actionSheetOverlay.visibility = View.GONE
            }
            ActiveSheet.EDIT_SINGLE -> {
                b.actionSheetOverlay.visibility = View.VISIBLE
                b.sheetEditSection.visibility = View.VISIBLE
                b.sheetBatchEditSection.visibility = View.GONE
                b.sheetDataTypesSection.visibility = View.GONE
                b.btnSheetClose.visibility = View.VISIBLE
            }
            ActiveSheet.BATCH_EDIT -> {
                b.actionSheetOverlay.visibility = View.VISIBLE
                b.sheetEditSection.visibility = View.GONE
                b.sheetBatchEditSection.visibility = View.VISIBLE
                b.sheetDataTypesSection.visibility = View.GONE
                b.btnSheetClose.visibility = View.VISIBLE
            }
            ActiveSheet.DATA_TYPES -> {
                b.actionSheetOverlay.visibility = View.VISIBLE
                b.sheetEditSection.visibility = View.GONE
                b.sheetBatchEditSection.visibility = View.GONE
                b.sheetDataTypesSection.visibility = View.VISIBLE
                b.btnSheetClose.visibility = View.GONE
                renderDataTypeCheckboxes(b)
            }
        }
    }

    private fun dataTypeCheckboxes(b: OverlayMenuBinding): List<Pair<String, CheckBox>> = listOf(
        "BYTE" to b.cbTypeByte,
        "SHORT" to b.cbTypeShort,
        "FLOAT16" to b.cbTypeFloat16,
        "INT" to b.cbTypeInt,
        "LONG" to b.cbTypeLong,
        "FLOAT" to b.cbTypeFloat,
        "DOUBLE" to b.cbTypeDouble,
        "BIGDOUBLE" to b.cbTypeBigDouble,
        "OBSCURED_INT" to b.cbTypeObscuredInt,
        "OBSCURED_FLOAT" to b.cbTypeObscuredFloat
    )

    private fun bindDataTypeSheet(b: OverlayMenuBinding) {
        val cyanTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.rd_accent_cyan))
        dataTypeCheckboxes(b).forEach { (key, cb) ->
            cb.buttonTintList = cyanTint
            cb.setOnCheckedChangeListener { _, isChecked ->
                if (suppressDataTypeListeners) return@setOnCheckedChangeListener
                if (isChecked) draftDataTypes.add(key) else draftDataTypes.remove(key)
                renderDataTypeCheckboxes(b)
            }
        }

        b.btnTypePresetAll.setOnClickListener {
            draftDataTypes = ALL_DATA_TYPES.map { it.key }.toMutableSet()
            renderDataTypeCheckboxes(b)
        }
        b.btnTypePresetInts.setOnClickListener {
            draftDataTypes = mutableSetOf("BYTE", "SHORT", "INT", "LONG", "OBSCURED_INT")
            renderDataTypeCheckboxes(b)
        }
        b.btnTypePresetFloats.setOnClickListener {
            draftDataTypes = mutableSetOf("FLOAT16", "FLOAT", "DOUBLE", "BIGDOUBLE", "OBSCURED_FLOAT")
            renderDataTypeCheckboxes(b)
        }
        b.btnTypePresetSpec.setOnClickListener {
            draftDataTypes = mutableSetOf("OBSCURED_INT", "OBSCURED_FLOAT")
            renderDataTypeCheckboxes(b)
        }
        b.btnTypePresetReset.setOnClickListener {
            draftDataTypes = mutableSetOf("INT")
            renderDataTypeCheckboxes(b)
        }
        b.btnTypesCancel.setOnClickListener { dismissSheet() }
        b.btnTypesOk.setOnClickListener {
            val chosen = draftDataTypes.toList()
            if (chosen.isEmpty()) {
                b.tvTypesSelectedCount.text = "Chọn ít nhất 1 kiểu!"
                return@setOnClickListener
            }
            prefs.selectedTypesCsv = chosen.joinToString(",")
            prefs.selectedType = chosen.first()
            updateRegionAndTypeUi()
            dismissSheet()
        }
    }

    private fun renderDataTypeCheckboxes(b: OverlayMenuBinding) {
        val cyan = ContextCompat.getColor(this, R.color.rd_accent_cyan)
        val primary = ContextCompat.getColor(this, R.color.rd_text_primary)
        suppressDataTypeListeners = true
        dataTypeCheckboxes(b).forEach { (key, cb) ->
            val checked = key in draftDataTypes
            cb.isChecked = checked
            cb.setBackgroundResource(if (checked) R.drawable.bg_input_active else R.drawable.bg_input)
            cb.setTextColor(if (checked) cyan else primary)
        }
        suppressDataTypeListeners = false
        b.tvTypesSelectedCount.text = "${draftDataTypes.size} / 10 selected"
    }

    private fun performSheetFreeze() {
        val addr = selectedAddressForSheet ?: return
        val newVal = menuBinding?.etSheetNewValue?.text?.toString()?.trim().orEmpty()
        if (newVal.isEmpty()) return
        val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
        dismissSheet()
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
        dismissSheet()
        runDaemonCommand("watch $targetType $addr") {
            startWatchPolling()
        }
    }

    private fun performSheetWrite() {
        val addr = selectedAddressForSheet ?: return
        val newVal = menuBinding?.etSheetNewValue?.text?.toString()?.trim().orEmpty()
        if (newVal.isEmpty()) return
        val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
        dismissSheet()
        runDaemonCommand("write $addr $targetType $newVal") {
            refreshResults()
        }
    }

    private fun performSheetCopyAddr() {
        val addr = selectedAddressForSheet ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ram_addr", addr))
        dismissSheet()
    }

    private fun performApplyBatchEdit() {
        val newVal = menuBinding?.etBatchEditVal?.text?.toString()?.trim().orEmpty()
        if (newVal.isEmpty()) {
            menuBinding?.tvSheetSub?.text = "Nhập giá trị mới"
            return
        }
        dismissSheet()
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
        val list = prefs.selectedTypesCsv
            .split(",")
            .map { normalizeTypeForScan(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        return if (list.isEmpty()) listOf(normalizeTypeForScan(prefs.selectedType)) else list
    }

    private fun updateRegionAndTypeUi() {
        val types = getSelectedDataTypesList()
        val label = when {
            types.size == 1 -> "Type: ${types[0]}"
            types.size == 2 -> "Type: ${types[0]}, ${types[1]}"
            else -> "Type: ${types.size}/10"
        }
        menuBinding?.tvSelectedTypeLabel?.text = label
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
                savedOverlayPid = res.pid.toString()
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PID, savedOverlayPid)
            } else {
                prefs.pid = 0
                prefs.token = ""
                savedOverlayPid = ""
                savedOverlayToken = ""
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PID, "")
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, "")
            }
            if (res.token.isNotBlank() && res.ok) {
                prefs.token = res.token
                savedOverlayToken = res.token
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, savedOverlayToken)
            } else {
                prefs.token = ""
                savedOverlayToken = ""
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, "")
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
                savedOverlayPid = ""
                savedOverlayToken = ""
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PID, "")
                kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, "")
            }
        }
    }

    private fun applyResultsOutput(output: String, highlightChanges: Boolean) {
        if (output.startsWith("Dang o dang snapshot")) {
            val mbMatch = Regex("([0-9.]+)\\s+MB").find(output)
            val mbText = mbMatch?.groupValues?.get(1)?.let { "$it MB" } ?: "OK"
            scanResults = emptyList()
            resultsCountText = "Snapshot $mbText"
            memoryEmptyText =
                "Đã chụp snapshot $mbText.\nVào game làm giá trị thay đổi (hoặc giữ nguyên),\nrồi chọn toán tử (!=, ==, >, <, =) và bấm Next Scan."
            menuBinding?.let { renderMemoryResults(it) }
            return
        }
        val (items, summary) = RamDaemonClient.parseAddressValueLines(output)
        scanResults = items
        if (items.isEmpty()) {
            memoryEmptyText = "No matches found.\nEnter target value and tap Search."
        }
        val totalMatch = Regex("-- tong\\s+(\\d+)").find(output)?.groupValues?.get(1)?.toLongOrNull()
        resultsCountText = when {
            totalMatch != null && totalMatch > items.size ->
                "${items.size} / $totalMatch matches"
            summary.isNotEmpty() ->
                "${items.size} matches · ${summary.replace("\n", " ")}"
            else ->
                "${items.size} matches"
        }
        menuBinding?.let { renderMemoryResults(it, highlightChanges) }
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
        if (!isMenuVisible || currentTabIndex != 1 || isScanBusy || isResultsScrolling) return
        if (watchJob?.isActive == true) return
        applyResultsOutput(reply.output, highlightChanges = true)
    }

    private fun applyFreezeListOutput(output: String, highlightChanges: Boolean) {
        val (items, _) = RamDaemonClient.parseAddressValueLines(output)
        editorEntries = items
        editorCountText = "${items.size} saved"
        menuBinding?.let { renderEditorTab(it, highlightChanges) }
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
        if (!isMenuVisible || currentTabIndex != 2 || isScanBusy || isEditorScrolling) return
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
            savedOverlayPid = res.pid.toString()
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PID, savedOverlayPid)
        }
        if (res.token.isNotBlank()) {
            prefs.token = res.token
            savedOverlayToken = res.token
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, savedOverlayToken)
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
        resultsCountText = "Đang quét..."
        menuBinding?.tvResultsCount?.text = resultsCountText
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
                    resultsCountText = "Scan lỗi"
                    menuBinding?.tvResultsCount?.text = resultsCountText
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
                menuBinding?.let { renderProcessesTab(it) }
            }
        }
    }

    private fun syncMenuVisibleUi(b: OverlayMenuBinding) {
        if (prefs.pid > 0 && prefs.packageName.isNotBlank() && cachedAttachedPkg != prefs.packageName) {
            resolveAttachedAppLabelAndIconAsync(prefs.packageName)
        }
        if (savedOverlayPackage.isBlank() && prefs.packageName.isNotBlank()) {
            savedOverlayPackage = prefs.packageName
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PACKAGE, savedOverlayPackage)
        }
        if (savedOverlayPid.isBlank() && prefs.pid > 0) {
            savedOverlayPid = prefs.pid.toString()
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PID, savedOverlayPid)
        }
        if (savedOverlayToken.isBlank() && prefs.token.isNotBlank()) {
            savedOverlayToken = prefs.token
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, savedOverlayToken)
        }
        updateRegionAndTypeUi()
        renderTabs(b)
        renderHeader(b)
        renderActiveTabUi(b)
    }

    private fun syncHeaderAndFields(connected: Boolean? = null) {
        if (connected != null) {
            isConnected = connected
        }
        if (prefs.pid > 0 && prefs.packageName.isNotBlank() && cachedAttachedPkg != prefs.packageName) {
            resolveAttachedAppLabelAndIconAsync(prefs.packageName)
        }

        if (savedOverlayPackage.isBlank() && prefs.packageName.isNotBlank()) {
            savedOverlayPackage = prefs.packageName
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PACKAGE, savedOverlayPackage)
        }
        if (savedOverlayPid.isBlank() && prefs.pid > 0) {
            savedOverlayPid = prefs.pid.toString()
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_PID, savedOverlayPid)
        }
        if (savedOverlayToken.isBlank() && prefs.token.isNotBlank()) {
            savedOverlayToken = prefs.token
            kbHelper?.setFieldTextProgrammatically(KbFieldId.OVERLAY_TOKEN, savedOverlayToken)
        }

        if (!isMenuVisible) {
            renderBubbleUi()
            return
        }
        updateRegionAndTypeUi()
        menuBinding?.let { b ->
            renderHeader(b)
            renderActiveTabUi(b)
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
        if (::bubbleBinding.isInitialized) {
            applyAccessibilityStealth(bubbleBinding.root, enabled)
            applyStealthToBubbleParams(isMenuVisible)
            updateBubbleWindowLayout()
        }
        val mb = menuBinding
        if (mb != null && ::menuParams.isInitialized) {
            applyAccessibilityStealth(mb.root, enabled)
            applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = !isMenuVisible)
            if (mb.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(mb.root, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun enableMenuKeyboardFocus() {
        if (prefs.useBuiltInKeyboard || !::menuParams.isInitialized || !isMenuVisible) return
        val mb = menuBinding ?: return
        if (!isMenuKeyboardFocused) {
            applyStealthToMenuParams(allowKeyboardFocus = true, menuHidden = false)
            if (mb.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(mb.root, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun restoreMenuNoFocus(skipLayoutUpdate: Boolean = false) {
        val mb = menuBinding ?: return
        if (!::menuParams.isInitialized) return
        val focused = mb.root.findFocus()
        if (focused != null) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(focused.windowToken, 0)
            focused.clearFocus()
        }
        if (isMenuKeyboardFocused || (prefs.useBuiltInKeyboard && (menuParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0)) {
            applyStealthToMenuParams(allowKeyboardFocus = false, menuHidden = !isMenuVisible)
            if (!skipLayoutUpdate && mb.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(mb.root, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun logConsole(@Suppress("UNUSED_PARAMETER") msg: String) {
        // Tab Scripts/Console đã được gỡ bỏ theo yêu cầu.
    }
}
