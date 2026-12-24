package com.ramdaemon.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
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

class FloatingOverlayService : Service() {

    companion object {
        @Volatile
        var isRunning: Boolean = false
            private set

        const val ACTION_UPDATE_BUBBLE_SIZE = "com.ramdaemon.overlay.ACTION_UPDATE_BUBBLE_SIZE"
        const val ACTION_UPDATE_STEALTH = "com.ramdaemon.overlay.ACTION_UPDATE_STEALTH"
        private const val CHANNEL_ID = "ramdaemon_overlay_channel"
        private const val NOTIF_ID = 1001
        private const val LIVE_REFRESH_INTERVAL_MS = 500L
    }

    private enum class ScanOp(val symbol: String, val hint: String) {
        EXACT("=", "Matches addresses equal to the input value"),
        CHANGED("!=", "Matches addresses whose value changed"),
        UNCHANGED("==", "Matches addresses whose value stayed unchanged"),
        INCREASED(">", "Matches addresses whose value increased"),
        DECREASED("<", "Matches addresses whose value decreased"),
        UNKNOWN("?", "Captures unknown initial snapshot across selected regions")
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private lateinit var prefs: AppPrefs

    private lateinit var bubbleBinding: OverlayBubbleBinding
    private lateinit var bubbleParams: WindowManager.LayoutParams

    private lateinit var menuBinding: OverlayMenuBinding
    private lateinit var menuParams: WindowManager.LayoutParams

    private lateinit var resultAdapter: ResultAdapter
    private lateinit var freezeAdapter: FreezeAdapter

    private var selectedAddressForSheet: String? = null
    private var selectedTypeForSheet: String = "INT"
    private var cachedRegionSizes: Map<String, Long> = emptyMap()
    private var isMenuVisible = false
    private var userAppAdapter: UserAppListAdapter? = null
    private var processFilterMode = UserAppListAdapter.FilterMode.ALL
    private enum class KbMode { ABC, NUM, HEX }

    private var currentScanOp = ScanOp.EXACT
    private var showingScanEngineSettings = false
    private var currentTabIndex = 1
    private val stealthWindowTokenSuffix = UUID.randomUUID().toString().replace("-", "").take(8)
    private var isMenuKeyboardFocused = false
    private var activeKbMode = KbMode.NUM
    private var kbShiftEnabled = false
    private var activeKbTarget: EditText? = null
    private var batchEditFromEditor = false
    private var cachedAttachedPkg: String? = null
    private var cachedAttachedLabel: String = ""
    private var cachedAttachedIcon: android.graphics.drawable.Drawable? = null
    private var resolvingAttachedPkg: String? = null
    private var lastAppliedKbMode: Boolean? = null
    private var lastSyncedRegionMask: Int? = null
    private var lastSyncedSessionKey: String? = null
    private var lastRestoredFreezeSessionKey: String? = null
    private var freezeRestoreJob: Job? = null
    private var freezeSaveJob: Job? = null
    private var isForegroundPromoted = false
    private var isScanBusy = false
    private var liveRefreshJob: Job? = null
    private var isResultsScrolling = false
    private var isEditorScrolling = false
    private val speedPresets = doubleArrayOf(0.1, 1.0, 3.0, 5.0, 10.0, 50.0, 500.0)
    private var currentSpeedRate: Double = 1.0
    private var lastSpeedStatus: SpeedStatus = SpeedStatus()
    private var lastSpeedError: String = ""
    private var lastSpeedCallsSnapshot: Long = 0L
    private var lastSpeedCallsTimeMs: Long = 0L
    private var lastSpeedCallsPerSec: Long = 0L
    private var isSpeedBusy = false
    private var isHoldTurboActive = false
    private var holdTurboJob: Job? = null
    private var suppressSpeedSeek = false
    private var suppressSpeedFilterSync = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isForegroundPromoted) {
            promoteToForegroundSafely()
        }
        if (intent?.action == ACTION_UPDATE_BUBBLE_SIZE && ::prefs.isInitialized) {
            val sizeDp = prefs.bubbleSizeDp
            applyBubbleSize(sizeDp)
            if (::menuBinding.isInitialized) {
                menuBinding.seekOverlayBubbleSize.progress = (sizeDp - 44).coerceIn(0, 68)
                menuBinding.tvOverlayBubbleSize.text = "Kích thước nút nổi: $sizeDp dp"
            }
        } else if (intent?.action == ACTION_UPDATE_STEALTH && ::prefs.isInitialized) {
            applyStealthProtection()
            if (::menuBinding.isInitialized) {
                menuBinding.cbOverlayAntiDetect.isChecked = prefs.antiDetectMenu
            }
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        prefs.lastOverlayError = ""
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        try {
            promoteToForegroundSafely()
            RamDaemonClient.getWorkDir(this)
            // Keep onCreate() ultra-lightweight (<15ms) to avoid ForegroundService ANR;
            // overlay_menu.xml is inflated lazily on first showMenu().
            setupBubble()
            isRunning = true
        } catch (t: Throwable) {
            isRunning = false
            val msg = "${t.javaClass.simpleName}: ${t.message ?: "Không thể bật nút nổi"}"
            prefs.lastOverlayError = msg
            Toast.makeText(this, "Lỗi bật nút nổi: $msg", Toast.LENGTH_LONG).show()
            stopSelf()
        }
    }

