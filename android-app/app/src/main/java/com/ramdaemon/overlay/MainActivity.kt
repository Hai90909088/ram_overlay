package com.ramdaemon.overlay

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.SeekBar
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ramdaemon.overlay.databinding.ActivityMainBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPrefs
    private var diagLoadedForRoot: Boolean? = null
    private var diagJob: Job? = null
    private var lastBubbleNotifyMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = AppPrefs(this)

        binding.btnGrantOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }

        binding.seekBubbleSizeMain.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val sizeDp = (44 + progress).coerceIn(44, 112)
                updateBubbleSizePreview(sizeDp)
                if (fromUser && prefs.bubbleSizeDp != sizeDp) {
                    prefs.bubbleSizeDp = sizeDp
                    val now = System.currentTimeMillis()
                    if (now - lastBubbleNotifyMs >= 80L) {
                        lastBubbleNotifyMs = now
                        notifyServiceBubbleSize()
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val sizeDp = (44 + (seekBar?.progress ?: 24)).coerceIn(44, 112)
                prefs.bubbleSizeDp = sizeDp
                notifyServiceBubbleSize()
            }
        })

        binding.cbMainUseRoot.setOnCheckedChangeListener { _, isChecked ->
            if (prefs.useRoot != isChecked) {
                prefs.useRoot = isChecked
                loadSavedFields(refreshDiagnostic = true)
            }
        }

        binding.cbMainAntiDetect.setOnCheckedChangeListener { _, isChecked ->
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
        }

        binding.btnToggleOverlay.setOnClickListener { handleToggleOverlay() }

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
        binding.cbMainUseRoot.isChecked = prefs.useRoot
        binding.cbMainAntiDetect.isChecked = prefs.antiDetectMenu

        val sizeDp = prefs.bubbleSizeDp.coerceIn(44, 112)
        binding.seekBubbleSizeMain.progress = sizeDp - 44
        updateBubbleSizePreview(sizeDp)

        val needDiag = refreshDiagnostic || diagLoadedForRoot != prefs.useRoot
        if (needDiag) {
            val targetUseRoot = prefs.useRoot
            diagLoadedForRoot = targetUseRoot
            binding.tvMainEngineInfo.text = "Đang kiểm tra Module..."
            diagJob?.cancel()
            diagJob = lifecycleScope.launch {
                val diag = RamDaemonClient.getEnvironmentDiagnostic(this@MainActivity, targetUseRoot)
                binding.tvMainEngineInfo.text = formatConciseDiagnostic(diag)
            }
        }
    }

    private fun updateBubbleSizePreview(sizeDp: Int) {
        val clamped = sizeDp.coerceIn(44, 112)
        binding.tvBubbleSizeValue.text = "Kích thước hiện tại: $clamped dp"
        val previewDp = (clamped - 44f) / (112f - 44f) * (76f - 40f) + 40f
        val density = resources.displayMetrics.density
        val boxPx = (previewDp * density).toInt()
        val logoPx = (previewDp * 0.68f * density).toInt()

        binding.previewBubbleBox.layoutParams = binding.previewBubbleBox.layoutParams.apply {
            width = boxPx
            height = boxPx
        }
        binding.previewBubbleLogo.layoutParams = binding.previewBubbleLogo.layoutParams.apply {
            width = logoPx
            height = logoPx
        }
        binding.previewBubbleBox.requestLayout()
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
        prefs.useRoot = binding.cbMainUseRoot.isChecked
        prefs.antiDetectMenu = binding.cbMainAntiDetect.isChecked

        if (!Settings.canDrawOverlays(this)) {
            binding.tvPingResult.text = "Vui lòng cấp quyền 'Hiển thị trên ứng dụng khác' trước!"
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        if (FloatingOverlayService.isRunning) {
            stopService(Intent(this, FloatingOverlayService::class.java))
            binding.tvPingResult.text = "Trạng thái: Đã tắt nút nổi"
        } else {
            prefs.lastOverlayError = ""
            val intent = Intent(this, FloatingOverlayService::class.java)
            try {
                startService(intent)
                binding.tvPingResult.text = "Trạng thái: Đã bật nút nổi (chọn app & PID trong menu)"
            } catch (e: Exception) {
                binding.tvPingResult.text = "Không bật được nút nổi: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        lifecycleScope.launch {
            delay(350L)
            refreshOverlayButtonState()
        }
    }

    private fun refreshPermissionUi() {
        val granted = Settings.canDrawOverlays(this)
        binding.tvPermissionStatus.text = if (granted) {
            "• Quyền nút nổi (Overlay): ĐÃ CẤP"
        } else {
            "• Quyền nút nổi (Overlay): CHƯA CẤP"
        }
        binding.tvPermissionStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (granted) R.color.rd_accent_emerald else R.color.rd_accent_amber
            )
        )
        binding.btnGrantOverlay.isEnabled = !granted
        binding.btnGrantOverlay.alpha = if (granted) 0.55f else 1f
        binding.btnGrantOverlay.text = if (granted) "Đã cấp quyền nổi" else "Cấp quyền nổi"
    }

    private fun refreshOverlayButtonState() {
        val running = FloatingOverlayService.isRunning
        binding.btnToggleOverlay.text = if (running) "Tắt Nút Nổi" else "Bật Nút Nổi"
        binding.btnToggleOverlay.setBackgroundResource(
            if (running) R.drawable.bg_btn_red_solid else R.drawable.bg_button_primary
        )
        binding.btnToggleOverlay.setTextColor(
            ContextCompat.getColor(
                this,
                if (running) R.color.rd_text_primary else R.color.rd_bg_dark
            )
        )
        val err = prefs.lastOverlayError
        if (err.isNotBlank() && !running) {
            binding.tvPingResult.text = "Lỗi nút nổi: $err"
        }
    }
}
