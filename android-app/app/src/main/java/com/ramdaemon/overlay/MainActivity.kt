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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: AppPrefs
    private val uiState = MainUiState()
    private var diagLoadedForRoot: Boolean? = null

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
                        uiState.bubbleSizeDp = sizeDp
                        prefs.bubbleSizeDp = sizeDp
                        notifyServiceBubbleSize()
                    },
                    onPackageChange = { uiState.packageName = it },
                    onPidChange = { uiState.pidText = it },
                    onTokenChange = { uiState.tokenText = it },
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
                    onOpenAppPicker = { openUserAppPicker() },
                    onDismissAppPicker = { uiState.showAppPicker = false },
                    onSelectApp = { selected ->
                        val isSubprocess = selected.processName.contains(':') && selected.pid > 0
                        prefs.packageName = if (isSubprocess) "" else selected.packageName
                        prefs.pid = selected.pid
                        prefs.token = ""
                        uiState.packageName = prefs.packageName
                        uiState.pidText = if (selected.pid > 0) selected.pid.toString() else ""
                        uiState.tokenText = ""
                        uiState.showAppPicker = false
                        saveFields()
                        resolveAndConnectCurrent()
                    },
                    onAutoResolveStart = {
                        saveFields()
                        resolveAndConnectCurrent()
                    },
                    onToggleOverlay = { handleToggleOverlay() }
                )
            }
        }

        lifecycleScope.launch {
            try {
                if (!FloatingOverlayService.isRunning) {
                    val report = RamDaemonClient.cleanupStaleDaemonsOnLaunch(this@MainActivity, prefs.useRoot)
                    if (report.killedProcesses > 0 || report.removedFiles > 0) {
                        val cur = uiState.statusText
                        if (cur.isBlank() || cur.startsWith("Trạng thái: Sẵn sàng")) {
                            uiState.statusText =
                                "Đã tự dọn ${report.killedProcesses} daemon cũ & ${report.removedFiles} file bị kẹt."
                        }
                    }
                }
            } catch (_: Throwable) {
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
        loadSavedFields(refreshDiagnostic = true)
    }

    private fun loadSavedFields(refreshDiagnostic: Boolean = false) {
        uiState.packageName = prefs.packageName
        if (prefs.pid > 0) {
            uiState.pidText = prefs.pid.toString()
        }
        uiState.tokenText = prefs.token
        uiState.useRoot = prefs.useRoot
        uiState.antiDetectMenu = prefs.antiDetectMenu
        uiState.bubbleSizeDp = prefs.bubbleSizeDp

        val needDiag = refreshDiagnostic || diagLoadedForRoot != prefs.useRoot
        if (needDiag) {
            val targetUseRoot = prefs.useRoot
            diagLoadedForRoot = targetUseRoot
            uiState.engineInfoText = "Chế độ: App UI điều khiển\nĐang kiểm tra Module Core..."
            lifecycleScope.launch {
                val diag = RamDaemonClient.getEnvironmentDiagnostic(this@MainActivity, targetUseRoot)
                uiState.engineInfoText = buildString {
                    append("Chế độ: App UI điều khiển · Lõi: Module")
                    append("\n$diag")
                }
            }
        }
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

    private fun saveFields() {
        prefs.packageName = uiState.packageName.trim()
        prefs.pid = uiState.pidText.trim().toIntOrNull() ?: 0
        prefs.token = uiState.tokenText.trim()
        prefs.useRoot = uiState.useRoot
        prefs.antiDetectMenu = uiState.antiDetectMenu
    }

    private fun handleToggleOverlay() {
        saveFields()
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
        } else {
            prefs.lastOverlayError = ""
            val intent = Intent(this, FloatingOverlayService::class.java)
            try {
                startService(intent)
                uiState.statusText = "Trạng thái: Đang bật nút nổi..."
            } catch (e: Exception) {
                uiState.statusText = "Không bật được nút nổi: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        lifecycleScope.launch {
            delay(350L)
            refreshOverlayButtonState()
        }
    }

    private fun resolveAndConnectCurrent() {
        uiState.statusText = "Đang tự tìm PID và khởi chạy daemon nội bộ..."
        lifecycleScope.launch {
            val res = RamDaemonClient.autoConnectByPackageOrPid(
                this@MainActivity,
                prefs.packageName,
                prefs.pid,
                prefs.useRoot
            )
            if (res.pid > 0) {
                prefs.pid = res.pid
                uiState.pidText = res.pid.toString()
            } else if (!res.ok) {
                prefs.pid = 0
                prefs.token = ""
                uiState.pidText = ""
                uiState.tokenText = ""
            }
            if (res.token.isNotBlank()) {
                prefs.token = res.token
                uiState.tokenText = res.token
            }
            uiState.statusText = res.log
            loadSavedFields(refreshDiagnostic = true)
        }
    }

    private fun openUserAppPicker() {
        uiState.showAppPicker = true
        uiState.pickerInfoText = "Đang quét ứng dụng đang chạy..."
        lifecycleScope.launch {
            val apps = UserAppHelper.loadRunningApps(
                this@MainActivity,
                useRoot = prefs.useRoot
            )
            uiState.pickerApps = apps
            uiState.pickerInfoText = if (apps.isEmpty()) {
                "Không có ứng dụng nào đang chạy (hãy mở app/game trước)."
            } else {
                "Tìm thấy ${apps.size} ứng dụng đang chạy. Chạm để chọn & gắn PID."
            }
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
