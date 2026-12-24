package com.ramdaemon.overlay

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ramdaemon.overlay.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPrefs
    private var diagLoadedForRoot: Boolean? = null

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshPermissionUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPrefs(this)
        lifecycleScope.launch {
            try {
                val report = RamDaemonClient.cleanupStaleDaemonsOnLaunch(this@MainActivity, prefs.useRoot)
                if (report.killedProcesses > 0 || report.removedFiles > 0) {
                    val cur = binding.tvPingResult.text?.toString().orEmpty()
                    if (cur.isBlank() || cur.startsWith("Trạng thái: Sẵn sàng")) {
                        binding.tvPingResult.text =
                            "Đã tự dọn ${report.killedProcesses} daemon cũ & ${report.removedFiles} file bị kẹt."
                    }
                }
            } catch (_: Throwable) {
            }
        }
        loadSavedFields(refreshDiagnostic = true)
        setupListeners()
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
        binding.etMainPackage.setText(prefs.packageName)
        if (prefs.pid > 0) {
            binding.etMainPid.setText(prefs.pid.toString())
        }
        binding.etMainToken.setText(prefs.token)
        binding.cbMainUseRoot.isChecked = prefs.useRoot
        binding.cbMainAntiDetect.isChecked = prefs.antiDetectMenu

        val sizeDp = prefs.bubbleSizeDp
        binding.seekBubbleSizeMain.progress = (sizeDp - 44).coerceIn(0, 68)
        updateBubblePreview(sizeDp)

        val needDiag = refreshDiagnostic || diagLoadedForRoot != prefs.useRoot
        if (needDiag) {
            val targetUseRoot = prefs.useRoot
            diagLoadedForRoot = targetUseRoot
            lifecycleScope.launch {
                val (binPath, binExists, filesDir) = withContext(Dispatchers.IO) {
                    val bp = RamDaemonClient.getBuiltInBinaryPath(this@MainActivity)
                    Triple(bp, File(bp).exists(), RamDaemonClient.getWorkDir(this@MainActivity).absolutePath)
                }
                binding.tvMainEngineInfo.text = buildString {
                    append("Engine nội bộ: ")
                    append(if (binExists) "Sẵn sàng ($binPath)" else "Đang chờ build native")
                    append("\nThư mục dữ liệu/state: $filesDir")
                }
                if (binExists) {
                    val diag = RamDaemonClient.getEnvironmentDiagnostic(this@MainActivity, targetUseRoot)
                    binding.tvMainEngineInfo.text = buildString {
                        append("Engine nội bộ: Sẵn sàng")
                        append("\n$diag")
                    }
                }
            }
        }
    }

    private fun updateBubblePreview(sizeDp: Int) {
        binding.tvBubbleSizeValue.text = "Kích thước hiện tại: $sizeDp dp"
        val density = resources.displayMetrics.density
        val sizePx = (sizeDp * density).toInt()
        val logoPx = (sizePx * 0.68f).toInt()

        binding.previewBubbleBox.layoutParams?.let { boxLp ->
            boxLp.width = sizePx
            boxLp.height = sizePx
            binding.previewBubbleBox.layoutParams = boxLp
        }

        binding.previewBubbleLogo.layoutParams?.let { logoLp ->
            logoLp.width = logoPx
            logoLp.height = logoPx
            binding.previewBubbleLogo.layoutParams = logoLp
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
        prefs.packageName = binding.etMainPackage.text.toString().trim()
        prefs.pid = binding.etMainPid.text.toString().trim().toIntOrNull() ?: 0
        prefs.token = binding.etMainToken.text.toString().trim()
        prefs.useRoot = binding.cbMainUseRoot.isChecked
        prefs.antiDetectMenu = binding.cbMainAntiDetect.isChecked
    }

    private fun setupListeners() {
        binding.cbMainUseRoot.setOnCheckedChangeListener { _, isChecked ->
            if (prefs.useRoot != isChecked) {
                prefs.useRoot = isChecked
                loadSavedFields(refreshDiagnostic = true)
            }
        }

        binding.btnGrantOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }

        binding.btnGrantNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        binding.seekBubbleSizeMain.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val sizeDp = 44 + progress
                updateBubblePreview(sizeDp)
                if (fromUser) {
                    prefs.bubbleSizeDp = sizeDp
                    notifyServiceBubbleSize()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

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

        binding.btnPickUserAppMain.setOnClickListener {
            showUserAppPickerDialog()
        }

        binding.btnAutoResolveStart.setOnClickListener {
            saveFields()
            resolveAndConnectCurrent()
        }

        binding.btnToggleOverlay.setOnClickListener {
            saveFields()
            if (!Settings.canDrawOverlays(this)) {
                binding.tvPingResult.text = "Vui lòng cấp quyền 'Hiển thị trên ứng dụng khác' trước!"
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
                return@setOnClickListener
            }

            if (FloatingOverlayService.isRunning) {
                stopService(Intent(this, FloatingOverlayService::class.java))
            } else {
                prefs.lastOverlayError = ""
                val intent = Intent(this, FloatingOverlayService::class.java)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        ContextCompat.startForegroundService(this, intent)
                    } else {
                        startService(intent)
                    }
                    binding.tvPingResult.text = "Trạng thái: Đang bật nút nổi..."
                } catch (e: Exception) {
                    binding.tvPingResult.text = "Không bật được nút nổi: ${e.message ?: e.javaClass.simpleName}"
                }
            }
            binding.root.postDelayed({ refreshOverlayButtonState() }, 350)
        }
    }

    private fun resolveAndConnectCurrent() {
        binding.tvPingResult.text = "Đang tự tìm PID và khởi chạy daemon nội bộ..."
        lifecycleScope.launch {
            val res = RamDaemonClient.autoConnectByPackageOrPid(
                this@MainActivity,
                prefs.packageName,
                prefs.pid,
                prefs.useRoot
            )
            if (res.pid > 0) {
                prefs.pid = res.pid
                binding.etMainPid.setText(res.pid.toString())
            }
            if (res.token.isNotBlank()) {
                prefs.token = res.token
                binding.etMainToken.setText(res.token)
            }
            binding.tvPingResult.text = res.log
        }
    }

    private fun showUserAppPickerDialog() {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val etSearch = EditText(this).apply {
            hint = "Tìm tên app hoặc package..."
            setBackgroundResource(R.drawable.bg_input)
            setTextColor(getColor(R.color.rd_text_primary))
            setHintTextColor(0xFF64748B.toInt())
            setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
            textSize = 13f
        }
        container.addView(etSearch)

        val tvInfo = TextView(this).apply {
            text = "Đang tải danh sách ứng dụng..."
            setTextColor(getColor(R.color.rd_text_secondary))
            textSize = 11.5f
        }
        container.addView(tvInfo)

        val listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (340 * density).toInt()
            )
        }
        container.addView(listView)

        val adapter = UserAppListAdapter(this)
        listView.adapter = adapter

        val dialog = AlertDialog.Builder(this)
            .setTitle("Chọn ứng dụng đang chạy")
            .setView(container)
            .setNegativeButton("Đóng", null)
            .create()

        fun reloadApps() {
            tvInfo.text = "Đang quét ứng dụng đang chạy..."
            lifecycleScope.launch {
                val apps = UserAppHelper.loadRunningApps(
                    this@MainActivity,
                    useRoot = prefs.useRoot
                )
                adapter.submitList(apps)
                tvInfo.text = if (apps.isEmpty()) {
                    "Không có ứng dụng nào đang chạy (hãy mở app/game trước)."
                } else {
                    "Tìm thấy ${apps.size} ứng dụng đang chạy. Chạm để chọn & gắn PID."
                }
            }
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                adapter.applyFilter(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        listView.setOnItemClickListener { _, _, position, _ ->
            val selected = adapter.getItem(position)
            val isSubprocess = selected.processName.contains(':') && selected.pid > 0
            prefs.packageName = if (isSubprocess) "" else selected.packageName
            prefs.pid = selected.pid
            prefs.token = ""
            binding.etMainPackage.setText(prefs.packageName)
            binding.etMainPid.setText(if (selected.pid > 0) selected.pid.toString() else "")
            binding.etMainToken.setText("")
            dialog.dismiss()
            saveFields()
            resolveAndConnectCurrent()
        }

        dialog.show()
        reloadApps()
    }

    private fun refreshPermissionUi() {
        val overlayOk = Settings.canDrawOverlays(this)
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        binding.tvPermissionStatus.text = buildString {
            append("• Quyền nút nổi (Overlay): ")
            append(if (overlayOk) "ĐÃ CẤP" else "CHƯA CẤP")
            append("\n• Quyền thông báo (Foreground): ")
            append(if (notifOk) "ĐÃ CẤP" else "CHƯA CẤP")
        }
        binding.btnGrantOverlay.isEnabled = !overlayOk
        binding.btnGrantNotif.isEnabled = !notifOk
    }

    private fun refreshOverlayButtonState() {
        binding.btnToggleOverlay.text = if (FloatingOverlayService.isRunning) {
            "Tắt Nút Nổi"
        } else {
            "Bật Nút Nổi"
        }
        val err = prefs.lastOverlayError
        if (err.isNotBlank() && !FloatingOverlayService.isRunning) {
            binding.tvPingResult.text = "Lỗi nút nổi: $err"
        }
    }
}
