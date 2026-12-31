package com.ramdaemon.overlay

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.ramdaemon.overlay.ui.MainScreen
import com.ramdaemon.overlay.ui.MainUiState
import com.ramdaemon.overlay.ui.RdTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: AppPrefs
    private val uiState = MainUiState()
    private var diagLoadedForRoot: Boolean? = null
    private var diagJob: Job? = null
    private var lastBubbleNotifyMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = AppPrefs(this)

        setContent {
            RdTheme {
                MainScreen(
                    state = uiState,
                    onGrantOverlay = {
                        if (!Settings.canDrawOverlays(this)) {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")
                            )
                            startActivity(intent)
                        }
                    },
                    onBubbleSizeChange = { sizeDp ->
                        if (uiState.bubbleSizeDp != sizeDp) {
                            uiState.bubbleSizeDp = sizeDp
                            prefs.bubbleSizeDp = sizeDp
                            val now = System.currentTimeMillis()
                            if (now - lastBubbleNotifyMs >= 80L) {
                                lastBubbleNotifyMs = now
                                notifyServiceBubbleSize()
                            }
                        }
                    },
                    onUseRootChange = { isChecked ->
                        uiState.useRoot = isChecked
                        if (prefs.useRoot != isChecked) {
                            prefs.useRoot = isChecked
                            loadSavedFields(refreshDiagnostic = true)
                        }
                    },
                    onAntiDetectChange = { isChecked ->
                        uiState.antiDetectMenu = isChecked
                        prefs.antiDetectMenu = isChecked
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

        loadSavedFields(refreshDiagnostic = true)
        refreshPermissionUi()
        refreshOverlayButtonState()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionUi()
        refreshOverlayButtonState()
        loadSavedFields(refreshDiagnostic = false)
    }

    private fun loadSavedFields(refreshDiagnostic: Boolean = false) {
        uiState.useRoot = prefs.useRoot
        uiState.antiDetectMenu = prefs.antiDetectMenu
        uiState.bubbleSizeDp = prefs.bubbleSizeDp

        val needDiag = refreshDiagnostic || diagLoadedForRoot != prefs.useRoot
        if (needDiag) {
            val targetUseRoot = prefs.useRoot
            diagLoadedForRoot = targetUseRoot
            uiState.engineInfoText = "Đang kiểm tra KPM Engine..."
            diagJob?.cancel()
            diagJob = lifecycleScope.launch {
                val diag = RamDaemonClient.getEnvironmentDiagnostic(this@MainActivity, targetUseRoot)
                uiState.engineInfoText = formatConciseDiagnostic(diag)
            }
        }
    }

    private fun formatConciseDiagnostic(raw: String): String {
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val kpmLine = lines.firstOrNull { it.startsWith("Trạng thái KPM:") }
            ?.removePrefix("Trạng thái KPM:")
            ?.trim()
        val engRaw = lines.firstOrNull { it.contains("Lõi:") }
            ?.substringAfter("Lõi:")
            ?.trim()
        val engShort = when {
            engRaw == null -> null
            engRaw.contains("KERNEL", ignoreCase = true) || engRaw.contains("THUẦN KPM", ignoreCase = true) -> "Thuần KPM"
            engRaw.contains("KPM_REQUIRED", ignoreCase = true) -> "Chờ nạp KPM"
            else -> engRaw
        }
        val tsLine = lines.firstOrNull { it.startsWith("TimeScale Core:") }
            ?.removePrefix("TimeScale Core:")
            ?.substringBefore("|")
            ?.trim()

        val out = mutableListOf<String>()
        if (!kpmLine.isNullOrEmpty()) {
            out.add("• KPM: $kpmLine")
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
        prefs.useRoot = uiState.useRoot
        prefs.antiDetectMenu = uiState.antiDetectMenu

        if (!Settings.canDrawOverlays(this)) {
            uiState.statusText = "Vui lòng cấp quyền 'Hiển thị trên ứng dụng khác' trước!"
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        if (FloatingOverlayService.isRunning) {
            stopService(Intent(this, FloatingOverlayService::class.java))
            uiState.statusText = "Trạng thái: Đã tắt nút nổi"
        } else {
            prefs.lastOverlayError = ""
            val intent = Intent(this, FloatingOverlayService::class.java)
            try {
                startService(intent)
                uiState.statusText = "Trạng thái: Đã bật nút nổi (chọn app & PID trong menu)"
            } catch (e: Exception) {
                uiState.statusText = "Không bật được nút nổi: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        lifecycleScope.launch {
            delay(350L)
            refreshOverlayButtonState()
        }
    }

    private fun refreshPermissionUi() {
        uiState.overlayPermissionGranted = Settings.canDrawOverlays(this)
    }

    private fun refreshOverlayButtonState() {
        uiState.isOverlayRunning = FloatingOverlayService.isRunning
        val err = prefs.lastOverlayError
        if (err.isNotBlank() && !FloatingOverlayService.isRunning) {
            uiState.statusText = "Lỗi nút nổi: $err"
        }
    }
}
