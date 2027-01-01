package com.ramdaemon.overlay

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.ramdaemon.overlay.ui.MainScreen
import com.ramdaemon.overlay.ui.MainScreenUiState
import com.ramdaemon.overlay.ui.theme.RamDaemonTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var prefs: AppPrefs
    private var diagLoadedForRoot: Boolean? = null
    private var diagJob: Job? = null
    private var overlaySyncJob: Job? = null
    private var lastBubbleNotifyMs: Long = 0L

    private val uiState = MutableStateFlow(MainScreenUiState())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        prefs = AppPrefs(this)

        loadSavedFields(refreshDiagnostic = true)
        refreshPermissionUi()
        refreshOverlayButtonState()

        setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides this@MainActivity) {
                val state by uiState.collectAsStateWithLifecycle(lifecycleOwner = this@MainActivity)
                RamDaemonTheme {
                MainScreen(
                    state = state,
                    onRequestOverlayPermission = { requestOverlayPermission() },
                    onBubbleSizeChanging = { sizeDp ->
                        val clamped = sizeDp.coerceIn(44, 112)
                        uiState.update { it.copy(bubbleSizeDp = clamped) }
                        if (prefs.bubbleSizeDp != clamped) {
                            prefs.bubbleSizeDp = clamped
                            val now = System.currentTimeMillis()
                            if (now - lastBubbleNotifyMs >= 80L) {
                                lastBubbleNotifyMs = now
                                notifyServiceBubbleSize()
                            }
                        }
                    },
                    onBubbleSizeCommit = { sizeDp ->
                        val clamped = sizeDp.coerceIn(44, 112)
                        prefs.bubbleSizeDp = clamped
                        uiState.update { it.copy(bubbleSizeDp = clamped) }
                        notifyServiceBubbleSize()
                    },
                    onUseRootChanged = { checked ->
                        if (prefs.useRoot != checked) {
                            prefs.useRoot = checked
                            loadSavedFields(refreshDiagnostic = true)
                        }
                    },
                    onAntiDetectChanged = { checked ->
                        prefs.antiDetectMenu = checked
                        uiState.update { it.copy(antiDetectMenu = checked) }
                        if (FloatingOverlayService.isRunning) {
                            val intent = Intent(this, FloatingOverlayService::class.java).apply {
                                action = FloatingOverlayService.ACTION_UPDATE_STEALTH
                            }
                            try {
                                startService(intent)
                            } catch (_: Exception) {
                            }
                        }
                    },
                    onToggleOverlay = { handleToggleOverlay() }
                )
            }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionUi()
        refreshOverlayButtonState()
        loadSavedFields(refreshDiagnostic = false)
    }

    private fun requestOverlayPermission() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }
    }

    private fun loadSavedFields(refreshDiagnostic: Boolean = false) {
        val sizeDp = prefs.bubbleSizeDp.coerceIn(44, 112)
        uiState.update {
            it.copy(
                useRoot = prefs.useRoot,
                antiDetectMenu = prefs.antiDetectMenu,
                bubbleSizeDp = sizeDp
            )
        }

        val needDiag = refreshDiagnostic || diagLoadedForRoot != prefs.useRoot
        if (needDiag) {
            val targetUseRoot = prefs.useRoot
            diagLoadedForRoot = targetUseRoot
            uiState.update { it.copy(engineInfoText = "Đang kiểm tra Module...") }
            diagJob?.cancel()
            diagJob = lifecycleScope.launch {
                val diag = RamDaemonClient.getEnvironmentDiagnostic(this@MainActivity, targetUseRoot)
                uiState.update { it.copy(engineInfoText = formatConciseDiagnostic(diag)) }
            }
        }
    }

    private fun formatConciseDiagnostic(raw: String): String {
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val modLine = lines.firstOrNull { it.startsWith("Trạng thái Module:") }
            ?.removePrefix("Trạng thái Module:")
            ?.trim()
        val engRaw = lines.firstOrNull { it.contains("Lõi:") }
            ?.substringAfter("Lõi:")
            ?.trim()
        val engShort = when {
            engRaw == null -> null
            engRaw.contains("KERNEL", ignoreCase = true) -> "Kernel KPM"
            engRaw.contains("ROOT", ignoreCase = true) -> "Root Daemon"
            else -> engRaw
        }
        val tsLine = lines.firstOrNull { it.startsWith("TimeScale Core:") }
            ?.removePrefix("TimeScale Core:")
            ?.substringBefore("|")
            ?.trim()

        val out = mutableListOf<String>()
        if (!modLine.isNullOrEmpty()) {
            out.add("• Module: $modLine")
        }
        val details = buildList {
            if (!engShort.isNullOrEmpty()) add("Lõi: $engShort")
            if (!tsLine.isNullOrEmpty()) add("TimeScale: $tsLine")
        }
        if (details.isNotEmpty()) {
            out.add("• ${details.joinToString(" · ")}")
        }
        return if (out.isNotEmpty()) out.joinToString("\n") else lines.take(2).joinToString("\n")
    }

    private fun notifyServiceBubbleSize() {
        if (FloatingOverlayService.isRunning) {
            val intent = Intent(this, FloatingOverlayService::class.java).apply {
                action = FloatingOverlayService.ACTION_UPDATE_BUBBLE_SIZE
            }
            try {
                startService(intent)
            } catch (_: Exception) {
            }
        }
    }

    private fun handleToggleOverlay() {
        val state = uiState.value
        prefs.useRoot = state.useRoot
        prefs.antiDetectMenu = state.antiDetectMenu

        if (!Settings.canDrawOverlays(this)) {
            uiState.update {
                it.copy(statusText = "Vui lòng cấp quyền 'Hiển thị trên ứng dụng khác' trước!")
            }
            requestOverlayPermission()
            return
        }

        val shouldStart = !state.overlayRunning
        overlaySyncJob?.cancel()
        if (!shouldStart) {
            uiState.update {
                it.copy(
                    overlayRunning = false,
                    statusText = "Trạng thái: Đã tắt nút nổi"
                )
            }
            stopService(Intent(this, FloatingOverlayService::class.java))
        } else {
            prefs.lastOverlayError = ""
            uiState.update {
                it.copy(
                    overlayRunning = true,
                    statusText = "Trạng thái: Đã bật nút nổi (chọn app & PID trong menu)"
                )
            }
            val intent = Intent(this, FloatingOverlayService::class.java)
            try {
                startService(intent)
            } catch (e: Exception) {
                uiState.update {
                    it.copy(
                        overlayRunning = false,
                        statusText = "Không bật được nút nổi: ${e.message ?: e.javaClass.simpleName}"
                    )
                }
                return
            }
        }
        overlaySyncJob = lifecycleScope.launch {
            delay(350L)
            refreshOverlayButtonState()
        }
    }

    private fun refreshPermissionUi() {
        val granted = Settings.canDrawOverlays(this)
        uiState.update { it.copy(overlayPermissionGranted = granted) }
    }

    private fun refreshOverlayButtonState() {
        val running = FloatingOverlayService.isRunning
        val err = prefs.lastOverlayError
        uiState.update { cur ->
            cur.copy(
                overlayRunning = running,
                statusText = if (err.isNotBlank() && !running) "Lỗi nút nổi: $err" else cur.statusText
            )
        }
    }
}