    private fun promoteToForegroundSafely() {
        try {
            createNotificationChannel()
            val notif = buildNotification()
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                    try {
                        startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                    } catch (_: Throwable) {
                        startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    }
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                }
                else -> {
                    startForeground(NOTIF_ID, notif)
                }
            }
            isForegroundPromoted = true
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        stopLiveRefreshLoop()
        serviceScope.cancel()
        try {
            if (::bubbleBinding.isInitialized && bubbleBinding.root.isAttachedToWindow) {
                windowManager.removeView(bubbleBinding.root)
            }
        } catch (_: Exception) {
        }
        try {
            if (::menuBinding.isInitialized && menuBinding.root.isAttachedToWindow) {
                windowManager.removeView(menuBinding.root)
            }
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rd_logo)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_body))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()
    }

    private fun themedInflater(): LayoutInflater {
        val themedCtx = ContextThemeWrapper(this, R.style.Theme_RamDaemonOverlay)
        return LayoutInflater.from(this).cloneInContext(themedCtx)
    }

    private fun setupBubble() {
        bubbleBinding = OverlayBubbleBinding.inflate(themedInflater())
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
        applyAccessibilityStealth(bubbleBinding.root, true)

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        bubbleBinding.bubbleRoot.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = bubbleParams.x
                    startY = bubbleParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                    }
                    if (moved) {
                        val screenW = resources.displayMetrics.widthPixels
                        val screenH = resources.displayMetrics.heightPixels
                        val bubbleW = bubbleBinding.root.width.takeIf { it > 0 } ?: dpToPx(prefs.bubbleSizeDp)
                        val bubbleH = bubbleBinding.root.height.takeIf { it > 0 } ?: dpToPx(prefs.bubbleSizeDp)
                        bubbleParams.x = (startX + dx).coerceIn(0, (screenW - bubbleW).coerceAtLeast(0))
                        bubbleParams.y = (startY + dy).coerceIn(0, (screenH - bubbleH).coerceAtLeast(0))
                        if (bubbleBinding.root.isAttachedToWindow) {
                            try {
                                windowManager.updateViewLayout(bubbleBinding.root, bubbleParams)
                            } catch (_: Exception) {
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!moved && event.action == MotionEvent.ACTION_UP) {
                        showMenu()
                    } else if (moved) {
                        prefs.bubbleX = bubbleParams.x
                        prefs.bubbleY = bubbleParams.y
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
            if (::menuBinding.isInitialized) selectMainTab(3)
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
        syncBubbleSpeedUi()

        applyBubbleSize(prefs.bubbleSizeDp)
        windowManager.addView(bubbleBinding.root, bubbleParams)
    }

    private fun dpToPx(dp: Int): Int {
        val clamped = dp.coerceIn(44, 112)
        return (clamped * resources.displayMetrics.density).toInt()
    }

    private fun applyBubbleSize(sizeDp: Int) {
        if (!::bubbleBinding.isInitialized || !::bubbleParams.isInitialized) return
        val density = resources.displayMetrics.density
        val sizePx = dpToPx(sizeDp)
        val logoPx = (sizePx * 0.68f).toInt()
        val dotPx = (sizePx * 0.20f).toInt().coerceAtLeast((8 * density).toInt())

        bubbleBinding.bubbleRoot.layoutParams?.let { lp ->
            lp.width = sizePx
            lp.height = sizePx
            bubbleBinding.bubbleRoot.layoutParams = lp
        }
        bubbleBinding.bubbleLogo.layoutParams?.let { lp ->
            lp.width = logoPx
            lp.height = logoPx
            bubbleBinding.bubbleLogo.layoutParams = lp
        }
        bubbleBinding.bubbleStatusDot.layoutParams?.let { lp ->
            lp.width = dotPx
            lp.height = dotPx
            bubbleBinding.bubbleStatusDot.layoutParams = lp
        }

        if (bubbleBinding.root.isAttachedToWindow) {
            try {
                windowManager.updateViewLayout(bubbleBinding.root, bubbleParams)
            } catch (_: Exception) {
            }
        }
    }

    private fun setupMenu() {
        menuBinding = OverlayMenuBinding.inflate(themedInflater())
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
        applyAccessibilityStealth(menuBinding.root, true)

        applyMenuOpacityUi()
        setupMenuDragHeader()
        setupTabs()
        setupProcessesTab()
        setupMemoryTab()
        setupEditorTab()
        setupSpeedTab()
        setupSettingsTab()
        setupRecyclerViews()
        setupActionSheets()
        setupBuiltInKeyboard()
        updateRegionAndTypeUi()

        installStealthFocusHandlers(menuBinding.root)
        applyKeyboardModeToInputs()
        menuBinding.root.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                restoreMenuNoFocus()
            }
            false
        }
    }

    private fun applyMenuOpacityUi() {
        menuBinding.menuRootPanel.setBackgroundColor(Color.argb(128, 10, 17, 26))
    }

    private fun setupMenuDragHeader() {
        menuBinding.menuHeader.setOnClickListener {
            restoreMenuNoFocus()
        }
    }

    private fun showMenu() {
        if (isMenuVisible) return
        try {
            if (!::menuBinding.isInitialized) {
                setupMenu()
            }
            menuParams.width = WindowManager.LayoutParams.MATCH_PARENT
            menuParams.height = WindowManager.LayoutParams.MATCH_PARENT
            menuParams.gravity = Gravity.TOP or Gravity.START
            menuParams.x = 0
            menuParams.y = 0
            syncHeaderAndFields()
            applyStealthToBubbleParams(menuIsOpen = true)
            bubbleBinding.root.visibility = View.GONE
            if (bubbleBinding.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(bubbleBinding.root, bubbleParams)
                } catch (_: Exception) {
                }
            }
            applyStealthToMenuParams(allowKeyboardFocus = false)
            applyAccessibilityStealth(menuBinding.root, prefs.antiDetectMenu)
            if (!menuBinding.root.isAttachedToWindow) {
                windowManager.addView(menuBinding.root, menuParams)
            } else {
                windowManager.updateViewLayout(menuBinding.root, menuParams)
                menuBinding.root.visibility = View.VISIBLE
            }
            isMenuVisible = true
            if (currentTabIndex == 0) {
                loadProcessesList()
            } else if (currentTabIndex == 1 && prefs.pid > 0 && prefs.token.isNotBlank()) {
                refreshResults()
            } else if (currentTabIndex == 2 && prefs.pid > 0 && prefs.token.isNotBlank()) {
                refreshFreezeList()
            } else if (currentTabIndex == 3 && prefs.pid > 0 && prefs.token.isNotBlank()) {
                refreshSpeedStatus()
            }
            updateLiveRefreshLoop()
        } catch (t: Throwable) {
            isMenuVisible = false
            applyStealthToBubbleParams(menuIsOpen = false)
            bubbleBinding.root.visibility = View.VISIBLE
            if (bubbleBinding.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(bubbleBinding.root, bubbleParams)
                } catch (_: Exception) {
                }
            }
            val msg = "Không mở được menu nổi: ${t.javaClass.simpleName}: ${t.message}"
            prefs.lastOverlayError = msg
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            return
        }

        if (prefs.packageName.isNotBlank() && (prefs.pid <= 0 || prefs.token.isBlank())) {
            autoResolveAndStart()
        } else if (prefs.pid > 0 && prefs.token.isNotBlank()) {
            serviceScope.launch {
                val ver = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "version")
                if (!ver.ok || !ver.output.startsWith(RamDaemonClient.DAEMON_VERSION_PREFIX)) {
                    autoResolveAndStart()
                } else {
                    syncHeaderAndFields(true)
                    triggerAutoRestoreSavedFreezesIfNeeded()
                }
            }
        }
    }

    private fun hideMenu() {
        if (!isMenuVisible) return
        stopLiveRefreshLoop()
        hideBuiltInKeyboard()
        restoreMenuNoFocus()
        isMenuVisible = false
        menuBinding.actionSheetOverlay.visibility = View.GONE
        if (menuBinding.root.isAttachedToWindow) {
            windowManager.removeView(menuBinding.root)
        }
        applyStealthToBubbleParams(menuIsOpen = false)
        bubbleBinding.root.visibility = View.VISIBLE
        if (bubbleBinding.root.isAttachedToWindow) {
            try {
                windowManager.updateViewLayout(bubbleBinding.root, bubbleParams)
            } catch (_: Exception) {
            }
        }
    }

    private data class NavTabItem(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView,
        val body: View
    )

    private fun selectMainTab(index: Int) {
        currentTabIndex = index
        hideBuiltInKeyboard()
        val navItems = listOf(
            NavTabItem(menuBinding.btnTabProcesses, menuBinding.ivTabProcesses, menuBinding.tvTabProcesses, menuBinding.tabProcesses),
            NavTabItem(menuBinding.btnTabMemory, menuBinding.ivTabMemory, menuBinding.tvTabMemory, menuBinding.tabMemory),
            NavTabItem(menuBinding.btnTabEditor, menuBinding.ivTabEditor, menuBinding.tvTabEditor, menuBinding.tabEditor),
            NavTabItem(menuBinding.btnTabSpeed, menuBinding.ivTabSpeed, menuBinding.tvTabSpeed, menuBinding.tabSpeed),
            NavTabItem(menuBinding.btnTabSettings, menuBinding.ivTabSettings, menuBinding.tvTabSettings, menuBinding.tabSettings)
        )
        val activeColor = getColor(R.color.rd_accent_cyan)
        val inactiveColor = getColor(R.color.rd_text_secondary)

        navItems.forEachIndexed { i, item ->
            val active = i == index
            item.body.visibility = if (active) View.VISIBLE else View.GONE
            item.label.setTextColor(if (active) activeColor else inactiveColor)
            ImageViewCompat.setImageTintList(
                item.icon,
                ColorStateList.valueOf(if (active) activeColor else inactiveColor)
            )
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

    private fun setupTabs() {
        menuBinding.btnTabProcesses.setOnClickListener { selectMainTab(0) }
        menuBinding.btnTabMemory.setOnClickListener { selectMainTab(1) }
        menuBinding.btnTabEditor.setOnClickListener { selectMainTab(2) }
        menuBinding.btnTabSpeed.setOnClickListener { selectMainTab(3) }
        menuBinding.btnTabSettings.setOnClickListener { selectMainTab(4) }

        menuBinding.pillPidStatus.setOnClickListener { selectMainTab(0) }
        menuBinding.pillHeaderSpeed.setOnClickListener { selectMainTab(3) }
        menuBinding.btnMinimize.setOnClickListener { hideMenu() }

        selectMainTab(1)
    }

    private fun setupProcessesTab() {
        userAppAdapter = UserAppListAdapter(this).also {
            it.onKillClick = { item -> killAppProcess(item) }
        }
        menuBinding.lvProcesses.adapter = userAppAdapter

        menuBinding.etProcessSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                userAppAdapter?.applyFilter(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        menuBinding.btnRefreshProcesses.setOnClickListener { loadProcessesList() }

        menuBinding.btnDetachTarget.setOnClickListener {
            prefs.packageName = ""
            prefs.pid = 0
            prefs.token = ""
            menuBinding.etOverlayPackage.setText("")
            menuBinding.etOverlayPid.setText("")
            menuBinding.etOverlayToken.setText("")
            syncHeaderAndFields(false)
        }

        fun updateFilterButtons(mode: UserAppListAdapter.FilterMode) {
            processFilterMode = mode
            userAppAdapter?.setFilterMode(mode)
            val buttons = listOf(
                UserAppListAdapter.FilterMode.ALL to menuBinding.btnFilterAll,
                UserAppListAdapter.FilterMode.USER to menuBinding.btnFilterUser
            )
            buttons.forEach { (m, btn) ->
                val active = m == mode
                btn.setBackgroundResource(if (active) R.drawable.bg_pill_teal else R.drawable.bg_card_glass)
                btn.setTextColor(getColor(if (active) R.color.rd_text_primary else R.color.rd_text_secondary))
            }
        }

        menuBinding.btnFilterAll.setOnClickListener { updateFilterButtons(UserAppListAdapter.FilterMode.ALL) }
        menuBinding.btnFilterUser.setOnClickListener { updateFilterButtons(UserAppListAdapter.FilterMode.USER) }

        menuBinding.lvProcesses.setOnItemClickListener { _, _, position, _ ->
            val chosen = userAppAdapter?.getItem(position) ?: return@setOnItemClickListener
            prefs.packageName = chosen.packageName
            prefs.pid = chosen.pid
            prefs.token = ""
            menuBinding.etOverlayPackage.setText(prefs.packageName)
            menuBinding.etOverlayPid.setText(if (chosen.pid > 0) chosen.pid.toString() else "")
            menuBinding.etOverlayToken.setText("")
            restoreMenuNoFocus()
            autoResolveAndStart()
        }

        updateFilterButtons(UserAppListAdapter.FilterMode.ALL)
    }

    private var watchJob: Job? = null

    private fun startWatchPolling() {
        if (watchJob?.isActive == true) return
        menuBinding.rvResults.visibility = View.GONE
        menuBinding.tvMemoryEmpty.visibility = View.GONE
        menuBinding.scrollWatchValues.visibility = View.VISIBLE
        menuBinding.btnWatchStop.visibility = View.VISIBLE
        watchJob = serviceScope.launch {
            while (isActive) {
                val pid = prefs.pid
                if (pid > 0) {
                    val rows = RamDaemonClient.readWatchSnapshot(this@FloatingOverlayService, pid)
                    menuBinding.tvWatchValues.text = if (rows.isEmpty()) {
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
        menuBinding.scrollWatchValues.visibility = View.GONE
        menuBinding.btnWatchStop.visibility = View.GONE
        menuBinding.rvResults.visibility = View.VISIBLE
        updateLiveRefreshLoop()
    }

    private fun stopLiveRefreshLoop() {
        liveRefreshJob?.cancel()
        liveRefreshJob = null
    }

    private fun syncLiveRefreshUi() {
        if (!::menuBinding.isInitialized) return
        val enabled = prefs.liveAutoRefresh
        val label = if (enabled) "● LIVE" else "LIVE OFF"
        val bgRes = if (enabled) R.drawable.bg_badge_emerald else R.drawable.bg_button_secondary
        val textColor = getColor(if (enabled) R.color.rd_accent_emerald else R.color.rd_text_secondary)

        menuBinding.btnToggleLiveMemory.text = label
        menuBinding.btnToggleLiveMemory.setBackgroundResource(bgRes)
        menuBinding.btnToggleLiveMemory.setTextColor(textColor)

        menuBinding.btnToggleLiveEditor.text = label
        menuBinding.btnToggleLiveEditor.setBackgroundResource(bgRes)
        menuBinding.btnToggleLiveEditor.setTextColor(textColor)

        if (menuBinding.cbOverlayLiveRefresh.isChecked != enabled) {
            menuBinding.cbOverlayLiveRefresh.isChecked = enabled
        }
    }

    private fun toggleLiveAutoRefresh(newValue: Boolean = !prefs.liveAutoRefresh) {
        prefs.liveAutoRefresh = newValue
        syncLiveRefreshUi()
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
                if (menuBinding.actionSheetOverlay.visibility == View.VISIBLE) continue

                when (currentTabIndex) {
                    1 -> {
                        if (!prefs.liveAutoRefresh) break
                        if (isScanBusy) continue
                        if (watchJob?.isActive == true) continue
                        if (isResultsScrolling) continue
                        if (resultAdapter.itemCount == 0) continue
                        refreshResultsSilent()
                    }
                    2 -> {
                        if (!prefs.liveAutoRefresh) break
                        if (isScanBusy) continue
                        if (isEditorScrolling) continue
                        if (freezeAdapter.itemCount == 0) continue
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
                menuBinding.etOverlayPid.setText("")
                menuBinding.etOverlayToken.setText("")
                menuBinding.etOverlayPackage.setText("")
                syncHeaderAndFields(false)
            }
            loadProcessesList()
        }
    }

    private fun loadProcessesList() {
        serviceScope.launch {
            val apps = UserAppHelper.loadRunningApps(
                this@FloatingOverlayService,
                useRoot = prefs.useRoot
            )
            val adapter = userAppAdapter ?: UserAppListAdapter(this@FloatingOverlayService).also {
                userAppAdapter = it
                menuBinding.lvProcesses.adapter = it
            }
            adapter.submitList(apps)
            adapter.setFilterMode(processFilterMode)
            adapter.applyFilter(menuBinding.etProcessSearch.text?.toString() ?: "")
            menuBinding.btnFilterAll.text = "ALL (${adapter.countAll()})"
            menuBinding.btnFilterUser.text = "USER (${adapter.countUser()})"
        }
    }

    private fun setupMemoryTab() {
        fun applyOperator(op: ScanOp) {
            currentScanOp = op
            menuBinding.btnScanOperator.text = "${op.symbol} ▾"
            menuBinding.tvOperatorHint.text = op.hint
        }

        menuBinding.btnScanOperator.setOnClickListener { anchor ->
            val popup = PopupMenu(ContextThemeWrapper(this, R.style.Theme_RamDaemonOverlay), anchor)
            ScanOp.values().forEachIndexed { idx, op ->
                popup.menu.add(0, idx, idx, "${op.symbol}  ${op.name.lowercase(Locale.US)}")
            }
            popup.setOnMenuItemClickListener { item ->
                val chosen = ScanOp.values().getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
                applyOperator(chosen)
                true
            }
            popup.show()
        }

        menuBinding.btnOperatorInfo.setOnClickListener {
            Toast.makeText(this, currentScanOp.hint, Toast.LENGTH_SHORT).show()
        }

        menuBinding.btnOpenDataTypes.setOnClickListener { openDataTypesSheet() }

        menuBinding.btnNewSearch.setOnClickListener {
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
                    resultAdapter.submit(emptyList())
                    menuBinding.tvResultsCount.text = "Snapshot $mbText ($snapType)"
                    menuBinding.tvMemoryEmpty.text = "Đã chụp snapshot $mbText ($snapType).\nVào game làm giá trị thay đổi (hoặc giữ nguyên),\nrồi chọn toán tử (!=, ==, >, <, =) và bấm Next Scan."
                    menuBinding.tvMemoryEmpty.visibility = View.VISIBLE
                    Toast.makeText(this, "Đã chụp snapshot $mbText ($snapType)", Toast.LENGTH_SHORT).show()
                }
                return@setOnClickListener
            }
            val v = menuBinding.etScanValue.text.toString().trim()
            if (v.isEmpty()) {
                Toast.makeText(this, "Nhập giá trị cần tìm", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            menuBinding.tvMemoryEmpty.text = "No matches found.\nEnter target value and tap Search."
            runScanWithRegions("scan $typesCsv $v") { refreshResults() }
        }

        menuBinding.btnNextScan.setOnClickListener {
            if (isScanBusy) {
                Toast.makeText(this, "Đang quét, vui lòng đợi...", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cmd = when (currentScanOp) {
                ScanOp.EXACT -> {
                    val v = menuBinding.etScanValue.text.toString().trim()
                    if (v.isEmpty()) {
                        Toast.makeText(this, "Nhập giá trị mới để lọc", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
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
            menuBinding.tvResultsCount.text = "Đang lọc..."
            runDaemonCommand(cmd, onFinish = { isScanBusy = false }) { out ->
                if (out.startsWith("Chua co scan") ||
                    out.startsWith("Loi so sanh") ||
                    out.startsWith("Dang o dang snapshot")
                ) {
                    menuBinding.tvResultsCount.text = "Chưa có dữ liệu"
                    Toast.makeText(this, out.lines().firstOrNull() ?: out, Toast.LENGTH_SHORT).show()
                } else {
                    refreshResults()
                }
            }
        }

        menuBinding.btnUndo.setOnClickListener {
            runDaemonCommand("undo") { refreshResults() }
        }

        menuBinding.btnResetScan.setOnClickListener {
            runDaemonCommand("reset") {
                resultAdapter.submit(emptyList())
                menuBinding.tvResultsCount.text = "0 matches"
                menuBinding.tvMemoryEmpty.text = "No matches found.\nEnter target value and tap Search."
                menuBinding.tvMemoryEmpty.visibility = View.VISIBLE
            }
        }

        menuBinding.btnAddSearchSlot.setOnClickListener {
            runDaemonCommand("reset") {
                resultAdapter.submit(emptyList())
                menuBinding.tvResultsCount.text = "0 matches"
                menuBinding.tvMemoryEmpty.text = "No matches found.\nEnter target value and tap Search."
                menuBinding.tvMemoryEmpty.visibility = View.VISIBLE
            }
        }

        menuBinding.btnMemoryEditAll.setOnClickListener {
            if (resultAdapter.getItems().isEmpty()) {
                Toast.makeText(this, "Chưa có kết quả tìm được để sửa", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            openBatchEditSheet(fromEditor = false)
        }

        menuBinding.btnMemoryCopySameCell.setOnClickListener {
            copyResultsToEditor(onlySameCell = true)
        }

        menuBinding.btnMemoryCopyAll.setOnClickListener {
            copyResultsToEditor(onlySameCell = false)
        }

        menuBinding.btnToggleLiveMemory.setOnClickListener { toggleLiveAutoRefresh() }
        menuBinding.btnRefreshResults.setOnClickListener { refreshResults() }
        applyOperator(ScanOp.EXACT)
    }

    private fun copyResultsToEditor(onlySameCell: Boolean) {
        val items = resultAdapter.getItems()
        if (items.isEmpty()) {
            Toast.makeText(this, "Chưa có kết quả tìm được để copy sang Editor", Toast.LENGTH_SHORT).show()
            return
        }
        if (prefs.pid <= 0) {
            Toast.makeText(this, "Chưa kết nối PID", Toast.LENGTH_SHORT).show()
            return
        }
        menuBinding.btnMemoryCopySameCell.isEnabled = false
        menuBinding.btnMemoryCopyAll.isEnabled = false

        val modeArg = if (onlySameCell) "same" else "all"
        serviceScope.launch {
            try {
                if (prefs.token.isBlank()) {
                    reconnectDaemon(forceRestart = false)
                }
                if (prefs.pid <= 0 || prefs.token.isBlank()) {
                    Toast.makeText(
                        this@FloatingOverlayService,
                        "Chưa kết nối được daemon cho PID ${prefs.pid}",
                        Toast.LENGTH_SHORT
                    ).show()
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

                if (!reply.ok) {
                    Toast.makeText(
                        this@FloatingOverlayService,
                        "Lỗi copy sang Editor: ${reply.output.take(100)}",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                val out = reply.output.trim()
                val daemonDidSame = onlySameCell &&
                    out.startsWith("Da copy ") &&
                    out.contains("cung o nho")
                val daemonDidAll = !onlySameCell &&
                    out.startsWith("Da copy toan bo")
                val daemonNoSame = onlySameCell &&
                    out.startsWith("Khong co ket qua nao cung o nho")

                if (daemonNoSame) {
                    Toast.makeText(
                        this@FloatingOverlayService,
                        "Không có kết quả nào cùng ô nhớ (chỉ có ô nhớ lẻ — hãy dùng Copy toàn bộ)",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                if (daemonDidSame || daemonDidAll) {
                    refreshFreezeList()
                    val sameDetailMatch = Regex("Da copy\\s+(\\d+)\\s+gia tri cung o nho \\((\\d+)\\s+dia chi, loc tu\\s+(\\d+)\\s+ket qua\\)").find(out)
                    val allMatch = Regex("Da copy toan bo\\s+(\\d+)").find(out)
                    val msg = when {
                        sameDetailMatch != null ->
                            "Đã copy đủ ${sameDetailMatch.groupValues[1]} giá trị cùng ô nhớ (${sameDetailMatch.groupValues[2]} địa chỉ) sang Editor"
                        allMatch != null ->
                            "Đã copy toàn bộ ${allMatch.groupValues[1]} giá trị sang Editor"
                        else -> out.lines().firstOrNull() ?: "Đã copy sang Editor"
                    }
                    Toast.makeText(this@FloatingOverlayService, msg, Toast.LENGTH_SHORT).show()
                    return@launch
                }

                // Fallback an toàn: chạy lọc trực tiếp từ danh sách đang hiển thị nếu daemon
                // trả về bản cũ, lệnh không hợp lệ, hoặc mất scan state sau khi reconnect.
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
                    Toast.makeText(
                        this@FloatingOverlayService,
                        "Không có kết quả nào cùng ô nhớ (chỉ có ô nhớ lẻ — hãy dùng Copy toàn bộ)",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                if (onlySameCell && !reconnected && out.startsWith("Da copy ")) {
                    // Daemon bản cũ đã bỏ qua tham số 'same' và copy nhầm cả ô nhớ lẻ -> xóa và ghi lại đúng danh sách đã lọc
                    RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "freeze_clear")
                }

                var added = 0
                for (entry in toCopy) {
                    val rawVal = entry.valueStr.trim().let {
                        if (it.isEmpty() || it == "?") "0" else it
                    }
                    val addReply = RamDaemonClient.sendSocketCommand(
                        prefs.pid,
                        prefs.token,
                        "freeze_add ${entry.addrHex} ${entry.typeName} $rawVal"
                    )
                    if (addReply.ok) added++
                }
                refreshFreezeList()
                val msg = if (onlySameCell) {
                    val uniqueAddrs = toCopy.map { it.addrHex.lowercase(Locale.US) }.toSet().size
                    "Đã copy đủ $added giá trị cùng ô nhớ ($uniqueAddrs địa chỉ) sang Editor"
                } else {
                    "Đã copy toàn bộ $added/${items.size} giá trị sang Editor"
                }
                Toast.makeText(this@FloatingOverlayService, msg, Toast.LENGTH_SHORT).show()
            } finally {
                menuBinding.btnMemoryCopySameCell.isEnabled = true
                menuBinding.btnMemoryCopyAll.isEnabled = true
            }
        }
    }

    private fun setupEditorTab() {
        menuBinding.btnEditorDeleteAll.setOnClickListener {
            val prevItems = freezeAdapter.getItems()
            freezeAdapter.submit(emptyList())
            menuBinding.layoutEditorEmpty.visibility = View.VISIBLE
            SavedFreezeStore.clear(this, prefs.packageName)
            if (prefs.pid <= 0) {
                Toast.makeText(this, "Đã xóa danh sách hiển thị", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            menuBinding.btnEditorDeleteAll.isEnabled = false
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
                    Toast.makeText(this@FloatingOverlayService, "Đã xóa toàn bộ danh sách Editor", Toast.LENGTH_SHORT).show()
                } finally {
                    menuBinding.btnEditorDeleteAll.isEnabled = true
                }
            }
        }

        menuBinding.btnEditorEditAll.setOnClickListener {
            openBatchEditSheet(fromEditor = true)
        }

        menuBinding.btnEditorFreezeAll.setOnClickListener {
            runDaemonCommand("freeze_start") {
                refreshFreezeList()
                saveCurrentFreezesForPackage()
            }
        }

        menuBinding.btnEditorUnfreezeAll.setOnClickListener {
            runDaemonCommand("freeze_stop") { refreshFreezeList() }
        }

        menuBinding.btnToggleLiveEditor.setOnClickListener { toggleLiveAutoRefresh() }
        menuBinding.btnRefreshEditor.setOnClickListener { refreshFreezeList() }
    }

    private data class RegionRow(
        val container: LinearLayout,
        val cb: CheckBox,
        val mask: Int,
        val key: String,
        val label: String,
        val sizeView: TextView
    )

    private fun getRegionRows(): List<RegionRow> = listOf(
        RegionRow(menuBinding.rowRegAnon, menuBinding.cbRegAnon, 1 shl 0, "anon", "Anonymous", menuBinding.tvRegSizeAnon),
        RegionRow(menuBinding.rowRegCppAlloc, menuBinding.cbRegCppAlloc, 1 shl 1, "cpp_alloc", "C++ Alloc", menuBinding.tvRegSizeCppAlloc),
        RegionRow(menuBinding.rowRegCppBss, menuBinding.cbRegCppBss, 1 shl 2, "cpp_bss", "C++ BSS", menuBinding.tvRegSizeCppBss),
        RegionRow(menuBinding.rowRegCppData, menuBinding.cbRegCppData, 1 shl 3, "cpp_data", "C++ Data", menuBinding.tvRegSizeCppData),
        RegionRow(menuBinding.rowRegJavaHeap, menuBinding.cbRegJavaHeap, 1 shl 4, "java_heap", "Java Heap", menuBinding.tvRegSizeJavaHeap),
        RegionRow(menuBinding.rowRegStack, menuBinding.cbRegStack, 1 shl 5, "stack", "Stack", menuBinding.tvRegSizeStack),
        RegionRow(menuBinding.rowRegAshmem, menuBinding.cbRegAshmem, 1 shl 6, "ashmem", "Ashmem", menuBinding.tvRegSizeAshmem),
        RegionRow(menuBinding.rowRegNativeLibs, menuBinding.cbRegNativeLibs, 1 shl 7, "native_libs", "Native Libraries", menuBinding.tvRegSizeNativeLibs),
        RegionRow(menuBinding.rowRegFiles, menuBinding.cbRegFiles, 1 shl 8, "files", "Files", menuBinding.tvRegSizeFiles)
    )

    private fun refreshRegionsInlineUi() {
        val rows = getRegionRows()
        var count = 0
        var totalBytes = 0L
        var newMask = 0
        for (row in rows) {
            val sz = cachedRegionSizes[row.key] ?: 0L
            row.sizeView.text = String.format(Locale.US, "%.2f MB ⌄", sz / (1024.0 * 1024.0))
            if (row.cb.isChecked) {
                count++
                totalBytes += sz
                newMask = newMask or row.mask
            }
            row.container.setBackgroundResource(
                if (row.cb.isChecked) R.drawable.bg_card_selected else R.drawable.bg_card_glass
            )
            row.cb.setTextColor(
                getColor(if (row.cb.isChecked) R.color.rd_accent_cyan else R.color.rd_text_primary)
            )
        }
        menuBinding.tvRegionsSummary.text = String.format(
            Locale.US,
            "✓ %d • %.2f MB",
            count,
            totalBytes / (1024.0 * 1024.0)
        )
        if (newMask > 0) {
            prefs.selectedRegionMask = newMask
        }
    }

    private fun refreshRegionSizesFromDaemon() {
        if (prefs.pid > 0 && prefs.token.isNotBlank()) {
            serviceScope.launch {
                val reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, "regions_info")
                if (reply.ok) {
                    cachedRegionSizes = RamDaemonClient.parseRegionSizes(reply.output)
                    refreshRegionsInlineUi()
                }
            }
        }
    }

    private fun formatSpeedLabel(rate: Double): String {
        return when {
            rate >= 100.0 -> "${Math.round(rate)}x"
            Math.abs(rate - Math.round(rate)) < 0.005 -> "${Math.round(rate)}x"
            rate < 1.0 -> String.format(Locale.US, "%.2gx", rate)
            else -> String.format(Locale.US, "%.1fx", rate)
        }
    }

    private fun speedRateToSeekProgress(rate: Double): Int {
        val clamped = rate.coerceIn(0.1, 500.0)
        val minLog = Math.log10(0.1)   // -1.0
        val maxLog = Math.log10(500.0) // ~2.699
        val norm = (Math.log10(clamped) - minLog) / (maxLog - minLog)
        return Math.round(norm * 1000.0).toInt().coerceIn(0, 1000)
    }

    private fun seekProgressToSpeedRate(progress: Int): Double {
        val minLog = Math.log10(0.1)
        val maxLog = Math.log10(500.0)
        val raw = Math.pow(10.0, minLog + (progress.coerceIn(0, 1000) / 1000.0) * (maxLog - minLog))
        for (p in speedPresets) {
            if (Math.abs(raw - p) / p < 0.045) return p
        }
        return when {
            raw < 1.0 -> Math.round(raw * 10.0) / 10.0
            raw < 10.0 -> Math.round(raw * 2.0) / 2.0
            raw < 100.0 -> Math.round(raw).toDouble()
            else -> (Math.round(raw / 5.0) * 5).toDouble()
        }.coerceIn(0.1, 500.0)
    }

    private fun speedTierInfo(rate: Double): Pair<String, Int> {
        return when {
            rate < 0.99 -> "SLOW-MO" to getColor(R.color.rd_accent_blue)
            rate <= 1.01 -> "NORMAL" to getColor(R.color.rd_accent_emerald)
            rate <= 5.01 -> "FAST" to getColor(R.color.rd_accent_emerald)
            rate <= 15.0 -> "TURBO" to getColor(R.color.rd_accent_cyan)
            rate < 200.0 -> "OVERDRIVE" to getColor(R.color.rd_accent_amber)
            else -> "HYPER 500X" to getColor(R.color.rd_accent_red)
        }
    }

    private fun syncBubbleSpeedUi() {
        if (!::bubbleBinding.isInitialized) return
        val label = formatSpeedLabel(currentSpeedRate)
        val (_, tierColor) = speedTierInfo(currentSpeedRate)
        val nonNormal = Math.abs(currentSpeedRate - 1.0) > 0.01
        bubbleBinding.tvBubbleSpeedBadge.visibility = if (nonNormal) View.VISIBLE else View.GONE
        bubbleBinding.tvBubbleSpeedBadge.text = label
        bubbleBinding.tvBubbleSpeedBadge.setBackgroundResource(
            if (currentSpeedRate >= 100.0) R.drawable.bg_speed_preset_hyper
            else R.drawable.bg_speed_preset_active
        )
        bubbleBinding.tvBubbleSpeedBadge.setTextColor(
            if (currentSpeedRate >= 100.0) Color.WHITE else getColor(R.color.rd_bg_dark)
        )

        bubbleBinding.layoutBubbleMiniSpeed.visibility = if (prefs.speedMiniHud) View.VISIBLE else View.GONE
        bubbleBinding.tvMiniSpeedValue.text = label
        bubbleBinding.tvMiniSpeedValue.setTextColor(tierColor)

        val showHold = prefs.speedHoldTurbo
        bubbleBinding.layoutBubbleMiniHold.visibility = if (showHold) View.VISIBLE else View.GONE
        bubbleBinding.btnMiniHoldTurbo.text = if (isHoldTurboActive) formatSpeedLabel(prefs.speedBurstRate) else "⚡"
        bubbleBinding.btnMiniHoldTurbo.setTextColor(
            if (isHoldTurboActive) Color.WHITE else getColor(R.color.rd_accent_red)
        )
        bubbleBinding.btnMiniHoldTurbo.setBackgroundResource(
            if (isHoldTurboActive) R.drawable.bg_speed_preset_hyper else 0
        )
    }

    private fun renderSpeedUi() {
        syncBubbleSpeedUi()
        if (!::menuBinding.isInitialized) return
        val label = formatSpeedLabel(currentSpeedRate)
        val (tierName, tierColor) = speedTierInfo(currentSpeedRate)

        menuBinding.tvHeaderSpeed.text = "⚡ $label"
        menuBinding.tvHeaderSpeed.setTextColor(tierColor)
        menuBinding.tvSpeedHeroValue.text = label
        menuBinding.tvSpeedHeroValue.setTextColor(tierColor)
        menuBinding.tvSpeedTierBadge.text = tierName
        menuBinding.tvSpeedTierBadge.setTextColor(tierColor)

        updateSpeedTelemetryText()

        val presetButtons = listOf(
            0.1 to menuBinding.btnSpeedPreset01,
            1.0 to menuBinding.btnSpeedPreset1,
            3.0 to menuBinding.btnSpeedPreset3,
            5.0 to menuBinding.btnSpeedPreset5,
            10.0 to menuBinding.btnSpeedPreset10,
            50.0 to menuBinding.btnSpeedPreset50,
            500.0 to menuBinding.btnSpeedPreset500
        )
        for ((presetVal, btn) in presetButtons) {
            val isActive = Math.abs(currentSpeedRate - presetVal) / Math.max(presetVal, 0.1) < 0.02
            if (isActive) {
                btn.setBackgroundResource(
                    if (presetVal >= 100.0) R.drawable.bg_speed_preset_hyper
                    else R.drawable.bg_speed_preset_active
                )
                btn.setTextColor(if (presetVal >= 100.0) Color.WHITE else getColor(R.color.rd_bg_dark))
            } else {
                btn.setBackgroundResource(R.drawable.bg_speed_preset_normal)
                val idleColor = when {
                    presetVal < 1.0 -> getColor(R.color.rd_accent_blue)
                    presetVal == 1.0 -> getColor(R.color.rd_text_primary)
                    presetVal <= 5.0 -> getColor(R.color.rd_accent_emerald)
                    presetVal <= 10.0 -> getColor(R.color.rd_accent_cyan)
                    presetVal <= 50.0 -> getColor(R.color.rd_accent_amber)
                    else -> getColor(R.color.rd_accent_red)
                }
                btn.setTextColor(idleColor)
            }
        }

        suppressSpeedSeek = true
        menuBinding.seekSpeedRate.progress = speedRateToSeekProgress(currentSpeedRate)
        suppressSpeedSeek = false
        menuBinding.cbSpeedHookSleep.isChecked = prefs.speedHookSleep
        menuBinding.cbSpeedMiniHud.isChecked = prefs.speedMiniHud

        // Hold-to-Turbo UI sync
        suppressSpeedFilterSync = true
        val curBurst = prefs.speedBurstRate
        val burstBtns = listOf(
            50.0 to menuBinding.btnBurstRate50,
            100.0 to menuBinding.btnBurstRate100,
            500.0 to menuBinding.btnBurstRate500
        )
        for ((r, btn) in burstBtns) {
            val active = Math.abs(curBurst - r) < 1.0
            btn.setBackgroundResource(
                when {
                    active && r >= 500.0 -> R.drawable.bg_speed_preset_hyper
                    active -> R.drawable.bg_pill_teal
                    else -> R.drawable.bg_button_secondary
                }
            )
            btn.setTextColor(
                when {
                    active && r >= 500.0 -> Color.WHITE
                    active -> getColor(R.color.rd_accent_cyan)
                    r >= 500.0 -> getColor(R.color.rd_accent_red)
                    r >= 100.0 -> getColor(R.color.rd_accent_cyan)
                    else -> getColor(R.color.rd_accent_amber)
                }
            )
        }
        menuBinding.tvHoldTurboHint.text =
            "Nhấn giữ nút ⚡ cạnh nút nổi để chạy ${formatSpeedLabel(curBurst)}, buông tay lập tức về 1x"
        menuBinding.cbSpeedHoldTurbo.isChecked = prefs.speedHoldTurbo
        suppressSpeedFilterSync = false
    }

    private fun startHoldTurbo() {
        if (prefs.pid <= 0 || isHoldTurboActive) return
        isHoldTurboActive = true
        syncBubbleSpeedUi()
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
                syncBubbleSpeedUi()
                val err = reply.output.trim().removePrefix("SPEED_ERR").trim()
                    .ifEmpty { "Chưa kích hoạt Speed Engine hoặc chưa gắn TimeScale" }
                Toast.makeText(this@FloatingOverlayService, err, Toast.LENGTH_SHORT).show()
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
            val d = Math.abs(Math.log10(currentSpeedRate.coerceIn(0.1, 500.0)) - Math.log10(speedPresets[i]))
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
        if (!::menuBinding.isInitialized) return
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
        menuBinding.tvSpeedTelemetry.text = if (engineParts.isNotEmpty()) {
            "⚡ ${engineParts.joinToString(" · ")}"
        } else if (lastSpeedError.isNotBlank()) {
            "⚠ Lỗi tiêm (PID ${if (prefs.pid > 0) prefs.pid else "----"}): $lastSpeedError"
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
                    (Math.abs(parsed.rate - currentSpeedRate) > 0.01 && (parsed.clockActive || parsed.boundActive))
                lastSpeedStatus = parsed
                updateSpeedCallsRate(parsed)
                if (stateChanged) {
                    if (parsed.clockActive || parsed.boundActive) {
                        currentSpeedRate = parsed.rate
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
            Toast.makeText(this, "Chưa gắn tiến trình! Chọn app ở tab Apps.", Toast.LENGTH_SHORT).show()
            if (::menuBinding.isInitialized && isMenuVisible) selectMainTab(0)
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
                    Toast.makeText(this@FloatingOverlayService, "Chưa kết nối được daemon cho PID ${prefs.pid}", Toast.LENGTH_SHORT).show()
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
                    currentSpeedRate = parsed.rate
                    renderSpeedUi()
                    Toast.makeText(
                        this@FloatingOverlayService,
                        "⚡ Tốc độ: ${formatSpeedLabel(parsed.rate)}",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    val errText = out.removePrefix("SPEED_ERR").trim().ifEmpty { "Chưa kích hoạt Speed Engine" }
                    Toast.makeText(this@FloatingOverlayService, errText, Toast.LENGTH_LONG).show()
                    renderSpeedUi()
                }
            } finally {
                isSpeedBusy = false
            }
        }
    }

    private fun setupSpeedTab() {
        menuBinding.btnSpeedPreset01.setOnClickListener { applySpeedRate(0.1) }
        menuBinding.btnSpeedPreset1.setOnClickListener { applySpeedRate(1.0) }
        menuBinding.btnSpeedPreset3.setOnClickListener { applySpeedRate(3.0) }
        menuBinding.btnSpeedPreset5.setOnClickListener { applySpeedRate(5.0) }
        menuBinding.btnSpeedPreset10.setOnClickListener { applySpeedRate(10.0) }
        menuBinding.btnSpeedPreset50.setOnClickListener { applySpeedRate(50.0) }
        menuBinding.btnSpeedPreset500.setOnClickListener { applySpeedRate(500.0) }

        menuBinding.btnSpeedStepDown.setOnClickListener { stepSpeedPreset(-1) }
        menuBinding.btnSpeedStepUp.setOnClickListener { stepSpeedPreset(+1) }
        menuBinding.btnSpeedReset1x.setOnClickListener { applySpeedRate(1.0) }
        menuBinding.btnSpeedRefreshStatus.setOnClickListener { refreshSpeedStatus() }

        menuBinding.seekSpeedRate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && !suppressSpeedSeek) {
                    val preview = seekProgressToSpeedRate(progress)
                    val label = formatSpeedLabel(preview)
                    val (tierName, tierColor) = speedTierInfo(preview)
                    menuBinding.tvSpeedHeroValue.text = label
                    menuBinding.tvSpeedHeroValue.setTextColor(tierColor)
                    menuBinding.tvSpeedTierBadge.text = tierName
                    menuBinding.tvSpeedTierBadge.setTextColor(tierColor)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (!suppressSpeedSeek && seekBar != null) {
                    applySpeedRate(seekProgressToSpeedRate(seekBar.progress))
                }
            }
        })

        menuBinding.btnSpeedApplyCustom.setOnClickListener {
            val raw = menuBinding.etSpeedCustom.text.toString().trim().replace(',', '.')
            val rate = raw.toDoubleOrNull()
            if (rate == null || rate < 0.05 || rate > 1000.0) {
                Toast.makeText(this, "Nhập tốc độ hợp lệ từ 0.1 đến 500 (tối đa 1000)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            applySpeedRate(rate)
        }

        menuBinding.cbSpeedHookSleep.setOnCheckedChangeListener { _, isChecked ->
            if (prefs.speedHookSleep != isChecked) {
                prefs.speedHookSleep = isChecked
                if (lastSpeedStatus.clockActive) {
                    applySpeedRate(currentSpeedRate)
                }
            }
        }

        menuBinding.cbSpeedMiniHud.setOnCheckedChangeListener { _, isChecked ->
            if (prefs.speedMiniHud != isChecked) {
                prefs.speedMiniHud = isChecked
                syncBubbleSpeedUi()
                Toast.makeText(
                    this,
                    if (isChecked) "Đã bật Mini Speed HUD cạnh nút nổi" else "Đã ẩn Mini Speed HUD",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        menuBinding.btnSpeedEnableWrap.setOnClickListener {
            val pkg = prefs.packageName.trim()
            if (prefs.pid <= 0 && pkg.isEmpty()) {
                Toast.makeText(this, "Hãy chọn app/game ở tab Apps trước!", Toast.LENGTH_SHORT).show()
                selectMainTab(0)
                return@setOnClickListener
            }
            menuBinding.btnSpeedEnableWrap.isEnabled = false
            menuBinding.btnSpeedDisableWrap.isEnabled = false
            menuBinding.tvSpeedTelemetry.text = "Đang tiêm nóng Speed Engine vào PID ${if (prefs.pid > 0) prefs.pid else "..."} (không restart)..."
            serviceScope.launch {
                try {
                    if (prefs.pid <= 0 || prefs.token.isBlank()) {
                        reconnectDaemon(forceRestart = false)
                    }
                    if (prefs.pid <= 0 || prefs.token.isBlank()) {
                        Toast.makeText(
                            this@FloatingOverlayService,
                            "Chưa kết nối được daemon cho tiến trình mục tiêu",
                            Toast.LENGTH_LONG
                        ).show()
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
                        currentSpeedRate = parsed.rate
                        renderSpeedUi()
                        Toast.makeText(
                            this@FloatingOverlayService,
                            "⚡ Đã tiêm nóng (${parsed.hookedLibs} libs / ${parsed.hookedSyms} hooks) — KHÔNG cần mở lại game!",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        val errMsg = res.output.trim().removePrefix("SPEED_ERR").trim()
                            .ifEmpty { "Không tiêm được Speed Engine — hãy thử Gắn ô nhớ TimeScale" }
                        lastSpeedError = errMsg
                        renderSpeedUi()
                        Toast.makeText(this@FloatingOverlayService, errMsg, Toast.LENGTH_LONG).show()
                    }
                } finally {
                    menuBinding.btnSpeedEnableWrap.isEnabled = true
                    menuBinding.btnSpeedDisableWrap.isEnabled = true
                }
            }
        }

        menuBinding.btnSpeedDisableWrap.setOnClickListener {
            if (prefs.pid <= 0) {
                Toast.makeText(this, "Chưa chọn tiến trình để tắt Hook", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            menuBinding.btnSpeedDisableWrap.isEnabled = false
            menuBinding.btnSpeedEnableWrap.isEnabled = false
            menuBinding.tvSpeedTelemetry.text = "Đang tắt Speed Engine an toàn trên PID ${prefs.pid}..."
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

                    menuBinding.etSpeedBindAddr.setText("")
                    renderSpeedUi()
                    Toast.makeText(
                        this@FloatingOverlayService,
                        "Đã tắt Speed Engine an toàn (1x liên tục) — không treo app",
                        Toast.LENGTH_SHORT
                    ).show()
                } finally {
                    menuBinding.btnSpeedDisableWrap.isEnabled = true
                    menuBinding.btnSpeedEnableWrap.isEnabled = true
                }
            }
        }

        menuBinding.btnSpeedBindAddr.setOnClickListener {
            val addr = menuBinding.etSpeedBindAddr.text.toString().trim()
            if (addr.isEmpty()) {
                Toast.makeText(this, "Nhập địa chỉ hex TimeScale (vd 0x7a123400)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            runDaemonCommand("speed_bind $addr f32") { out ->
                if (out.startsWith("SPEED_BIND_OK")) {
                    Toast.makeText(this, "⚡ Đã gắn TimeScale $addr — bấm 0.1x → 500x ngay!", Toast.LENGTH_SHORT).show()
                    refreshSpeedStatus()
                } else {
                    Toast.makeText(this, out.removePrefix("SPEED_ERR").trim(), Toast.LENGTH_LONG).show()
                }
            }
        }

        menuBinding.btnSpeedUnbindAddr.setOnClickListener {
            runDaemonCommand("speed_unbind") {
                menuBinding.etSpeedBindAddr.setText("")
                Toast.makeText(this, "Đã gỡ địa chỉ TimeScale", Toast.LENGTH_SHORT).show()
                refreshSpeedStatus()
            }
        }

        menuBinding.btnSpeedBindFromEditor.setOnClickListener {
            val first = freezeAdapter.getItems().firstOrNull()
            if (first == null) {
                Toast.makeText(this, "Tab Editor đang trống — hãy tìm và thêm ô nhớ TimeScale vào Editor trước", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val typeArg = first.typeName.ifBlank { "f32" }
            menuBinding.etSpeedBindAddr.setText(first.addrHex)
            runDaemonCommand("speed_bind ${first.addrHex} $typeArg") { out ->
                if (out.startsWith("SPEED_BIND_OK")) {
                    Toast.makeText(this, "⚡ Đã gắn ${first.addrHex} ($typeArg) làm TimeScale!", Toast.LENGTH_SHORT).show()
                    refreshSpeedStatus()
                } else {
                    Toast.makeText(this, out.removePrefix("SPEED_ERR").trim(), Toast.LENGTH_LONG).show()
                }
            }
        }

        // Hold-to-Turbo listeners
        menuBinding.btnBurstRate50.setOnClickListener {
            prefs.speedBurstRate = 50.0
            renderSpeedUi()
        }
        menuBinding.btnBurstRate100.setOnClickListener {
            prefs.speedBurstRate = 100.0
            renderSpeedUi()
        }
        menuBinding.btnBurstRate500.setOnClickListener {
            prefs.speedBurstRate = 500.0
            renderSpeedUi()
        }

        menuBinding.cbSpeedHoldTurbo.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressSpeedFilterSync && prefs.speedHoldTurbo != isChecked) {
                prefs.speedHoldTurbo = isChecked
                syncBubbleSpeedUi()
            }
        }

        renderSpeedUi()
    }

    private fun setupSettingsTab() {
        val rows = getRegionRows()
        val currentMask = prefs.selectedRegionMask and 0x1FF
        var suppress = true
        for (row in rows) {
            row.cb.setOnCheckedChangeListener(null)
            row.cb.isChecked = (currentMask and row.mask) != 0
            row.container.setOnClickListener { row.cb.toggle() }
            row.cb.setOnCheckedChangeListener { _, _ ->
                if (!suppress) {
                    refreshRegionsInlineUi()
                    lastSyncedRegionMask = null
                    if (prefs.pid > 0 && prefs.token.isNotBlank()) {
                        runDaemonCommand("set_regions ${prefs.selectedRegionMask}") {
                            lastSyncedRegionMask = prefs.selectedRegionMask
                            lastSyncedSessionKey = "${prefs.pid}:${prefs.token}"
                        }
                    }
                }
            }
        }
        suppress = false
        refreshRegionsInlineUi()

        menuBinding.btnRegionsAll.setOnClickListener {
            val allChecked = rows.all { it.cb.isChecked }
            suppress = true
            val targetMask = if (allChecked) 0x0F else 0x1FF
            for (row in rows) {
                row.cb.isChecked = (targetMask and row.mask) != 0
            }
            suppress = false
            prefs.selectedRegionMask = targetMask
            lastSyncedRegionMask = null
            refreshRegionsInlineUi()
            if (prefs.pid > 0 && prefs.token.isNotBlank()) {
                runDaemonCommand("set_regions $targetMask") {
                    lastSyncedRegionMask = targetMask
                    lastSyncedSessionKey = "${prefs.pid}:${prefs.token}"
                }
            }
        }

        fun updateSettingsSubView(showEngine: Boolean) {
            showingScanEngineSettings = showEngine
            menuBinding.layoutSettingsRegions.visibility = if (showEngine) View.GONE else View.VISIBLE
            menuBinding.layoutSettingsEngine.visibility = if (showEngine) View.VISIBLE else View.GONE
            menuBinding.tvSettingsHeaderTitle.text = if (showEngine) "Scan Engine" else "Memory Regions"
            menuBinding.tvRegionsSummary.visibility = if (showEngine) View.GONE else View.VISIBLE
            menuBinding.btnRegionsAll.visibility = if (showEngine) View.GONE else View.VISIBLE
            menuBinding.tvToggleSettingsLabel.text = if (showEngine) "Regions" else "Scan Engine"
        }

        menuBinding.btnToggleSettingsSubView.setOnClickListener {
            updateSettingsSubView(!showingScanEngineSettings)
        }
        updateSettingsSubView(false)

        // Scan Engine controls
        menuBinding.cbOverlayAntiDetect.setOnCheckedChangeListener { _, isChecked ->
            prefs.antiDetectMenu = isChecked
            applyStealthProtection()
        }

        menuBinding.cbOverlayLiveRefresh.setOnCheckedChangeListener { _, isChecked ->
            if (prefs.liveAutoRefresh != isChecked) {
                toggleLiveAutoRefresh(isChecked)
            }
        }

        menuBinding.seekOverlayBubbleSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val sizeDp = 44 + progress
                menuBinding.tvOverlayBubbleSize.text = "Kích thước nút nổi: $sizeDp dp"
                if (fromUser) {
                    prefs.bubbleSizeDp = sizeDp
                    applyBubbleSize(sizeDp)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        menuBinding.btnOverlayAutoPid.setOnClickListener {
            prefs.packageName = menuBinding.etOverlayPackage.text.toString().trim()
            prefs.pid = menuBinding.etOverlayPid.text.toString().trim().toIntOrNull() ?: 0
            autoResolveAndStart()
        }

        menuBinding.btnOverlayPing.setOnClickListener {
            prefs.packageName = menuBinding.etOverlayPackage.text.toString().trim()
            prefs.pid = menuBinding.etOverlayPid.text.toString().trim().toIntOrNull() ?: 0
            prefs.token = menuBinding.etOverlayToken.text.toString().trim()
            syncHeaderAndFields()
            runDaemonCommand("ping")
        }

        menuBinding.btnDaemonStartRoot.setOnClickListener {
            prefs.packageName = menuBinding.etOverlayPackage.text.toString().trim()
            prefs.pid = menuBinding.etOverlayPid.text.toString().trim().toIntOrNull() ?: 0
            autoResolveAndStart()
        }

        menuBinding.btnDaemonStopRoot.setOnClickListener {
            val pid = menuBinding.etOverlayPid.text.toString().trim().toIntOrNull() ?: prefs.pid
            if (pid <= 0) { logConsole("Chưa có PID để dừng."); return@setOnClickListener }
            serviceScope.launch {
                val reply = RamDaemonClient.stopDaemon(this@FloatingOverlayService, pid, prefs.useRoot)
                logConsole(reply.output)
                syncHeaderAndFields(false)
            }
        }

        menuBinding.rgKeyboardMode.setOnCheckedChangeListener { _, checkedId ->
            val useBuiltIn = checkedId == R.id.rbKeyboardBuiltIn
            prefs.useBuiltInKeyboard = useBuiltIn
            updateKeyboardModeRadioColors(useBuiltIn)
            applyKeyboardModeToInputs()
            if (useBuiltIn) {
                restoreMenuNoFocus()
            } else {
                hideBuiltInKeyboard()
            }
        }

        menuBinding.btnCloseService.setOnClickListener { stopSelf() }
    }

    private fun setupRecyclerViews() {
        resultAdapter = ResultAdapter { entry ->
            openAddressActionSheet(entry)
        }
        menuBinding.rvResults.layoutManager = LinearLayoutManager(this)
        (menuBinding.rvResults.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        menuBinding.rvResults.adapter = resultAdapter
        menuBinding.rvResults.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                isResultsScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
            }
        })

        freezeAdapter = FreezeAdapter(
            onDeleteClick = { entry ->
                val tArg = entry.typeName.trim()
                val rmCmd = if (tArg.isNotEmpty()) "freeze_remove ${entry.addrHex} $tArg" else "freeze_remove ${entry.addrHex}"
                runDaemonCommand(rmCmd) {
                    refreshFreezeList()
                    if (SavedFreezeStore.load(this, prefs.packageName).isNotEmpty()) {
                        saveCurrentFreezesForPackage()
                    }
                }
            },
            onItemClick = { entry ->
                openAddressActionSheet(entry)
            },
            onFreezeToggle = { entry, isChecked ->
                if (isChecked) {
                    runDaemonCommand("freeze_add ${entry.addrHex} ${entry.typeName.ifBlank { "i32" }} ${entry.valueStr}") {
                        runDaemonCommand("freeze_start") {
                            saveCurrentFreezesForPackage(mapOf(entry.addrHex.lowercase() to entry.valueStr))
                        }
                    }
                } else {
                    val tArg = entry.typeName.trim()
                    val rmCmd = if (tArg.isNotEmpty()) "freeze_remove ${entry.addrHex} $tArg" else "freeze_remove ${entry.addrHex}"
                    runDaemonCommand(rmCmd) {
                        refreshFreezeList()
                        if (SavedFreezeStore.load(this, prefs.packageName).isNotEmpty()) {
                            saveCurrentFreezesForPackage()
                        }
                    }
                }
            }
        )
        menuBinding.rvFreeze.layoutManager = LinearLayoutManager(this)
        (menuBinding.rvFreeze.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        menuBinding.rvFreeze.adapter = freezeAdapter
        menuBinding.rvFreeze.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                isEditorScrolling = newState != RecyclerView.SCROLL_STATE_IDLE
            }
        })
    }

    private fun setupActionSheets() {
        menuBinding.btnSheetTopClose.setOnClickListener {
            hideBuiltInKeyboard()
            restoreMenuNoFocus()
            menuBinding.actionSheetOverlay.visibility = View.GONE
        }

        menuBinding.actionSheetOverlay.setOnClickListener {
            hideBuiltInKeyboard()
            restoreMenuNoFocus()
            menuBinding.actionSheetOverlay.visibility = View.GONE
        }

        menuBinding.btnSheetClose.setOnClickListener {
            hideBuiltInKeyboard()
            restoreMenuNoFocus()
            menuBinding.actionSheetOverlay.visibility = View.GONE
        }

        menuBinding.btnSheetFreeze.setOnClickListener {
            val addr = selectedAddressForSheet ?: return@setOnClickListener
            val newVal = menuBinding.etSheetNewValue.text.toString().trim()
            if (newVal.isEmpty()) {
                logConsole("Nhập giá trị muốn đóng băng.")
                return@setOnClickListener
            }
            val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
            hideBuiltInKeyboard()
            menuBinding.actionSheetOverlay.visibility = View.GONE
            runDaemonCommand("freeze_add $addr $targetType $newVal") {
                runDaemonCommand("freeze_start") {
                    refreshResults()
                    refreshFreezeList()
                    saveCurrentFreezesForPackage(mapOf(addr.lowercase() to newVal))
                }
            }
        }

        menuBinding.btnSheetWatch.setOnClickListener {
            val addr = selectedAddressForSheet ?: return@setOnClickListener
            val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
            hideBuiltInKeyboard()
            menuBinding.actionSheetOverlay.visibility = View.GONE
            runDaemonCommand("watch $targetType $addr") {
                startWatchPolling()
            }
        }

        menuBinding.btnWatchStop.setOnClickListener {
            stopWatchPolling()
            runDaemonCommand("watch_stop")
        }

        menuBinding.btnSheetWriteRoot.setOnClickListener {
            val addr = selectedAddressForSheet ?: return@setOnClickListener
            val newVal = menuBinding.etSheetNewValue.text.toString().trim()
            if (newVal.isEmpty()) {
                logConsole("Nhập giá trị mới để ghi.")
                return@setOnClickListener
            }
            val targetType = selectedTypeForSheet.ifBlank { prefs.selectedType }
            hideBuiltInKeyboard()
            menuBinding.actionSheetOverlay.visibility = View.GONE
            runDaemonCommand("write $addr $targetType $newVal") {
                refreshResults()
            }
        }

        menuBinding.btnSheetCopyAddr.setOnClickListener {
            val addr = selectedAddressForSheet ?: return@setOnClickListener
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("ram_addr", addr))
            Toast.makeText(this, "Đã copy $addr", Toast.LENGTH_SHORT).show()
            hideBuiltInKeyboard()
            menuBinding.actionSheetOverlay.visibility = View.GONE
        }

        menuBinding.btnApplyBatchEdit.setOnClickListener {
            val newVal = menuBinding.etBatchEditVal.text.toString().trim()
            if (newVal.isEmpty()) {
                Toast.makeText(this, "Nhập giá trị mới", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            hideBuiltInKeyboard()
            menuBinding.actionSheetOverlay.visibility = View.GONE
            val editorItems = freezeAdapter.getItems()
            if (batchEditFromEditor && editorItems.isNotEmpty()) {
                runDaemonCommand("freeze_edit_all $newVal") { out ->
                    if (out.startsWith("Lenh khong hop le")) {
                        serviceScope.launch {
                            var okCount = 0
                            for (entry in editorItems) {
                                val targetType = entry.typeName.ifBlank { prefs.selectedType }
                                val w = RamDaemonClient.sendSocketCommand(
                                    prefs.pid,
                                    prefs.token,
                                    "write ${entry.addrHex} $targetType $newVal"
                                )
                                RamDaemonClient.sendSocketCommand(
                                    prefs.pid,
                                    prefs.token,
                                    "freeze_add ${entry.addrHex} $targetType $newVal"
                                )
                                if (w.ok) okCount++
                            }
                            logConsole("Edit All (Editor): đã sửa $okCount/${editorItems.size} mục thành $newVal")
                            refreshResults()
                            refreshFreezeList()
                            if (SavedFreezeStore.load(this@FloatingOverlayService, prefs.packageName).isNotEmpty()) {
                                saveCurrentFreezesForPackage(editorItems.associate { it.addrHex.lowercase() to newVal })
                            }
                        }
                    } else {
                        refreshResults()
                        refreshFreezeList()
                        if (SavedFreezeStore.load(this@FloatingOverlayService, prefs.packageName).isNotEmpty()) {
                            saveCurrentFreezesForPackage(editorItems.associate { it.addrHex.lowercase() to newVal })
                        }
                    }
                }
            } else {
                runDaemonCommand("write_first 150 $newVal") {
                    refreshResults()
                    refreshFreezeList()
                }
            }
        }
    }

    private fun openAddressActionSheet(entry: MemEntry) {
        selectedAddressForSheet = entry.addrHex
        selectedTypeForSheet = entry.typeName.ifBlank { prefs.selectedType }
        menuBinding.tvSheetTitle.text = entry.addrHex
        menuBinding.tvSheetSub.text = "Value: ${entry.valueStr} ($selectedTypeForSheet)"
        menuBinding.etSheetNewValue.setText(entry.valueStr)
        menuBinding.btnSheetWriteRoot.text = "Ghi $selectedTypeForSheet 1 lần (Write)"
        menuBinding.sheetEditSection.visibility = View.VISIBLE
        menuBinding.sheetBatchEditSection.visibility = View.GONE
        menuBinding.sheetDataTypesSection.visibility = View.GONE
        menuBinding.btnSheetClose.visibility = View.VISIBLE
        menuBinding.actionSheetOverlay.visibility = View.VISIBLE
    }

    private fun openBatchEditSheet(fromEditor: Boolean = false) {
        batchEditFromEditor = fromEditor
        val editorCount = freezeAdapter.getItems().size
        menuBinding.tvSheetTitle.text = "Edit All Values"
        menuBinding.tvSheetSub.text = if (fromEditor && editorCount > 0) {
            "Sửa $editorCount mục trong tab Editor"
        } else {
            "Sửa tối đa 150 kết quả tìm được"
        }
        menuBinding.sheetEditSection.visibility = View.GONE
        menuBinding.sheetBatchEditSection.visibility = View.VISIBLE
        menuBinding.sheetDataTypesSection.visibility = View.GONE
        menuBinding.btnSheetClose.visibility = View.VISIBLE
        menuBinding.actionSheetOverlay.visibility = View.VISIBLE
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
        if (!::menuBinding.isInitialized) return
        val types = getSelectedDataTypesList()
        menuBinding.tvSelectedTypeLabel.text = when {
            types.size == 1 -> "Type: ${types[0]}"
            types.size == 2 -> "Type: ${types[0]}, ${types[1]}"
            else -> "Type: ${types.size}/10"
        }
    }

    private fun openDataTypesSheet() {
        menuBinding.tvSheetTitle.text = "Select Data Types"
        menuBinding.tvSheetSub.text = "Chọn kiểu dữ liệu tìm kiếm"
        menuBinding.sheetEditSection.visibility = View.GONE
        menuBinding.sheetBatchEditSection.visibility = View.GONE
        menuBinding.btnSheetClose.visibility = View.GONE
        menuBinding.sheetDataTypesSection.visibility = View.VISIBLE
        menuBinding.actionSheetOverlay.visibility = View.VISIBLE

        val typeOptions: List<Pair<CheckBox, String>> = listOf(
            menuBinding.cbTypeByte to "BYTE",
            menuBinding.cbTypeShort to "SHORT",
            menuBinding.cbTypeFloat16 to "FLOAT16",
            menuBinding.cbTypeInt to "INT",
            menuBinding.cbTypeLong to "LONG",
            menuBinding.cbTypeFloat to "FLOAT",
            menuBinding.cbTypeDouble to "DOUBLE",
            menuBinding.cbTypeBigDouble to "BIGDOUBLE",
            menuBinding.cbTypeObscuredInt to "OBSCURED_INT",
            menuBinding.cbTypeObscuredFloat to "OBSCURED_FLOAT"
        )

        var suppressListeners = true

        fun refreshTypesSummary() {
            var count = 0
            for ((cb, _) in typeOptions) {
                if (cb.isChecked) count++
                cb.setTextColor(
                    getColor(if (cb.isChecked) R.color.rd_accent_cyan else R.color.rd_text_primary)
                )
            }
            menuBinding.tvTypesSelectedCount.text = "$count / 10 selected"
        }

        fun applyPreset(targetSet: Set<String>) {
            suppressListeners = true
            for ((cb, name) in typeOptions) {
                cb.isChecked = name in targetSet
            }
            suppressListeners = false
            refreshTypesSummary()
        }

        val savedSet = getSelectedDataTypesList().map { normalizeTypeForSheetCheckbox(it) }.toSet()
        for ((cb, name) in typeOptions) {
            cb.setOnCheckedChangeListener(null)
            cb.isChecked = name in savedSet
            cb.setOnCheckedChangeListener { _, _ ->
                if (!suppressListeners) refreshTypesSummary()
            }
        }
        suppressListeners = false
        refreshTypesSummary()

        menuBinding.btnTypePresetAll.setOnClickListener {
            applyPreset(typeOptions.map { it.second }.toSet())
        }
        menuBinding.btnTypePresetInts.setOnClickListener {
            applyPreset(setOf("BYTE", "SHORT", "INT", "LONG", "OBSCURED_INT"))
        }
        menuBinding.btnTypePresetFloats.setOnClickListener {
            applyPreset(setOf("FLOAT16", "FLOAT", "DOUBLE", "BIGDOUBLE", "OBSCURED_FLOAT"))
        }
        menuBinding.btnTypePresetSpec.setOnClickListener {
            applyPreset(setOf("OBSCURED_INT", "OBSCURED_FLOAT"))
        }
        menuBinding.btnTypePresetReset.setOnClickListener {
            applyPreset(setOf("INT"))
        }

        menuBinding.btnTypesCancel.setOnClickListener {
            menuBinding.actionSheetOverlay.visibility = View.GONE
        }

        menuBinding.btnTypesOk.setOnClickListener {
            val chosen = typeOptions.filter { it.first.isChecked }.map { it.second }
            if (chosen.isEmpty()) {
                Toast.makeText(this, "Vui lòng chọn ít nhất 1 kiểu dữ liệu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.selectedTypesCsv = chosen.joinToString(",")
            prefs.selectedType = chosen.first()
            updateRegionAndTypeUi()
            menuBinding.actionSheetOverlay.visibility = View.GONE
        }
    }

    private fun autoResolveAndStart() {
        val pkg = prefs.packageName
        val explicitPid = prefs.pid
        logConsole(
            if (pkg.isNotBlank()) "Đang tự lấy PID cho $pkg và chạy engine nội bộ..."
            else "Đang khởi chạy engine nội bộ cho PID $explicitPid..."
        )
        serviceScope.launch {
            val res = RamDaemonClient.autoConnectByPackageOrPid(
                this@FloatingOverlayService,
                pkg,
                explicitPid,
                prefs.useRoot
            )
            if (res.pid > 0) {
                prefs.pid = res.pid
                menuBinding.etOverlayPid.setText(res.pid.toString())
            }
            if (res.token.isNotBlank()) {
                prefs.token = res.token
                menuBinding.etOverlayToken.setText(res.token)
            }
            logConsole(res.log)
            syncHeaderAndFields(res.ok)
            if (res.ok) {
                triggerAutoRestoreSavedFreezesIfNeeded()
                if (currentTabIndex == 4 && !showingScanEngineSettings) {
                    refreshRegionSizesFromDaemon()
                } else if (currentTabIndex == 3) {
                    refreshSpeedStatus()
                }
            }
        }
    }

    private fun applyResultsOutput(output: String, highlightChanges: Boolean) {
        if (output.startsWith("Dang o dang snapshot")) {
            val mbMatch = Regex("([0-9.]+)\\s+MB").find(output)
            val mbText = mbMatch?.groupValues?.get(1)?.let { "$it MB" } ?: "OK"
            resultAdapter.submit(emptyList())
            menuBinding.tvResultsCount.text = "Snapshot $mbText"
            menuBinding.tvMemoryEmpty.text = "Đã chụp snapshot $mbText.\nVào game làm giá trị thay đổi (hoặc giữ nguyên),\nrồi chọn toán tử (!=, ==, >, <, =) và bấm Next Scan."
            menuBinding.tvMemoryEmpty.visibility = View.VISIBLE
            return
        }
        val (items, summary) = RamDaemonClient.parseAddressValueLines(output)
        resultAdapter.submit(items, highlightChanges = highlightChanges)
        if (items.isEmpty()) {
            menuBinding.tvMemoryEmpty.text = "No matches found.\nEnter target value and tap Search."
            menuBinding.tvMemoryEmpty.visibility = View.VISIBLE
        } else {
            menuBinding.tvMemoryEmpty.visibility = View.GONE
        }
        val totalMatch = Regex("-- tong\\s+(\\d+)").find(output)?.groupValues?.get(1)?.toLongOrNull()
        menuBinding.tvResultsCount.text = when {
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
        if (!isMenuVisible || currentTabIndex != 1 || isScanBusy || isResultsScrolling) return
        if (watchJob?.isActive == true) return
        applyResultsOutput(reply.output, highlightChanges = true)
    }

    private fun applyFreezeListOutput(output: String, highlightChanges: Boolean) {
        val (items, _) = RamDaemonClient.parseAddressValueLines(output)
        freezeAdapter.submit(items, highlightChanges = highlightChanges)
        menuBinding.layoutEditorEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        menuBinding.tvEditorCount.text = "${items.size} saved"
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
            if (::menuBinding.isInitialized) {
                menuBinding.etOverlayPid.setText(res.pid.toString())
            }
        }
        if (res.token.isNotBlank()) {
            prefs.token = res.token
            if (::menuBinding.isInitialized) {
                menuBinding.etOverlayToken.setText(res.token)
            }
        }
        syncHeaderAndFields(res.ok)
        if (res.ok) {
            triggerAutoRestoreSavedFreezesIfNeeded()
        } else {
            logConsole(res.log)
        }
        return res.ok
    }

    private fun saveCurrentFreezesForPackage(valueOverrides: Map<String, String> = emptyMap()) {
        // Feature removed per user request
    }

    private fun triggerAutoRestoreSavedFreezesIfNeeded() {
        // Feature removed per user request
    }

    private fun runScanWithRegions(scanCommand: String, onSuccess: ((String) -> Unit)? = null) {
        if (prefs.pid <= 0) {
            if (prefs.packageName.isNotBlank()) {
                autoResolveAndStart()
                return
            }
            Toast.makeText(this, "Chưa gắn tiến trình! Chọn app ở tab Processes.", Toast.LENGTH_SHORT).show()
            selectMainTab(0)
            return
        }
        if (isScanBusy) {
            Toast.makeText(this, "Đang quét, vui lòng đợi...", Toast.LENGTH_SHORT).show()
            return
        }
        isScanBusy = true
        menuBinding.tvResultsCount.text = "Đang quét..."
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

                logConsole(reply.output)
                syncHeaderAndFields(reply.ok)
                val scanFailed = !reply.ok ||
                    reply.output.startsWith("Scan loi") ||
                    reply.output.startsWith("Type khong hop le")
                if (!scanFailed) {
                    onSuccess?.invoke(reply.output)
                } else {
                    menuBinding.tvResultsCount.text = "Scan lỗi"
                    Toast.makeText(this@FloatingOverlayService, reply.output.take(120), Toast.LENGTH_SHORT).show()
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
            logConsole("Chưa có Package Name / PID! Chọn app ở tab Processes.")
            return
        }
        serviceScope.launch {
            try {
                var reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, command)
                if (!reply.ok && (prefs.packageName.isNotBlank() || prefs.pid > 0)) {
                    logConsole("Mất kết nối daemon -> đang tự kết nối lại...")
                    if (reconnectDaemon(forceRestart = false)) {
                        val cmdTrim = command.trim()
                        val statefulCmd = cmdTrim.startsWith("next") ||
                            cmdTrim == "results" ||
                            cmdTrim == "undo" ||
                            cmdTrim.startsWith("write_first")
                        if (statefulCmd) {
                            logConsole("Engine vừa tự kết nối lại (PID ${prefs.pid}). Hãy bấm New Search lại.")
                            Toast.makeText(
                                this@FloatingOverlayService,
                                "Engine vừa tự kết nối lại (PID ${prefs.pid}). Hãy bấm New Search lại.",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@launch
                        }
                        reply = RamDaemonClient.sendSocketCommand(prefs.pid, prefs.token, command)
                    }
                }
                logConsole(reply.output)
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
            if (::menuBinding.isInitialized && prefs.pid > 0 && prefs.packageName == pkg) {
                menuBinding.tvAttachedTitle.text = pair.first
                menuBinding.ivAttachedIcon.setImageDrawable(pair.second)
                menuBinding.ivAttachedIcon.visibility = if (pair.second != null) View.VISIBLE else View.GONE
            }
        }
    }

    private fun syncHeaderAndFields(connected: Boolean? = null) {
        if (connected != null && ::bubbleBinding.isInitialized) {
            val dotColor = if (connected) Color.parseColor("#10B981") else Color.parseColor("#F59E0B")
            bubbleBinding.bubbleStatusDot.backgroundTintList = ColorStateList.valueOf(dotColor)
        }
        if (!::menuBinding.isInitialized) {
            syncBubbleSpeedUi()
            return
        }
        menuBinding.tvHeaderPid.text = if (prefs.pid > 0) "PID: ${prefs.pid}" else "PID: ----"
        if (prefs.pid > 0 && prefs.packageName.isNotBlank()) {
            val pkg = prefs.packageName
            if (cachedAttachedPkg == pkg) {
                menuBinding.tvAttachedTitle.text = cachedAttachedLabel
                menuBinding.ivAttachedIcon.setImageDrawable(cachedAttachedIcon)
                menuBinding.ivAttachedIcon.visibility = if (cachedAttachedIcon != null) View.VISIBLE else View.GONE
            } else {
                val quickName = pkg.trim().substringBefore(':').substringBefore(' ').substringAfterLast('.')
                menuBinding.tvAttachedTitle.text = quickName.ifEmpty { pkg }
                menuBinding.ivAttachedIcon.setImageDrawable(null)
                menuBinding.ivAttachedIcon.visibility = View.GONE
                resolveAttachedAppLabelAndIconAsync(pkg)
            }
        } else {
            menuBinding.tvAttachedTitle.text = if (prefs.pid > 0) "Attached Target" else "No Target Attached"
            menuBinding.ivAttachedIcon.setImageDrawable(null)
            menuBinding.ivAttachedIcon.visibility = View.GONE
        }
        menuBinding.tvAttachedPidBadge.text = if (prefs.pid > 0) "PID ${prefs.pid}" else "NONE"

        if (menuBinding.etOverlayPackage.text.isNullOrBlank() && prefs.packageName.isNotBlank()) {
            menuBinding.etOverlayPackage.setText(prefs.packageName)
        }
        if (menuBinding.etOverlayPid.text.isNullOrBlank() && prefs.pid > 0) {
            menuBinding.etOverlayPid.setText(prefs.pid.toString())
        }
        if (menuBinding.etOverlayToken.text.isNullOrBlank() && prefs.token.isNotBlank()) {
            menuBinding.etOverlayToken.setText(prefs.token)
        }
        menuBinding.cbOverlayAntiDetect.isChecked = prefs.antiDetectMenu
        syncLiveRefreshUi()
        val useBuiltInKb = prefs.useBuiltInKeyboard
        val targetCheckId = if (useBuiltInKb) R.id.rbKeyboardBuiltIn else R.id.rbKeyboardSystem
        if (menuBinding.rgKeyboardMode.checkedRadioButtonId != targetCheckId) {
            menuBinding.rgKeyboardMode.check(targetCheckId)
        }
        if (lastAppliedKbMode != useBuiltInKb) {
            lastAppliedKbMode = useBuiltInKb
            updateKeyboardModeRadioColors(useBuiltInKb)
            applyKeyboardModeToInputs()
        }
        val sizeDp = prefs.bubbleSizeDp
        menuBinding.seekOverlayBubbleSize.progress = (sizeDp - 44).coerceIn(0, 68)
        menuBinding.tvOverlayBubbleSize.text = "Kích thước nút nổi: $sizeDp dp"
        updateRegionAndTypeUi()
        renderSpeedUi()

        if (connected != null) {
            val dotColor = if (connected) Color.parseColor("#10B981") else Color.parseColor("#F59E0B")
            menuBinding.dotPidStatus.backgroundTintList = ColorStateList.valueOf(dotColor)
        }
    }

    private fun applyAccessibilityStealth(root: View, enabled: Boolean) {
        // Setting NO_HIDE_DESCENDANTS on the root view hides the entire subtree
        // from AccessibilityServices without walking hundreds of child views on UI thread.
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
        if (::bubbleBinding.isInitialized) {
            applyAccessibilityStealth(bubbleBinding.root, enabled)
            applyStealthToBubbleParams(isMenuVisible)
            if (bubbleBinding.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(bubbleBinding.root, bubbleParams)
                } catch (_: Exception) {
                }
            }
        }
        if (::menuBinding.isInitialized) {
            applyAccessibilityStealth(menuBinding.root, enabled)
            applyStealthToMenuParams(allowKeyboardFocus = false)
            if (menuBinding.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(menuBinding.root, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun enableMenuKeyboardFocus(target: EditText) {
        if (prefs.useBuiltInKeyboard || !::menuParams.isInitialized) return
        if (!isMenuKeyboardFocused) {
            applyStealthToMenuParams(allowKeyboardFocus = true)
            if (menuBinding.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(menuBinding.root, menuParams)
                } catch (_: Exception) {
                }
            }
        }
        target.post {
            target.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun restoreMenuNoFocus() {
        if (!::menuBinding.isInitialized || !::menuParams.isInitialized) return
        val focused = menuBinding.root.findFocus()
        if (focused != null) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(focused.windowToken, 0)
            focused.clearFocus()
        }
        if (isMenuKeyboardFocused || (prefs.useBuiltInKeyboard && (menuParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0)) {
            applyStealthToMenuParams(allowKeyboardFocus = false)
            if (menuBinding.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(menuBinding.root, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun updateKeyboardModeRadioColors(useBuiltIn: Boolean) {
        if (!::menuBinding.isInitialized) return
        menuBinding.rbKeyboardBuiltIn.setTextColor(
            getColor(if (useBuiltIn) R.color.rd_accent_cyan else R.color.rd_text_secondary)
        )
        menuBinding.rbKeyboardSystem.setTextColor(
            getColor(if (!useBuiltIn) R.color.rd_accent_cyan else R.color.rd_text_secondary)
        )
    }

    private fun applyKeyboardModeToInputs(root: View = menuBinding.root) {
        if (!::menuBinding.isInitialized) return
        val useBuiltIn = prefs.useBuiltInKeyboard
        if (root is EditText) {
            root.showSoftInputOnFocus = !useBuiltIn
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                applyKeyboardModeToInputs(root.getChildAt(i))
            }
        }
        if (useBuiltIn && ::menuParams.isInitialized) {
            applyStealthToMenuParams(allowKeyboardFocus = false)
            if (menuBinding.root.isAttachedToWindow) {
                try {
                    windowManager.updateViewLayout(menuBinding.root, menuParams)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun preferredKbModeForEditText(et: EditText): KbMode {
        return when (et.id) {
            R.id.etOverlayToken, R.id.etSpeedBindAddr -> KbMode.HEX
            R.id.etProcessSearch, R.id.etOverlayPackage, R.id.etCustomRegionFilter -> KbMode.ABC
            else -> KbMode.NUM
        }
    }

    private fun openBuiltInKeyboard(target: EditText) {
        if (!::menuBinding.isInitialized) return
        target.showSoftInputOnFocus = false
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(target.windowToken, 0)
        restoreMenuNoFocus()

        val switchingTarget = activeKbTarget !== target
        activeKbTarget = target
        if (switchingTarget || menuBinding.builtInKeyboardOverlay.visibility != View.VISIBLE) {
            activeKbMode = preferredKbModeForEditText(target)
            kbShiftEnabled = false
        }
        val len = target.text?.length ?: 0
        val sel = target.selectionStart
        if (switchingTarget || sel < 0 || sel > len) {
            target.setSelection(len)
        }
        updateBuiltInKbModeUi()
        renderBuiltInKeyboardKeys()
        syncBuiltInKbPreview()
        menuBinding.builtInKeyboardOverlay.visibility = View.VISIBLE
    }

    private fun hideBuiltInKeyboard() {
        if (!::menuBinding.isInitialized) return
        menuBinding.builtInKeyboardOverlay.visibility = View.GONE
        activeKbTarget = null
    }

    private fun setupBuiltInKeyboard() {
        menuBinding.btnKbCursorLeft.setOnClickListener { moveKbCursor(-1) }
        menuBinding.btnKbCursorRight.setOnClickListener { moveKbCursor(1) }
        menuBinding.btnKbModeAbc.setOnClickListener {
            activeKbMode = KbMode.ABC
            updateBuiltInKbModeUi()
            renderBuiltInKeyboardKeys()
        }
        menuBinding.btnKbModeNum.setOnClickListener {
            activeKbMode = KbMode.NUM
            updateBuiltInKbModeUi()
            renderBuiltInKeyboardKeys()
        }
        menuBinding.btnKbModeHex.setOnClickListener {
            activeKbMode = KbMode.HEX
            updateBuiltInKbModeUi()
            renderBuiltInKeyboardKeys()
        }
        menuBinding.btnKbHide.setOnClickListener { hideBuiltInKeyboard() }

        updateBuiltInKbModeUi()
        renderBuiltInKeyboardKeys()
    }

    private fun updateBuiltInKbModeUi() {
        val activeColor = getColor(R.color.rd_accent_cyan)
        val inactiveColor = getColor(R.color.rd_text_secondary)
        val modes = listOf(
            KbMode.ABC to menuBinding.btnKbModeAbc,
            KbMode.NUM to menuBinding.btnKbModeNum,
            KbMode.HEX to menuBinding.btnKbModeHex
        )
        for ((mode, btn) in modes) {
            val active = mode == activeKbMode
            btn.setBackgroundResource(if (active) R.drawable.bg_card_selected else R.drawable.bg_button_secondary)
            btn.setTextColor(if (active) activeColor else inactiveColor)
        }
    }

    private fun syncBuiltInKbPreview() {
        val target = activeKbTarget
        if (target == null) {
            menuBinding.tvKbPreview.text = "|"
            return
        }
        val text = target.text?.toString() ?: ""
        val cursor = target.selectionStart.coerceIn(0, text.length)
        val ssb = SpannableStringBuilder()
        ssb.append(text.substring(0, cursor))
        val pipeStart = ssb.length
        ssb.append("|")
        ssb.setSpan(
            ForegroundColorSpan(getColor(R.color.rd_accent_cyan)),
            pipeStart,
            pipeStart + 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        ssb.append(text.substring(cursor))
        menuBinding.tvKbPreview.text = ssb
    }

    private fun moveKbCursor(delta: Int) {
        val target = activeKbTarget ?: return
        val len = target.text?.length ?: 0
        val current = target.selectionStart.let { if (it < 0) len else it }
        val next = (current + delta).coerceIn(0, len)
        target.setSelection(next)
        syncBuiltInKbPreview()
    }

    private fun handleKbAction(action: String) {
        val target = activeKbTarget ?: return
        val editable = target.text ?: return
        val len = editable.length
        var start = target.selectionStart.let { if (it < 0) len else it }.coerceIn(0, len)
        var end = target.selectionEnd.let { if (it < 0) start else it }.coerceIn(0, len)
        if (start > end) {
            val tmp = start
            start = end
            end = tmp
        }

        when (action) {
            "SHIFT" -> {
                kbShiftEnabled = !kbShiftEnabled
                renderBuiltInKeyboardKeys()
                return
            }
            "CLR" -> {
                editable.clear()
                target.setSelection(0)
            }
            "BACKSPACE" -> {
                if (start != end) {
                    editable.delete(start, end)
                    target.setSelection(start)
                } else if (start > 0) {
                    editable.delete(start - 1, start)
                    target.setSelection(start - 1)
                }
            }
            "SIGN" -> {
                val cur = editable.toString()
                if (cur.startsWith("-")) {
                    editable.delete(0, 1)
                    target.setSelection((start - 1).coerceAtLeast(0))
                } else {
                    editable.insert(0, "-")
                    target.setSelection((start + 1).coerceAtMost(editable.length))
                }
            }
            "ENTER", "OK" -> {
                hideBuiltInKeyboard()
                return
            }
            "SPACE" -> {
                editable.replace(start, end, " ")
                target.setSelection((start + 1).coerceAtMost(editable.length))
            }
            else -> {
                editable.replace(start, end, action)
                target.setSelection((start + action.length).coerceAtMost(editable.length))
            }
        }
        syncBuiltInKbPreview()
    }

    private enum class KbKeyStyle { NORMAL, CYAN_ACCENT, CLEAR, CONFIRM }

    private data class KbKeySpec(
        val label: String,
        val action: String = label,
        val weight: Float = 1f,
        val style: KbKeyStyle = KbKeyStyle.NORMAL
    )

    private fun makeKbKeyDrawable(style: KbKeyStyle): GradientDrawable {
        val density = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f * density
            when (style) {
                KbKeyStyle.NORMAL -> {
                    setColor(Color.parseColor("#172231"))
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor("#2A3B52"))
                }
                KbKeyStyle.CYAN_ACCENT -> {
                    setColor(Color.parseColor("#112D3C"))
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor("#00B8D4"))
                }
                KbKeyStyle.CLEAR -> {
                    setColor(Color.parseColor("#34131D"))
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor("#881337"))
                }
                KbKeyStyle.CONFIRM -> {
                    setColor(Color.parseColor("#00E5FF"))
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor("#67E8F9"))
                }
            }
        }
    }

    private fun renderBuiltInKeyboardKeys() {
        val container = menuBinding.kbKeysContainer
        container.removeAllViews()
        val density = resources.displayMetrics.density
        val gapPx = (2f * density).toInt().coerceAtLeast(1)
        val rowGapPx = (4f * density).toInt().coerceAtLeast(2)
        val keyHeightPx = if (activeKbMode == KbMode.ABC) {
            (34f * density).toInt()
        } else {
            (38f * density).toInt()
        }

        val rows: List<List<KbKeySpec>> = when (activeKbMode) {
            KbMode.ABC -> {
                fun ch(lower: String): KbKeySpec {
                    val v = if (kbShiftEnabled) lower.uppercase(Locale.US) else lower
                    return KbKeySpec(v, v)
                }
                listOf(
                    listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { KbKeySpec(it) },
                    listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map(::ch),
                    listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").map(::ch) + listOf(KbKeySpec("["), KbKeySpec("]")),
                    listOf(
                        KbKeySpec("⇧", "SHIFT", 1.15f, if (kbShiftEnabled) KbKeyStyle.CYAN_ACCENT else KbKeyStyle.NORMAL)
                    ) + listOf("z", "x", "c", "v", "b", "n", "m").map(::ch) + listOf(
                        KbKeySpec("-"),
                        KbKeySpec("="),
                        KbKeySpec("/"),
                        KbKeySpec("←", "BACKSPACE", 1.15f)
                    ),
                    listOf(
                        KbKeySpec("0x", "0x", 1.0f, KbKeyStyle.CYAN_ACCENT),
                        KbKeySpec("CLR", "CLR", 1.15f, KbKeyStyle.CLEAR),
                        KbKeySpec("~", "~", 0.85f),
                        KbKeySpec("SPACE", "SPACE", 2.4f),
                        KbKeySpec("\"", "\"", 0.8f),
                        KbKeySpec(":", ":", 0.8f),
                        KbKeySpec(";", ";", 0.8f),
                        KbKeySpec(",", ",", 0.8f),
                        KbKeySpec(".", ".", 0.8f),
                        KbKeySpec("↵", "ENTER", 1.05f),
                        KbKeySpec("✓", "OK", 1.35f, KbKeyStyle.CONFIRM)
                    )
                )
            }
            KbMode.HEX -> listOf(
                listOf(
                    KbKeySpec("A", "A", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("B", "B", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("C", "C", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("["),
                    KbKeySpec("✕", "CLR", 1f, KbKeyStyle.CLEAR)
                ),
                listOf(
                    KbKeySpec("D", "D", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("E", "E", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("F", "F", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("]"),
                    KbKeySpec("←", "BACKSPACE")
                ),
                listOf(
                    KbKeySpec("1"),
                    KbKeySpec("2"),
                    KbKeySpec("3"),
                    KbKeySpec(";"),
                    KbKeySpec(":")
                ),
                listOf(
                    KbKeySpec("4"),
                    KbKeySpec("5"),
                    KbKeySpec("6"),
                    KbKeySpec("-"),
                    KbKeySpec("*")
                ),
                listOf(
                    KbKeySpec("7"),
                    KbKeySpec("8"),
                    KbKeySpec("9"),
                    KbKeySpec("0x", "0x", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("+")
                ),
                listOf(
                    KbKeySpec("~"),
                    KbKeySpec("0"),
                    KbKeySpec("%"),
                    KbKeySpec("."),
                    KbKeySpec(","),
                    KbKeySpec("?"),
                    KbKeySpec("✓", "OK", 1.35f, KbKeyStyle.CONFIRM)
                )
            )
            KbMode.NUM -> listOf(
                listOf(
                    KbKeySpec("1"),
                    KbKeySpec("2"),
                    KbKeySpec("3"),
                    KbKeySpec("-"),
                    KbKeySpec("✕", "CLR", 1f, KbKeyStyle.CLEAR)
                ),
                listOf(
                    KbKeySpec("4"),
                    KbKeySpec("5"),
                    KbKeySpec("6"),
                    KbKeySpec("+/-", "SIGN", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("←", "BACKSPACE")
                ),
                listOf(
                    KbKeySpec("7"),
                    KbKeySpec("8"),
                    KbKeySpec("9"),
                    KbKeySpec(";"),
                    KbKeySpec(":")
                ),
                listOf(
                    KbKeySpec("."),
                    KbKeySpec("0"),
                    KbKeySpec(","),
                    KbKeySpec("e"),
                    KbKeySpec("✓", "OK", 1f, KbKeyStyle.CONFIRM)
                )
            )
        }

        rows.forEachIndexed { rowIdx, keys ->
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIdx > 0) topMargin = rowGapPx
                }
            }
            for (spec in keys) {
                val btn = Button(this).apply {
                    text = spec.label
                    isAllCaps = false
                    minWidth = 0
                    minHeight = 0
                    setPadding(0, 0, 0, 0)
                    gravity = Gravity.CENTER
                    textSize = when {
                        spec.label == "SPACE" || spec.label == "CLR" -> 10.5f
                        activeKbMode == KbMode.ABC && spec.label.length == 1 -> 13f
                        else -> 14f
                    }
                    typeface = if (spec.style == KbKeyStyle.CONFIRM || spec.style == KbKeyStyle.CYAN_ACCENT) {
                        Typeface.DEFAULT_BOLD
                    } else {
                        Typeface.DEFAULT
                    }
                    setTextColor(
                        when (spec.style) {
                            KbKeyStyle.NORMAL -> Color.parseColor("#F1F5F9")
                            KbKeyStyle.CYAN_ACCENT -> Color.parseColor("#22D3EE")
                            KbKeyStyle.CLEAR -> Color.parseColor("#FB7185")
                            KbKeyStyle.CONFIRM -> Color.parseColor("#05090E")
                        }
                    )
                    background = makeKbKeyDrawable(spec.style)
                    layoutParams = LinearLayout.LayoutParams(0, keyHeightPx, spec.weight).apply {
                        leftMargin = gapPx
                        rightMargin = gapPx
                    }
                    setOnClickListener {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        handleKbAction(spec.action)
                    }
                }
                rowLayout.addView(btn)
            }
            container.addView(rowLayout)
        }
    }

    private fun installStealthFocusHandlers(view: View) {
        when (view) {
            is EditText -> {
                view.showSoftInputOnFocus = !prefs.useBuiltInKeyboard
                view.setOnTouchListener { v, event ->
                    val et = v as EditText
                    if (prefs.useBuiltInKeyboard) {
                        et.showSoftInputOnFocus = false
                        if (event.action == MotionEvent.ACTION_UP) {
                            openBuiltInKeyboard(et)
                        }
                    } else {
                        if (event.action == MotionEvent.ACTION_DOWN) {
                            enableMenuKeyboardFocus(et)
                        }
                    }
                    false
                }
                view.setOnEditorActionListener { _, _, _ ->
                    restoreMenuNoFocus()
                    false
                }
            }
            is Button, is CheckBox -> {
                if (!isDescendantOf(view, menuBinding.builtInKeyboardOverlay)) {
                    view.setOnTouchListener { _, event ->
                        if (event.action == MotionEvent.ACTION_UP) {
                            restoreMenuNoFocus()
                        }
                        false
                    }
                }
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                installStealthFocusHandlers(view.getChildAt(i))
            }
        }
    }

    private fun isDescendantOf(child: View, ancestor: View): Boolean {
        var cur: Any? = child
        while (cur is View) {
            if (cur === ancestor) return true
            cur = cur.parent
        }
        return false
    }

    private fun logConsole(@Suppress("UNUSED_PARAMETER") msg: String) {
        // Tab Scripts/Console đã được gỡ bỏ theo yêu cầu.
    }
}
