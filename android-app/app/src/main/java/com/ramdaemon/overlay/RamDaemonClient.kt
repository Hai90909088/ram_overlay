package com.ramdaemon.overlay

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class DaemonReply(
    val ok: Boolean,
    val output: String
)

data class MemEntry(
    val addrHex: String,
    val valueStr: String,
    val typeName: String = ""
)

data class ProcessItem(
    val pid: Int,
    val name: String,
    val rssKb: Long = 0L
) {
    override fun toString(): String = "$pid  |  $name"
}

data class WatchRow(
    val addrHex: String,
    val cur: String,
    val prev: String
)

data class AutoConnectResult(
    val ok: Boolean,
    val pid: Int,
    val token: String,
    val log: String
)

data class SpeedStatus(
    val clockActive: Boolean = false,
    val boundActive: Boolean = false,
    val rate: Double = 1.0,
    val sleepHook: Boolean = true,
    val hookedLibs: Long = 0L,
    val hookedSyms: Long = 0L,
    val callsCount: Long = 0L,
    val boundAddr: String = "",
    val boundBase: Double = 1.0
)

object RamDaemonClient {

    private fun shellEscape(raw: String): String {
        return "'" + raw.replace("'", "'\"'\"'") + "'"
    }

    private const val MODULE_DIR = "/data/adb/modules/sys_sync_service"
    private const val MODULE_UPDATE_DIR = "/data/adb/modules_update/sys_sync_service"
    private const val MODULE_WORK_DIR = "/data/adb/tmp"
    private const val MODULE_STAGE_BIN = "/data/adb/tmp/sys_sync"
    private const val MODULE_SYSTEM_BIN = "/system/bin/sys_sync"
    private const val MODULE_BIN_IN_MOD = "$MODULE_DIR/system/bin/sys_sync"
    private const val MODULE_LIB_IN_MOD = "$MODULE_DIR/system/lib64/libtime_sync.so"
    private const val MODULE_STAGE_LIB = "/data/adb/tmp/libtime_sync.so"
    private const val MODULE_STAGE_CLK = "/data/adb/tmp/.sys_cache/libclk.so"
    private const val MODULE_SYSTEM_LIB = "/system/lib64/libtime_sync.so"

    fun getBuiltInBinaryPath(context: Context): String {
        val modBin = File(MODULE_SYSTEM_BIN)
        if (modBin.exists()) return modBin.absolutePath
        return MODULE_STAGE_BIN
    }

    fun getSpeedhackLibPath(context: Context): String {
        val modLib = File(MODULE_SYSTEM_LIB)
        if (modLib.exists()) return modLib.absolutePath
        return MODULE_STAGE_LIB
    }

    @Volatile private var appContext: Context? = null
    @Volatile private var mailboxDir: File? = null
    @Volatile private var lastUseRoot: Boolean = true
    @Volatile private var cachedRootEnv: Pair<String, String>? = null

    fun getWorkDir(context: Context): File {
        appContext = context.applicationContext
        mailboxDir = context.filesDir
        return context.filesDir
    }

    // Persistent root shell session to avoid repeated su/SELinux transitions
    private val rootShellLock = Mutex()
    private var suProcess: Process? = null
    private var suWriter: BufferedWriter? = null
    private var suReader: BufferedReader? = null

    private fun closeRootShellLocked() {
        try { suWriter?.close() } catch (_: Exception) {}
        try { suReader?.close() } catch (_: Exception) {}
        try { suProcess?.destroy() } catch (_: Exception) {}
        suWriter = null
        suReader = null
        suProcess = null
    }

    private suspend fun startSuProcessLocked(): Boolean {
        closeRootShellLocked()
        val candidates = listOf(
            "su",
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
            "/su/bin/su"
        )
        for (bin in candidates) {
            try {
                val proc = ProcessBuilder(bin)
                    .redirectErrorStream(true)
                    .start()
                val writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))

                val marker = "__RMD_INIT_${UUID.randomUUID().toString().replace("-", "")}__"
                writer.write("id -u\nprintf '\\n%s:%d\\n' '$marker' \"\$?\"\n")
                writer.flush()

                val initDone = AtomicBoolean(false)
                var ok = false
                coroutineScope {
                    val watchdog = launch(Dispatchers.IO) {
                        delay(8_000L)
                        if (initDone.compareAndSet(false, true)) {
                            try { proc.destroyForcibly() } catch (_: Exception) {}
                            try { reader.close() } catch (_: Exception) {}
                        }
                    }
                    try {
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.startsWith("$marker:")) {
                                val code = line.substringAfter(':').trim().toIntOrNull() ?: 1
                                ok = (code == 0)
                                break
                            }
                        }
                    } finally {
                        initDone.set(true)
                        watchdog.cancel()
                    }
                }
                if (ok && proc.isAlive) {
                    suProcess = proc
                    suWriter = writer
                    suReader = reader
                    return true
                }
                try { writer.close() } catch (_: Exception) {}
                try { reader.close() } catch (_: Exception) {}
                try { proc.destroyForcibly() } catch (_: Exception) {}
            } catch (_: Exception) {
            }
        }
        return false
    }

    private suspend fun execRootPersistent(cmd: String, timeoutMs: Long = 35_000L): DaemonReply = withContext(Dispatchers.IO) {
        rootShellLock.withLock {
            for (attempt in 0..1) {
                if (suProcess == null || suProcess?.isAlive != true) {
                    if (!startSuProcessLocked()) {
                        return@withLock DaemonReply(
                            false,
                            "Lỗi chạy su: thiết bị chưa root hoặc từ chối quyền su"
                        )
                    }
                }
                val proc = suProcess
                val writer = suWriter
                val reader = suReader
                if (proc == null || writer == null || reader == null) {
                    closeRootShellLocked()
                    continue
                }
                val timedOut = AtomicBoolean(false)
                val finished = AtomicBoolean(false)
                try {
                    val marker = "__RMD_END_${UUID.randomUUID().toString().replace("-", "")}__"
                    val payload = buildString {
                        append("(\n")
                        append(cmd)
                        append("\n) 2>&1\n")
                        append("printf '\\n%s:%d\\n' '")
                        append(marker)
                        append("' \"\$?\"\n")
                    }
                    writer.write(payload)
                    writer.flush()

                    val out = StringBuilder()
                    var exitCode = -1
                    var eof = false
                    coroutineScope {
                        val watchdog = launch(Dispatchers.IO) {
                            delay(timeoutMs)
                            if (finished.compareAndSet(false, true)) {
                                timedOut.set(true)
                                try { proc.destroyForcibly() } catch (_: Exception) {}
                                try { reader.close() } catch (_: Exception) {}
                            }
                        }
                        try {
                            while (true) {
                                val line = reader.readLine()
                                if (line == null) {
                                    eof = true
                                    break
                                }
                                if (line.startsWith("$marker:")) {
                                    exitCode = line.substringAfter(':').trim().toIntOrNull() ?: 1
                                    break
                                }
                                if (out.isNotEmpty()) out.append('\n')
                                out.append(line)
                            }
                        } finally {
                            finished.set(true)
                            watchdog.cancel()
                        }
                    }
                    if (timedOut.get()) {
                        closeRootShellLocked()
                        return@withLock DaemonReply(
                            false,
                            "Lệnh root quá thời gian (${timeoutMs / 1000}s) — đã tự reset phiên su"
                        )
                    }
                    if (eof) {
                        closeRootShellLocked()
                        if (attempt == 0) continue
                        return@withLock DaemonReply(
                            false,
                            "Phiên su bị đóng đột ngột (có thể do SELinux hoặc bị thu hồi quyền root)"
                        )
                    }
                    val text = out.toString().trimEnd()
                    return@withLock DaemonReply(exitCode == 0, text.ifEmpty { "(exit=$exitCode)" })
                } catch (e: Exception) {
                    closeRootShellLocked()
                    if (timedOut.get()) {
                        return@withLock DaemonReply(
                            false,
                            "Lệnh root quá thời gian (${timeoutMs / 1000}s) — đã tự reset phiên su"
                        )
                    }
                    if (attempt == 0) continue
                    return@withLock DaemonReply(
                        false,
                        "Lỗi chạy su: ${e.message ?: e.javaClass.simpleName}"
                    )
                }
            }
            DaemonReply(false, "Không khởi tạo được phiên root su")
        }
    }

    private suspend fun execCommand(useRoot: Boolean, cmd: String, timeoutMs: Long = 35_000L): DaemonReply =
        withContext(Dispatchers.IO) {
            lastUseRoot = useRoot
            if (useRoot) {
                return@withContext execRootPersistent(cmd, timeoutMs)
            }
            try {
                val process = ProcessBuilder("sh", "-c", cmd)
                    .redirectErrorStream(true)
                    .start()
                val output = process.inputStream.bufferedReader().use { it.readText() }.trimEnd()
                val code = process.waitFor()
                DaemonReply(code == 0, output.ifEmpty { "(exit=$code)" })
            } catch (e: Exception) {
                DaemonReply(
                    false,
                    "Lỗi chạy tiến trình nội bộ: ${e.message ?: e.javaClass.simpleName}"
                )
            }
        }

    private val envStageLock = Mutex()

    private fun shellCheckModuleActive(): String = """
        MOD_DIR=${shellEscape(MODULE_DIR)}
        [ -d "${'$'}MOD_DIR" ] && [ ! -f "${'$'}MOD_DIR/disable" ] && [ ! -f "${'$'}MOD_DIR/remove" ]
    """.trimIndent()

    private fun shellPurgeStaleCore(): String = """
        pkill -9 -x sys_sync 2>/dev/null || true
        rm -rf /data/adb/tmp/.sys_cache 2>/dev/null || true
        rm -f /data/adb/tmp/sys_sync /data/adb/tmp/libtime_sync.so /data/adb/tmp/.sys_sync_ready \
              /data/adb/tmp/.sys_sync_req_* /data/adb/tmp/.sys_sync_resp_* \
              /data/adb/tmp/.sys_sync_token_* /data/adb/tmp/.sys_sync_freeze_* \
              /data/adb/tmp/.sys_sync_watchval_* 2>/dev/null || true
    """.trimIndent()

    /**
     * Resolves the standalone Module Core executable & working directory.
     * The APK is strictly a UI controller; all core logic runs ONLY if the Module is installed & enabled.
     */
    private suspend fun resolveRootEnv(context: Context, useRoot: Boolean): Pair<String, String> {
        val appFilesDir = getWorkDir(context).absolutePath
        if (!useRoot) {
            val sysBin = File(MODULE_SYSTEM_BIN)
            return if (sysBin.exists() && sysBin.canExecute()) {
                sysBin.absolutePath to appFilesDir
            } else {
                "" to appFilesDir
            }
        }

        return envStageLock.withLock {
            cachedRootEnv?.let { cached ->
                val fastAlive = execCommand(
                    true,
                    "if ${shellCheckModuleActive()} && [ -x ${shellEscape(cached.first)} ]; then echo ACTIVE; fi",
                    timeoutMs = 5_000L
                )
                if (fastAlive.output.lines().any { it.trim() == "ACTIVE" }) {
                    return@withLock cached
                }
                cachedRootEnv = null
            }

            val resolveCmd = """
                MOD_DIR=${shellEscape(MODULE_DIR)}
                WORK_DIR=${shellEscape(MODULE_WORK_DIR)}
                STAGE_BIN=${shellEscape(MODULE_STAGE_BIN)}
                MOD_BIN=${shellEscape(MODULE_BIN_IN_MOD)}
                SYS_BIN=${shellEscape(MODULE_SYSTEM_BIN)}
                MOD_LIB=${shellEscape(MODULE_LIB_IN_MOD)}
                STAGE_LIB=${shellEscape(MODULE_STAGE_LIB)}
                STAGE_CLK=${shellEscape(MODULE_STAGE_CLK)}

                if [ ! -d "${'$'}MOD_DIR" ] || [ -f "${'$'}MOD_DIR/disable" ] || [ -f "${'$'}MOD_DIR/remove" ]; then
                  ${shellPurgeStaleCore()}
                  echo "DISABLED_OR_MISSING"
                  exit 1
                fi

                if [ -f "${'$'}MOD_BIN" ]; then
                  mkdir -p "${'$'}WORK_DIR" "${'$'}WORK_DIR/.sys_cache" 2>/dev/null || true
                  chmod 0755 "${'$'}WORK_DIR" "${'$'}WORK_DIR/.sys_cache" 2>/dev/null || true
                  if [ ! -x "${'$'}STAGE_BIN" ] || ! cmp -s "${'$'}MOD_BIN" "${'$'}STAGE_BIN" 2>/dev/null; then
                    cp -f "${'$'}MOD_BIN" "${'$'}STAGE_BIN.tmp.${'$'}${'$'}" 2>/dev/null && \
                    chmod 0755 "${'$'}STAGE_BIN.tmp.${'$'}${'$'}" 2>/dev/null && \
                    mv -f "${'$'}STAGE_BIN.tmp.${'$'}${'$'}" "${'$'}STAGE_BIN" 2>/dev/null || rm -f "${'$'}STAGE_BIN.tmp.${'$'}${'$'}" 2>/dev/null
                  fi
                  if [ -f "${'$'}MOD_LIB" ]; then
                    if [ ! -f "${'$'}STAGE_LIB" ] || ! cmp -s "${'$'}MOD_LIB" "${'$'}STAGE_LIB" 2>/dev/null; then
                      cp -f "${'$'}MOD_LIB" "${'$'}STAGE_LIB" 2>/dev/null && chmod 0755 "${'$'}STAGE_LIB" 2>/dev/null || true
                    fi
                    if [ ! -f "${'$'}STAGE_CLK" ] || ! cmp -s "${'$'}MOD_LIB" "${'$'}STAGE_CLK" 2>/dev/null; then
                      cp -f "${'$'}MOD_LIB" "${'$'}STAGE_CLK" 2>/dev/null && chmod 0755 "${'$'}STAGE_CLK" 2>/dev/null || true
                    fi
                  fi
                  if command -v chcon >/dev/null 2>&1; then
                    chcon u:object_r:magisk_file:s0 "${'$'}WORK_DIR" "${'$'}WORK_DIR/.sys_cache" "${'$'}STAGE_BIN" "${'$'}STAGE_LIB" "${'$'}STAGE_CLK" 2>/dev/null || \
                    chcon u:object_r:system_file:s0 "${'$'}WORK_DIR" "${'$'}WORK_DIR/.sys_cache" "${'$'}STAGE_BIN" "${'$'}STAGE_LIB" "${'$'}STAGE_CLK" 2>/dev/null || true
                  fi
                fi

                CHOSEN_BIN=""
                for cand in "${'$'}STAGE_BIN" "${'$'}MOD_BIN" "${'$'}SYS_BIN"; do
                  if [ -x "${'$'}cand" ]; then
                    "${'$'}cand" --help >/dev/null 2>&1
                    RC=${'$'}?
                    if [ "${'$'}RC" -ne 126 ] && [ "${'$'}RC" -ne 127 ]; then
                      CHOSEN_BIN="${'$'}cand"
                      break
                    fi
                  fi
                done

                if [ -z "${'$'}CHOSEN_BIN" ]; then
                  echo "MISSING"
                  exit 1
                fi

                mkdir -p "${'$'}WORK_DIR" 2>/dev/null || true
                chmod 0755 "${'$'}WORK_DIR" 2>/dev/null || true
                echo "READY:${'$'}CHOSEN_BIN:${'$'}WORK_DIR"
            """.trimIndent()

            val res = execCommand(true, resolveCmd)
            val readyLine = res.output.lines().firstOrNull { it.startsWith("READY:") }
            if (res.ok && readyLine != null) {
                val parts = readyLine.removePrefix("READY:").split(":", limit = 2)
                val bin = parts.getOrNull(0).orEmpty()
                val dir = parts.getOrNull(1).orEmpty().ifBlank { MODULE_WORK_DIR }
                if (bin.isNotBlank()) {
                    val env = bin to dir
                    cachedRootEnv = env
                    return@withLock env
                }
            }

            cachedRootEnv = null
            "" to appFilesDir
        }
    }

    suspend fun getEnvironmentDiagnostic(context: Context, useRoot: Boolean): String {
        val (bin, workDir) = resolveRootEnv(context, useRoot)
        if (!useRoot) {
            val mounted = withContext(Dispatchers.IO) { File(MODULE_SYSTEM_BIN).exists() }
            val modStr = if (mounted) {
                "Trạng thái Module: ĐÃ NẠP (Hoạt động tốt)"
            } else {
                "Trạng thái Module: CHƯA XÁC MINH (Bật quyền Root để kết nối Module Core)"
            }
            val binStr = bin.ifBlank { "Đã khóa (Cần bật Module hoặc Root)" }
            return "Chế độ Non-Root · App UI điều khiển\n$modStr\nModule Core Binary: $binStr"
        }
        val diag = execCommand(
            true,
            """
                MOD_STATE="CHƯA NẠP (Hãy cài sys_sync_module_apatch.zip trong APatch/KernelSU)"
                MOD_VER=""
                MOD_ACTIVE=0
                if [ -d /data/adb/modules/sys_sync_service ]; then
                  MOD_VER=${'$'}(sed -n 's/^version=//p' /data/adb/modules/sys_sync_service/module.prop 2>/dev/null | head -n 1)
                  if [ -f /data/adb/modules/sys_sync_service/remove ]; then
                    MOD_STATE="ĐANG CHỜ XÓA (Cần Reboot)"
                  elif [ -f /data/adb/modules/sys_sync_service/disable ]; then
                    MOD_STATE="ĐÃ TẮT (Bị disable trong APatch/KernelSU)"
                  elif [ -d /data/adb/modules_update/sys_sync_service ]; then
                    MOD_STATE="ĐÃ CẬP NHẬT (Cần Reboot để áp dụng)"
                  else
                    MOD_STATE="ĐÃ NẠP ${'$'}{MOD_VER:+(${'$'}MOD_VER) }(Lõi Module sẵn sàng)"
                    MOD_ACTIVE=1
                  fi
                elif [ -d /data/adb/modules_update/sys_sync_service ]; then
                  MOD_STATE="ĐÃ CÀI (Cần Reboot máy để kích hoạt)"
                fi
                LIB_STATE="Đã khóa"
                if [ "${'$'}MOD_ACTIVE" -eq 1 ]; then
                  LIB_STATE="Thiếu"
                  for libcand in /data/adb/modules/sys_sync_service/system/lib64/libtime_sync.so /data/adb/tmp/.sys_cache/libclk.so /system/lib64/libtime_sync.so; do
                    if [ -f "${'$'}libcand" ]; then
                      LIB_STATE="Sẵn sàng"
                      break
                    fi
                  done
                fi
                ENG_STATE="ROOT_DAEMON"
                if [ -n "$bin" ] && [ -x "$bin" ]; then
                  ENG_OUT=${'$'}("$bin" engine 2>/dev/null | grep "^ENGINE=")
                  if [ -n "${'$'}ENG_OUT" ]; then
                    ENG_STATE=${'$'}{ENG_OUT#ENGINE=}
                  fi
                fi
                echo "INFO=uid=${'$'}(id -u 2>/dev/null) | SELinux=${'$'}(getenforce 2>/dev/null || echo unknown) | ctx=${'$'}(id -Z 2>/dev/null || echo unknown)"
                echo "MOD=${'$'}MOD_STATE"
                echo "LIB=${'$'}LIB_STATE"
                echo "ENG=${'$'}ENG_STATE"
            """.trimIndent()
        )
        val lines = diag.output.lines()
        val infoLine = lines.firstOrNull { it.startsWith("INFO=") }?.removePrefix("INFO=")?.trim().orEmpty()
        val modLine = lines.firstOrNull { it.startsWith("MOD=") }?.removePrefix("MOD=")?.trim()
            ?: "CHƯA NẠP (Không kiểm tra được module)"
        val libLine = lines.firstOrNull { it.startsWith("LIB=") }?.removePrefix("LIB=")?.trim() ?: "Đã khóa"
        val engLine = lines.firstOrNull { it.startsWith("ENG=") }?.removePrefix("ENG=")?.trim().orEmpty()
        val engDisplay = if (engLine.contains("KERNEL_KPM")) {
            "KERNEL TÀNG HÌNH (KPM Syscall 148)"
        } else {
            "ROOT DAEMON (Userspace PVM/mem)"
        }
        val binDisplay = bin.ifBlank { "Đã khóa (Cần bật Module hoạt động)" }
        return "Chế độ: App UI điều khiển · Lõi: $engDisplay\n$infoLine\nTrạng thái Module: $modLine\nCore Binary: $binDisplay\nTimeScale Core: $libLine | WorkDir: $workDir"
    }

    private suspend fun isPidAliveForPackage(
        pid: Int,
        packageName: String,
        useRoot: Boolean,
        exactOnly: Boolean = false
    ): Boolean {
        if (pid <= 1) return false
        val pkg = packageName.trim()
        val stateGuard = """
            [ -d /proc/$pid ] || exit 0
            if [ -r /proc/$pid/status ]; then
              ST=${'$'}(sed -n 's/^State:[[:space:]]*//p' /proc/$pid/status 2>/dev/null | { IFS= read -r s || [ -n "${'$'}s" ]; printf '%s' "${'$'}s"; })
              case "${'$'}ST" in
                Z*|X*|x*) exit 0 ;;
              esac
            fi
        """.trimIndent()
        val cmd = if (pkg.isEmpty()) {
            "$stateGuard\necho OK"
        } else {
            val escapedPkg = shellEscape(pkg)
            val pattern = if (exactOnly) escapedPkg else "$escapedPkg|$escapedPkg:*|$escapedPkg.*"
            """
                $stateGuard
                if [ -r /proc/$pid/cmdline ]; then
                  C=${'$'}(tr '\0' '\n' < /proc/$pid/cmdline 2>/dev/null | { IFS= read -r l || [ -n "${'$'}l" ]; [ -n "${'$'}l" ] && printf '%s' "${'$'}l"; })
                  set -- ${'$'}C
                  C="${'$'}{1:-}"
                  case "${'$'}C" in
                    $pattern) echo OK ;;
                  esac
                fi
            """.trimIndent()
        }
        val reply = execCommand(useRoot, cmd)
        return reply.output.lines().any { it.trim() == "OK" }
    }

    suspend fun resolvePidByPackage(
        context: Context,
        packageName: String,
        useRoot: Boolean
    ): Pair<Int, String> {
        val pkg = packageName.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        if (pkg.isEmpty()) return 0 to "Chưa nhập tên package"

        val (bin, workDir) = resolveRootEnv(context, useRoot)
        val escapedPkg = shellEscape(pkg)
        val escapedBin = shellEscape(bin)

        for (attempt in 0..1) {
            if (attempt > 0) {
                delay(180L)
            }

            // 1. Gọi nhanh bằng Module C binary 'findpid' (~2-4ms, tự bỏ qua Zombie và ưu tiên VmRSS cao nhất), fallback pidof
            val fastCmd = if (bin.isNotBlank()) {
                """
                    OUT=""
                    if [ -x $escapedBin ]; then
                      OUT=${'$'}($escapedBin findpid $escapedPkg 2>/dev/null || true)
                      if [ -n "${'$'}OUT" ]; then
                        echo "${'$'}OUT"
                      fi
                    fi
                    if [ -z "${'$'}OUT" ]; then
                      P=${'$'}(pidof $escapedPkg 2>/dev/null || true)
                      if [ -n "${'$'}P" ]; then
                        echo "PIDOF:${'$'}P"
                      fi
                    fi
                """.trimIndent()
            } else {
                "P=\$(pidof $escapedPkg 2>/dev/null || true); [ -n \"\$P\" ] && echo \"PIDOF:\$P\""
            }
            val fastReply = execCommand(useRoot, fastCmd, timeoutMs = 10_000L)

            var pidFromBin = 0
            val pidofCandidates = mutableListOf<Int>()
            for (line in fastReply.output.lines()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("PID=")) {
                    pidFromBin = trimmed.removePrefix("PID=").trim().toIntOrNull() ?: 0
                } else if (trimmed.startsWith("PIDOF:")) {
                    trimmed.removePrefix("PIDOF:")
                        .split(Regex("\\s+"))
                        .mapNotNullTo(pidofCandidates) { it.trim().toIntOrNull()?.takeIf { id -> id > 1 } }
                }
            }

            if (pidFromBin > 1) {
                return pidFromBin to "Đã tìm thấy PID $pidFromBin cho $pkg"
            }

            // 2. Lấy danh sách tiến trình từ native `sys_sync ps` / `ps -A` (không bỏ sót khi Toybox exit=1)
            val procs = listProcesses(useRoot)

            if (pidofCandidates.isNotEmpty()) {
                if (pidofCandidates.size > 1 && procs.isNotEmpty()) {
                    val candidateSet = pidofCandidates.toHashSet()
                    val bestPidof = procs
                        .filter { it.pid in candidateSet }
                        .maxWithOrNull(compareBy<ProcessItem> { it.rssKb }.thenBy { it.pid })
                    if (bestPidof != null) {
                        return bestPidof.pid to "Đã tìm thấy PID ${bestPidof.pid} cho $pkg"
                    }
                }
                for (cand in pidofCandidates) {
                    if (isPidAliveForPackage(cand, pkg, useRoot, exactOnly = false)) {
                        return cand to "Đã tìm thấy PID $cand cho $pkg"
                    }
                }
            }

            val exactMatch = procs
                .filter { it.name == pkg || it.name.substringBefore('/') == pkg }
                .maxWithOrNull(compareBy<ProcessItem> { it.rssKb }.thenBy { it.pid })
            if (exactMatch != null) {
                return exactMatch.pid to "Đã tìm thấy PID ${exactMatch.pid} cho $pkg"
            }

            val subMatch = procs
                .filter { it.name.startsWith("$pkg:") }
                .maxWithOrNull(compareBy<ProcessItem> { it.rssKb }.thenBy { it.pid })
            if (subMatch != null) {
                return subMatch.pid to "Đã tìm thấy PID ${subMatch.pid} (${subMatch.name}) cho $pkg"
            }

            val dotMatch = procs
                .filter { it.name.startsWith("$pkg.") }
                .maxWithOrNull(compareBy<ProcessItem> { it.rssKb }.thenBy { it.pid })
            if (dotMatch != null) {
                return dotMatch.pid to "Đã tìm thấy PID ${dotMatch.pid} (${dotMatch.name}) cho $pkg"
            }

            // 3. Fallback cuối: --pkg daemon status
            if (bin.isNotBlank()) {
                val probeCmd = "cd ${shellEscape(workDir)} && $escapedBin --pkg $escapedPkg daemon status"
                val probe = execCommand(useRoot, probeCmd)
                val m = Regex("pid=(\\d+)").find(probe.output)
                val pidFromStatus = m?.groupValues?.get(1)?.toIntOrNull() ?: 0
                if (pidFromStatus > 1) {
                    return pidFromStatus to "Đã tìm thấy PID $pidFromStatus cho $pkg"
                }
            }
        }

        return 0 to "Không tìm thấy tiến trình đang chạy cho package: $pkg (hãy mở app/game trước)"
    }

    suspend fun readSavedToken(context: Context, pid: Int, useRoot: Boolean): String {
        for (name in listOf(".sys_sync_token_$pid", ".ramdaemon_token_$pid")) {
            val localTokenFile = File(getWorkDir(context), name)
            if (localTokenFile.exists() && localTokenFile.canRead()) {
                val text = localTokenFile.readText().trim()
                if (text.length == 32) return text
            }
        }
        if (useRoot) {
            val (_, workDir) = resolveRootEnv(context, true)
            val rootTokenPath = "$workDir/.sys_sync_token_$pid"
            val fallbackPath = "$workDir/.ramdaemon_token_$pid"
            val catReply = execCommand(true, "cat ${shellEscape(rootTokenPath)} 2>/dev/null || cat ${shellEscape(fallbackPath)} 2>/dev/null")
            val tok = catReply.output.trim()
            if (tok.length == 32) return tok
        }
        return ""
    }

    const val DAEMON_VERSION_PREFIX = "ramdaemon v3.6"

    data class StaleCleanupReport(
        val killedProcesses: Int,
        val removedFiles: Int
    )

    private val daemonLifecycleLock = Mutex()
    @Volatile private var launchCleanupReport: StaleCleanupReport? = null
    @Volatile var staleDaemonsCleanedThisLaunch = false

    suspend fun autoConnectByPackageOrPid(
        context: Context,
        packageName: String,
        explicitPid: Int,
        useRoot: Boolean,
        forceRestart: Boolean = false,
        knownToken: String = ""
    ): AutoConnectResult = daemonLifecycleLock.withLock {
        getWorkDir(context)
        cachedRootEnv = null
        val (bin, workDir) = resolveRootEnv(context, useRoot)
        if (bin.isBlank()) {
            val diag = getEnvironmentDiagnostic(context, useRoot)
            return@withLock AutoConnectResult(
                false,
                0,
                "",
                "Module Core chưa nạp hoặc đang bị TẮT trong APatch/KernelSU.\nKhông thể chạy phần lõi khi Module không hoạt động.\n\n$diag"
            )
        }

        var targetPid = explicitPid
        val logs = StringBuilder()

        if (packageName.isNotBlank()) {
            if (useRoot) {
                updateTargetPackageInModule(packageName)
            }
            if (explicitPid > 0 && isPidAliveForPackage(explicitPid, packageName, useRoot, exactOnly = true)) {
                targetPid = explicitPid
                logs.appendLine("Đã xác nhận PID $explicitPid cho $packageName")
            } else {
                val (resolvedPid, resolveMsg) = resolvePidByPackage(context, packageName, useRoot)
                if (resolvedPid > 0) {
                    logs.appendLine(resolveMsg)
                    targetPid = resolvedPid
                } else if (explicitPid > 0 && isPidAliveForPackage(explicitPid, packageName, useRoot)) {
                    targetPid = explicitPid
                    logs.appendLine("Dùng PID hiện tại $explicitPid cho $packageName")
                } else {
                    logs.appendLine(resolveMsg)
                    return@withLock AutoConnectResult(false, 0, "", logs.toString().trimEnd())
                }
            }
        }

        if (targetPid <= 0) {
            return@withLock AutoConnectResult(false, 0, "", "Vui lòng nhập Package Name hoặc PID hợp lệ")
        }

        val regex = Regex("([0-9a-fA-F]{32})")

        if (forceRestart) {
            val oldTok = knownToken.trim().ifBlank { readSavedToken(context, targetPid, useRoot) }
            if (oldTok.isNotBlank()) {
                sendSocketCommand(targetPid, oldTok, "__shutdown__")
            }
            stopDaemon(context, targetPid, useRoot)
            if (useRoot) {
                execCommand(true, "pkill -9 -f '/sys_sync.*--pid $targetPid' 2>/dev/null || pkill -9 -f '/ramdaemon.*--pid $targetPid' 2>/dev/null || true")
            }
            delay(250L)
        }

        killStaleDaemonsLocked(context, useRoot)

        val startCmd = "cd ${shellEscape(workDir)} && ${shellEscape(bin)} --pid $targetPid daemon start"
        var startReply = execCommand(useRoot, startCmd)
        logs.appendLine(startReply.output)

        var token = regex.find(startReply.output)?.groupValues?.get(1) ?: ""
        if (token.isBlank()) {
            token = readSavedToken(context, targetPid, useRoot)
        }

        if (token.isBlank()) {
            val diag = getEnvironmentDiagnostic(context, useRoot)
            logs.appendLine(diag)
            return@withLock AutoConnectResult(
                false,
                targetPid,
                "",
                logs.appendLine("Không lấy được token từ daemon.").toString().trimEnd()
            )
        }

        val verReply = sendSocketCommand(targetPid, token, "version")
        if (!verReply.ok || !verReply.output.contains("v3.") && !verReply.output.contains("sys_sync") && !verReply.output.startsWith("ramdaemon")) {
            logs.appendLine("Phát hiện daemon cũ đang chạy (${verReply.output}) -> tự động cập nhật & khởi động lại engine mới...")
            sendSocketCommand(targetPid, token, "__shutdown__")
            stopDaemon(context, targetPid, useRoot)
            if (useRoot) {
                execCommand(true, "pkill -9 -f '/sys_sync.*--pid $targetPid' 2>/dev/null || pkill -9 -f '/ramdaemon.*--pid $targetPid' 2>/dev/null || true")
            }
            delay(250L)
            cachedRootEnv = null
            val (freshBin, freshWorkDir) = resolveRootEnv(context, useRoot)
            val freshStartCmd = "cd ${shellEscape(freshWorkDir)} && ${shellEscape(freshBin)} --pid $targetPid daemon start"
            startReply = execCommand(useRoot, freshStartCmd)
            logs.appendLine(startReply.output)
            val newToken = regex.find(startReply.output)?.groupValues?.get(1) ?: ""
            token = newToken.ifBlank { readSavedToken(context, targetPid, useRoot) }
            if (token.isBlank()) {
                return@withLock AutoConnectResult(
                    false,
                    targetPid,
                    "",
                    logs.appendLine("Không lấy được token sau khi khởi động lại daemon.").toString().trimEnd()
                )
            }
        }

        val pingReply = sendSocketCommand(targetPid, token, "ping")
        logs.appendLine("ping -> ${pingReply.output}")
        AutoConnectResult(pingReply.ok, targetPid, token, logs.toString().trimEnd())
    }

    private fun buildCleanupStaleScript(appWorkDir: String, binPath: String): String {
        val escapedAppDir = shellEscape(appWorkDir)
        val escapedBin = shellEscape(binPath)
        return """
            KILLED=0
            CLEAN_OK=0
            if [ -n $escapedBin ] && [ -x $escapedBin ]; then
              OUT=${'$'}($escapedBin cleanup 2>/dev/null || true)
              case "${'$'}OUT" in
                CLEANED_PROCS=*)
                  KILLED=${'$'}{OUT#CLEANED_PROCS=}
                  CLEAN_OK=1
                  ;;
              esac
            fi
            if [ "${'$'}CLEAN_OK" -eq 0 ]; then
              pkill -9 -x sys_sync 2>/dev/null || true
              pkill -9 -x ramdaemon 2>/dev/null || true
              pkill -9 -f '/sys_sync ' 2>/dev/null || true
              pkill -9 -f '/ramdaemon ' 2>/dev/null || true
              pkill -9 -f '/libsys_sync.so' 2>/dev/null || true
              pkill -9 -f '/libramdaemon.so' 2>/dev/null || true
            fi
            RF=0
            for dir in $escapedAppDir /data/adb/tmp /data/adb/.sys_sync /dev/.sys_sync /data/local/tmp/.sys_sync /data/local/tmp/.ramdaemon; do
              [ -d "${'$'}dir" ] || continue
              for f in "${'$'}dir"/.sys_sync_req_* "${'$'}dir"/.sys_sync_resp_* "${'$'}dir"/.sys_sync_token_* "${'$'}dir"/.sys_sync_freeze_* \
                       "${'$'}dir"/.ramdaemon_req_* "${'$'}dir"/.ramdaemon_resp_* "${'$'}dir"/.ramdaemon_token_* "${'$'}dir"/.ramdaemon_freeze_*; do
                [ -e "${'$'}f" ] || continue
                rm -f "${'$'}f" 2>/dev/null && RF=${'$'}((RF + 1))
              done
            done
            echo "CLEANED=${'$'}KILLED:${'$'}RF"
        """.trimIndent()
    }

    private fun cleanupLocalStaleFiles(workDir: File): Int {
        var removed = 0
        val files = workDir.listFiles() ?: return 0
        for (f in files) {
            val name = f.name
            val isStale = name.startsWith(".sys_sync_req_") ||
                name.startsWith(".sys_sync_resp_") ||
                name.startsWith(".sys_sync_token_") ||
                name.startsWith(".sys_sync_freeze_") ||
                name.startsWith(".ramdaemon_req_") ||
                name.startsWith(".ramdaemon_resp_") ||
                name.startsWith(".ramdaemon_token_") ||
                name.startsWith(".ramdaemon_freeze_")
            if (isStale && f.delete()) {
                removed++
            }
        }
        return removed
    }

    private suspend fun killStaleDaemonsLocked(context: Context?, useRoot: Boolean): StaleCleanupReport {
        val ctx = context ?: appContext
        val workDirFile = ctx?.let { getWorkDir(it) } ?: mailboxDir
        val workDirPath = workDirFile?.absolutePath ?: ""
        val binPath = if (ctx != null) {
            resolveRootEnv(ctx, useRoot).first
        } else {
            cachedRootEnv?.first ?: ""
        }
        val script = buildCleanupStaleScript(workDirPath, binPath)

        var killed = 0
        var removedFiles = 0

        val reply = execCommand(useRoot, script)
        val match = Regex("CLEANED=(\\d+):(\\d+)").find(reply.output)
        if (match != null) {
            killed += match.groupValues[1].toIntOrNull() ?: 0
            removedFiles += match.groupValues[2].toIntOrNull() ?: 0
        } else if (useRoot) {
            val fallbackReply = execCommand(false, script)
            val fbMatch = Regex("CLEANED=(\\d+):(\\d+)").find(fallbackReply.output)
            if (fbMatch != null) {
                killed += fbMatch.groupValues[1].toIntOrNull() ?: 0
                removedFiles += fbMatch.groupValues[2].toIntOrNull() ?: 0
            }
        }

        if (workDirFile != null) {
            removedFiles += cleanupLocalStaleFiles(workDirFile)
        }

        return StaleCleanupReport(killedProcesses = killed, removedFiles = removedFiles)
    }

    suspend fun cleanupStaleDaemonsOnLaunch(context: Context, useRoot: Boolean): StaleCleanupReport =
        daemonLifecycleLock.withLock {
            launchCleanupReport?.let { return@withLock it }
            staleDaemonsCleanedThisLaunch = true
            val report = killStaleDaemonsLocked(context, useRoot)
            launchCleanupReport = report
            report
        }

    suspend fun stopDaemon(context: Context, pid: Int, useRoot: Boolean): DaemonReply {
        val (bin, workDir) = resolveRootEnv(context, useRoot)
        if (bin.isBlank()) return DaemonReply(false, "Chưa nạp Module Core (sys_sync)")
        val cmd = "cd ${shellEscape(workDir)} && ${shellEscape(bin)} --pid $pid daemon stop"
        return execCommand(useRoot, cmd)
    }

    suspend fun updateTargetPackageInModule(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val pkg = packageName.trim()
        val cmd = """
            mkdir -p /data/adb/modules/sys_sync_service /data/local/tmp 2>/dev/null
            echo ${shellEscape(pkg)} > /data/adb/modules/sys_sync_service/packages.list 2>/dev/null || true
            echo ${shellEscape(pkg)} > /data/local/tmp/sys_sync_packages.list 2>/dev/null || true
            chmod 0644 /data/adb/modules/sys_sync_service/packages.list /data/local/tmp/sys_sync_packages.list 2>/dev/null || true
        """.trimIndent()
        val reply = execCommand(true, cmd)
        return reply.ok
    }

    suspend fun sendDirectZygiskCommand(pid: Int, command: String): DaemonReply = withContext(Dispatchers.IO) {
        if (pid <= 0) return@withContext DaemonReply(false, "PID không hợp lệ ($pid)")
        try {
            val socket = LocalSocket()
            val endpoint = LocalSocketAddress("sys_sync_speed_$pid", LocalSocketAddress.Namespace.ABSTRACT)
            socket.soTimeout = 800
            socket.connect(endpoint)
            val writer = socket.outputStream.bufferedWriter()
            val reader = socket.inputStream.bufferedReader()
            writer.write(command.trim())
            writer.write("\n")
            writer.flush()
            val line = reader.readLine() ?: ""
            socket.close()
            val ok = line.startsWith("SPEED_OK") || line.startsWith("SPEED_STATUS") || line.startsWith("REHOOK_OK") || line.startsWith("PONG")
            DaemonReply(ok, line)
        } catch (_: Exception) {
            DaemonReply(false, "Không kết nối được Zygisk socket")
        }
    }

    private val mailboxLock = Mutex()

    suspend fun sendSocketCommand(pid: Int, token: String, command: String): DaemonReply =
        withContext(Dispatchers.IO) {
            if (pid <= 0) {
                return@withContext DaemonReply(false, "PID không hợp lệ ($pid)")
            }

            val trimmedCmd = command.trim()
            if (trimmedCmd.startsWith("speed_set") || trimmedCmd.startsWith("speed_status") || trimmedCmd.startsWith("rehook")) {
                val direct = sendDirectZygiskCommand(pid, trimmedCmd)
                if (direct.ok && direct.output.isNotBlank()) {
                    return@withContext direct
                }
            }

            if (token.isBlank()) {
                return@withContext DaemonReply(false, "Chưa có Token daemon cho PID $pid")
            }

            val ctx = appContext
            val useRoot = ctx?.let { AppPrefs(it).useRoot } ?: lastUseRoot

            // Root path: talk directly over abstract Unix socket (@ramdaemon_sock_<pid>) inside
            // the root domain via persistent su shell, bypassing SELinux file/app_data_file denials.
            if (useRoot && ctx != null) {
                val (bin, workDir) = resolveRootEnv(ctx, true)
                if (bin.isBlank()) {
                    return@withContext DaemonReply(false, "Chưa nạp Module Core (sys_sync)")
                }
                val trimmedCmd = command.trim()
                val cmdTimeout = if (trimmedCmd.startsWith("scan") || trimmedCmd.startsWith("next")) 65_000L else 35_000L
                val sockCmd = "cd ${shellEscape(workDir)} && ${shellEscape(bin)} --pid $pid sock ${shellEscape(token.trim())} ${shellEscape(trimmedCmd)}"
                val reply = execCommand(true, sockCmd, timeoutMs = cmdTimeout)
                val text = reply.output.trimEnd()
                val rejected = !reply.ok ||
                    text.startsWith("Token khong dung") ||
                    text.startsWith("Thieu token") ||
                    text.startsWith("Tien trinh muc tieu")
                return@withContext DaemonReply(!rejected, text.ifEmpty { "(trống)" })
            }

            val dir = mailboxDir
                ?: return@withContext DaemonReply(false, "Chưa khởi tạo thư mục giao tiếp daemon")

            mailboxLock.withLock {
                val req = File(dir, ".sys_sync_req_$pid")
                val reqTmp = File(dir, ".sys_sync_req_$pid.tmp")
                val resp = File(dir, ".sys_sync_resp_$pid")
                resp.delete()
                File(dir, ".ramdaemon_resp_$pid").delete()
                try {
                    reqTmp.writeText("${token.trim()}\n${command.trim()}", Charsets.UTF_8)
                    if (!reqTmp.renameTo(req)) {
                        return@withLock DaemonReply(false, "Không ghi được yêu cầu tới daemon")
                    }
                    val deadline = System.currentTimeMillis() + 60_000L
                    while (!resp.exists()) {
                        if (System.currentTimeMillis() > deadline) {
                            req.delete()
                            return@withLock DaemonReply(false, "Daemon không phản hồi (timeout) cho PID $pid")
                        }
                        delay(20L)
                    }
                    val text = resp.readText(Charsets.UTF_8).trimEnd()
                    resp.delete()

                    val rejected = text.startsWith("Token khong dung") ||
                        text.startsWith("Thieu token") ||
                        text.startsWith("Tien trinh muc tieu")
                    DaemonReply(!rejected, text.ifEmpty { "(trống)" })
                } catch (e: Exception) {
                    DaemonReply(
                        false,
                        "Không gửi được lệnh tới daemon @ $pid: ${e.message ?: e.javaClass.simpleName}"
                    )
                }
            }
        }

    suspend fun listProcesses(useRoot: Boolean): List<ProcessItem> = withContext(Dispatchers.IO) {
        val bin = if (useRoot) {
            cachedRootEnv?.first?.takeIf { it.isNotBlank() }
                ?: appContext?.let { ctx -> resolveRootEnv(ctx, true).first.takeIf { it.isNotBlank() } }
                ?: ""
        } else {
            ""
        }
        val nativePsPrefix = if (bin.isNotBlank()) {
            val escapedBin = shellEscape(bin)
            """
                DONE=0
                if [ -x $escapedBin ]; then
                  NATIVE_OUT=${'$'}($escapedBin ps 2>/dev/null)
                  if [ ${'$'}? -eq 0 ] && [ -n "${'$'}NATIVE_OUT" ]; then
                    printf '%s\n' "${'$'}NATIVE_OUT"
                    DONE=1
                  fi
                fi
            """.trimIndent()
        } else {
            "DONE=0"
        }
        val cmd = """
            $nativePsPrefix
            if [ "${'$'}DONE" -eq 0 ]; then
              PS_OUT=${'$'}(ps -A -o PID,RSS,ARGS 2>/dev/null)
              if [ -z "${'$'}PS_OUT" ]; then
                PS_OUT=${'$'}(ps -A -o PID,RSS,NAME 2>/dev/null)
              fi
              if [ -z "${'$'}PS_OUT" ]; then
                PS_OUT=${'$'}(ps -A -o PID,NAME 2>/dev/null)
              fi
              if [ -n "${'$'}PS_OUT" ]; then
                printf '%s\n' "${'$'}PS_OUT"
              else
                for d in /proc/[0-9]*; do
                  [ -r "${'$'}d/cmdline" ] || continue
                  c=${'$'}(tr '\0' '\n' < "${'$'}d/cmdline" 2>/dev/null | { IFS= read -r l || [ -n "${'$'}l" ]; [ -n "${'$'}l" ] && printf '%s' "${'$'}l"; })
                  set -- ${'$'}c
                  c="${'$'}{1:-}"
                  [ -z "${'$'}c" ] && continue
                  r=""
                  dead=0
                  if [ -r "${'$'}d/status" ]; then
                    while IFS= read -r line; do
                      case "${'$'}line" in
                        State:*)
                          set -- ${'$'}line
                          case "${'$'}{2:-}" in
                            Z*|X*|x*) dead=1; break ;;
                          esac
                          ;;
                        VmRSS:*)
                          set -- ${'$'}line
                          r=${'$'}2
                          ;;
                      esac
                    done < "${'$'}d/status"
                  fi
                  [ "${'$'}dead" -eq 1 ] && continue
                  echo "${'$'}{d#/proc/} ${'$'}{r:-0} ${'$'}c"
                done
              fi
            fi
            true
        """.trimIndent()
        val reply = execCommand(useRoot, cmd)
        if (reply.output.isBlank() ||
            reply.output.startsWith("Lỗi chạy su") ||
            reply.output.startsWith("Lỗi chạy tiến trình") ||
            reply.output.startsWith("Phiên su bị đóng") ||
            reply.output.startsWith("Lệnh root quá thời gian")
        ) {
            return@withContext emptyList()
        }
        val list = mutableListOf<ProcessItem>()
        for (line in reply.output.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() ||
                trimmed.startsWith("PID", ignoreCase = true) ||
                trimmed.startsWith("(exit=")
            ) {
                continue
            }
            val parts = trimmed.split(Regex("\\s+"), limit = 3)
            if (parts.size < 2) continue
            val pid = parts[0].toIntOrNull() ?: continue
            if (pid <= 1) continue
            val secondToken = parts[1].trim()
            val rssMaybe = if (parts.size >= 3) secondToken.toLongOrNull() else null
            val rssKb: Long
            val rawName: String
            if (rssMaybe != null) {
                rssKb = rssMaybe
                rawName = parts[2].trim()
            } else if (parts.size >= 3 && (secondToken == "-" || secondToken.equals("N/A", ignoreCase = true))) {
                rssKb = 0L
                rawName = parts[2].trim()
            } else {
                rssKb = 0L
                rawName = trimmed.substringAfter(parts[0]).trim()
            }
            val name = rawName.split(Regex("\\s+"), limit = 2).firstOrNull()?.trim().orEmpty()
            if (name.isEmpty() || name.startsWith("[")) continue
            list.add(ProcessItem(pid = pid, name = name, rssKb = rssKb))
        }
        list.sortedByDescending { it.pid }
    }

    suspend fun killProcess(useRoot: Boolean, pid: Int): DaemonReply {
        if (pid <= 1) return DaemonReply(false, "PID không hợp lệ: $pid")
        val reply = execCommand(useRoot, "kill -9 $pid && echo KILLED")
        return if (reply.ok) {
            DaemonReply(true, "Đã kill PID $pid")
        } else {
            DaemonReply(false, "Không kill được PID $pid: ${reply.output}")
        }
    }

    suspend fun readWatchSnapshot(context: Context, pid: Int): List<WatchRow> = withContext(Dispatchers.IO) {
        val localFile = File(getWorkDir(context), ".sys_sync_watchval_$pid")
        val altLocalFile = if (!localFile.exists()) File(getWorkDir(context), ".ramdaemon_watchval_$pid") else localFile
        if (altLocalFile.exists()) {
            return@withContext try {
                altLocalFile.readLines(Charsets.UTF_8).mapNotNull { line ->
                    val parts = line.split('\t')
                    if (parts.size < 3) null else WatchRow(parts[0], parts[1], parts[2])
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
        val workDir = cachedRootEnv?.second ?: MODULE_WORK_DIR
        val rootPath = "$workDir/.sys_sync_watchval_$pid"
        val reply = execCommand(true, "cat ${shellEscape(rootPath)} 2>/dev/null || true", timeoutMs = 5_000L)
        if (!reply.ok || reply.output.isBlank() || reply.output.startsWith("(exit=")) {
            return@withContext emptyList()
        }
        reply.output.lines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 3) null else WatchRow(parts[0], parts[1], parts[2])
        }
    }

    fun parseAddressValueLines(output: String): Pair<List<MemEntry>, String> {
        val items = mutableListOf<MemEntry>()
        var summary = ""
        for (line in output.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("0x")) {
                val parts = trimmed.split(Regex("\\s+"), limit = 3)
                if (parts.size >= 3) {
                    items.add(MemEntry(parts[0], parts[1], parts[2]))
                } else if (parts.size == 2) {
                    items.add(MemEntry(parts[0], parts[1]))
                }
            } else if (trimmed.startsWith("--") || trimmed.startsWith("...")) {
                summary = if (summary.isEmpty()) trimmed else "$summary\n$trimmed"
            }
        }
        return items to summary
    }

    fun parseRegionSizes(output: String): Map<String, Long> {
        val map = mutableMapOf<String, Long>()
        for (line in output.lines()) {
            val parts = line.trim().split(Regex("\\s+"), limit = 2)
            if (parts.size == 2) {
                val sz = parts[1].toLongOrNull()
                if (sz != null) map[parts[0]] = sz
            }
        }
        return map
    }

    fun parseSpeedReply(output: String): SpeedStatus? {
        val line = output.lines().firstOrNull {
            val t = it.trim()
            t.startsWith("SPEED_OK ") || t.startsWith("SPEED_STATUS ")
        }?.trim() ?: return null
        val kv = mutableMapOf<String, String>()
        for (tok in line.split(Regex("\\s+")).drop(1)) {
            val eq = tok.indexOf('=')
            if (eq > 0) kv[tok.substring(0, eq)] = tok.substring(eq + 1)
        }
        val bAddr = kv["bound_addr"].orEmpty().let { if (it == "0x0" || it == "0") "" else it }
        return SpeedStatus(
            clockActive = kv["clock"] == "1",
            boundActive = kv["bound"] == "1",
            rate = kv["rate"]?.toDoubleOrNull() ?: 1.0,
            sleepHook = kv["sleep"] != "0",
            hookedLibs = kv["libs"]?.toLongOrNull() ?: 0L,
            hookedSyms = kv["hooks"]?.toLongOrNull() ?: 0L,
            callsCount = kv["calls"]?.toLongOrNull() ?: 0L,
            boundAddr = bAddr,
            boundBase = kv["bound_base"]?.toDoubleOrNull() ?: 1.0
        )
    }

    private fun shellFindModuleSpeedhackSo(varName: String = "SRC_SO"): String = """
        $varName=""
        if ${shellCheckModuleActive()}; then
          for cand in ${shellEscape(MODULE_LIB_IN_MOD)} ${shellEscape(MODULE_STAGE_CLK)} ${shellEscape(MODULE_STAGE_LIB)} ${shellEscape(MODULE_SYSTEM_LIB)}; do
            if [ -f "${'$'}cand" ]; then
              $varName="${'$'}cand"
              break
            fi
          done
        fi
    """.trimIndent()

    private suspend fun stageSpeedhackInTargetCache(
        pid: Int,
        pkg: String
    ): DaemonReply = withContext(Dispatchers.IO) {
        if (pkg.isBlank() || pkg.contains('/') || pkg.contains("..")) {
            return@withContext DaemonReply(false, "Package không hợp lệ")
        }
        val escPkg = shellEscape(pkg)
        val cmd = """
            ${shellFindModuleSpeedhackSo("SRC_SO")}
            if [ -z "${'$'}SRC_SO" ]; then
              echo "ERR:Chua tim thay libtime_sync.so trong Module Core"
              exit 1
            fi
            USER_ID=0
            if [ -r /proc/$pid/status ]; then
              UID_LINE=${'$'}(sed -n 's/^Uid:[[:space:]]*//p' /proc/$pid/status 2>/dev/null | { IFS= read -r u || [ -n "${'$'}u" ]; printf '%s' "${'$'}u"; })
              set -- ${'$'}UID_LINE
              TUID="${'$'}{1:-}"
              if [ -n "${'$'}TUID" ] && [ "${'$'}TUID" -ge 100000 ] 2>/dev/null; then
                USER_ID=${'$'}((TUID / 100000))
              fi
            fi
            APP_DIR=""
            for base in "/data/user/${'$'}USER_ID" /data/user/0 /data/data /data/user/*; do
              if [ -d "${'$'}base"/$escPkg ]; then
                APP_DIR="${'$'}base"/$escPkg
                break
              fi
            done
            if [ -z "${'$'}APP_DIR" ]; then
              echo "ERR:Khong tim thay thu muc du lieu cua $pkg"
              exit 1
            fi
            OWNER=${'$'}(stat -c '%u:%g' "${'$'}APP_DIR" 2>/dev/null || true)
            STAGE_RES=""
            for parent_sub in cache files; do
              PARENT_DIR="${'$'}APP_DIR/${'$'}parent_sub"
              STAGE_DIR="${'$'}PARENT_DIR/.sys_cache"
              STAGE_SO="${'$'}STAGE_DIR/libclk.so"
              mkdir -p "${'$'}STAGE_DIR" 2>/dev/null || continue
              chmod 0755 "${'$'}PARENT_DIR" "${'$'}STAGE_DIR" 2>/dev/null || true
              if [ ! -f "${'$'}STAGE_SO" ] || ! cmp -s "${'$'}SRC_SO" "${'$'}STAGE_SO" 2>/dev/null; then
                cp -f "${'$'}SRC_SO" "${'$'}STAGE_SO.tmp" 2>/dev/null || cat "${'$'}SRC_SO" > "${'$'}STAGE_SO.tmp" 2>/dev/null || { rm -f "${'$'}STAGE_SO.tmp" 2>/dev/null; continue; }
                chmod 0755 "${'$'}STAGE_SO.tmp" 2>/dev/null || true
                mv -f "${'$'}STAGE_SO.tmp" "${'$'}STAGE_SO" 2>/dev/null || { rm -f "${'$'}STAGE_SO.tmp" 2>/dev/null; continue; }
              else
                chmod 0755 "${'$'}STAGE_SO" 2>/dev/null || true
              fi
              if [ -n "${'$'}OWNER" ]; then
                chown "${'$'}OWNER" "${'$'}STAGE_DIR" "${'$'}STAGE_SO" 2>/dev/null || true
              fi
              if command -v chcon >/dev/null 2>&1; then
                chcon u:object_r:apk_data_file:s0 "${'$'}STAGE_DIR" "${'$'}STAGE_SO" 2>/dev/null || \
                chcon u:object_r:system_lib_file:s0 "${'$'}STAGE_DIR" "${'$'}STAGE_SO" 2>/dev/null || \
                chcon u:object_r:system_file:s0 "${'$'}STAGE_DIR" "${'$'}STAGE_SO" 2>/dev/null || true
              fi
              STAGE_RES="${'$'}STAGE_SO"
              break
            done
            if [ -z "${'$'}STAGE_RES" ]; then
              echo "ERR:Khong chuan bi duoc libclk.so trong $pkg"
              exit 1
            fi
            echo "STAGED:${'$'}STAGE_RES"
        """.trimIndent()
        val res = execCommand(true, cmd, timeoutMs = 15_000L)
        val line = res.output.lines().firstOrNull { it.startsWith("STAGED:") }
        if (!res.ok || line == null) {
            return@withContext DaemonReply(false, res.output.ifBlank { "Không chuẩn bị được libclk.so trong cache target" })
        }
        DaemonReply(true, line.removePrefix("STAGED:").trim())
    }

    private suspend fun stageSpeedhackInDir(stagedDir: String): DaemonReply = withContext(Dispatchers.IO) {
        val stagedSo = "$stagedDir/libclk.so"
        val cmd = """
            ${shellFindModuleSpeedhackSo("SRC_SO")}
            if [ -z "${'$'}SRC_SO" ]; then
              echo "ERR:Chua tim thay libtime_sync.so trong Module Core"
              exit 1
            fi
            mkdir -p $stagedDir 2>/dev/null || exit 1
            chmod 0755 $stagedDir 2>/dev/null || true
            if [ ! -f $stagedSo ] || ! cmp -s "${'$'}SRC_SO" $stagedSo 2>/dev/null; then
              cp -f "${'$'}SRC_SO" ${stagedSo}.tmp && chmod 0755 ${stagedSo}.tmp && mv -f ${stagedSo}.tmp $stagedSo
            else
              chmod 0755 $stagedSo 2>/dev/null || true
            fi
            if command -v chcon >/dev/null 2>&1; then
              chcon u:object_r:apk_data_file:s0 $stagedDir $stagedSo 2>/dev/null || \
              chcon u:object_r:system_lib_file:s0 $stagedDir $stagedSo 2>/dev/null || \
              chcon u:object_r:system_file:s0 $stagedDir $stagedSo 2>/dev/null || \
              chcon u:object_r:magisk_file:s0 $stagedDir $stagedSo 2>/dev/null || true
            fi
            echo "STAGED:$stagedSo"
        """.trimIndent()
        val res = execCommand(true, cmd, timeoutMs = 15_000L)
        if (res.ok && res.output.contains("STAGED:")) {
            DaemonReply(true, stagedSo)
        } else {
            DaemonReply(false, res.output.ifBlank { "Không chuẩn bị được $stagedSo" })
        }
    }

    suspend fun enableLiveSpeedhack(
        context: Context,
        pid: Int,
        token: String,
        packageName: String,
        useRoot: Boolean,
        hookSleep: Boolean
    ): DaemonReply {
        if (!useRoot) {
            return DaemonReply(false, "Tiêm nóng Speed Engine (GOT Hook) cần quyền Root; bạn vẫn có thể gắn địa chỉ TimeScale thủ công")
        }
        if (pid <= 1) {
            return DaemonReply(false, "Chưa có PID hợp lệ để tiêm Speed Engine")
        }
        if (token.isBlank()) {
            return DaemonReply(false, "Chưa có Token daemon cho PID $pid")
        }
        val pkg = packageName.trim().substringBefore(':')
        if (pkg == context.packageName || pkg == "android" || pkg == "system" ||
            pkg.startsWith("com.android.systemui") || pkg == "com.android.phone" ||
            pkg == "com.android.settings"
        ) {
            return DaemonReply(false, "Không hỗ trợ hook tiến trình hệ thống ($pkg)")
        }

        // Ưu tiên kiểm tra nếu ứng dụng đã được Zygisk (Zygisk Next/KSU/APatch) tiêm tự động từ Zygote
        val zygiskProbe = sendDirectZygiskCommand(pid, "speed_status")
        if (zygiskProbe.ok && zygiskProbe.output.contains("rate=")) {
            val sleepFlag = if (hookSleep) 1 else 0
            sendDirectZygiskCommand(pid, "speed_set 1.0 $sleepFlag")
            return DaemonReply(true, "SPEED_OK (Zygisk Native) clock=1 bound=0 rate=1.0 sleep=$sleepFlag " + zygiskProbe.output.trim())
        }

        if (pkg.isNotBlank()) {
            updateTargetPackageInModule(pkg)
        }

        // Verify active module + check what paths the target PID can actually access in its mount/UID namespace
        val probeCmd = """
            ${shellFindModuleSpeedhackSo("SRC_SO")}
            if [ -z "${'$'}SRC_SO" ]; then
              echo "ERR:Chua tim thay libtime_sync.so trong Module Core"
              exit 1
            fi
            for oldw in ${'$'}(getprop 2>/dev/null | grep -E '^\[wrap\.[^]]+\]:.*(libtime_sync|libspeedhack|libclk\.so|\.sys_cache)' | sed -n 's/^\[\(wrap\.[^]]*\)\].*/\1/p'); do
              setprop "${'$'}oldw" "" 2>/dev/null || true
            done
            rm -f /data/local/tmp/libtime_sync.so /data/local/tmp/libspeedhack.so 2>/dev/null || true
            TUID=10000
            if [ -r /proc/$pid/status ]; then
              UID_LINE=${'$'}(sed -n 's/^Uid:[[:space:]]*//p' /proc/$pid/status 2>/dev/null | { IFS= read -r u || [ -n "${'$'}u" ]; printf '%s' "${'$'}u"; })
              set -- ${'$'}UID_LINE
              [ -n "${'$'}{1:-}" ] && TUID="${'$'}1"
            fi
            echo "TUID:${'$'}TUID"
            if [ -f /proc/$pid/root${MODULE_SYSTEM_LIB} ]; then
              echo "SYS_VISIBLE:1"
            elif [ -f ${shellEscape(MODULE_SYSTEM_LIB)} ] && [ ! -r /proc/$pid/root/system ]; then
              echo "SYS_VISIBLE:1"
            else
              echo "SYS_VISIBLE:0"
            fi
            if [ -r /proc/$pid/cmdline ]; then
              C=${'$'}(tr '\0' '\n' < /proc/$pid/cmdline 2>/dev/null | { IFS= read -r l || [ -n "${'$'}l" ]; printf '%s' "${'$'}l"; })
              set -- ${'$'}C
              echo "TPKG:${'$'}{1:-}"
            fi
        """.trimIndent()
        val probeRes = execCommand(true, probeCmd, timeoutMs = 10_000L)
        if (!probeRes.ok || probeRes.output.contains("ERR:")) {
            val errMsg = probeRes.output.lines().firstOrNull { it.startsWith("ERR:") }
                ?.removePrefix("ERR:")?.trim()
                ?: "Chưa tìm thấy libtime_sync.so trong Module Core"
            return DaemonReply(false, errMsg)
        }

        val probeLines = probeRes.output.lines()
        val sysVisible = probeLines.any { it.trim() == "SYS_VISIBLE:1" }
        val targetUid = probeLines.firstOrNull { it.startsWith("TUID:") }
            ?.removePrefix("TUID:")?.trim()?.toIntOrNull() ?: 10000
        var targetPkg = pkg
        if (targetPkg.isBlank()) {
            targetPkg = probeLines.firstOrNull { it.startsWith("TPKG:") }
                ?.removePrefix("TPKG:")?.trim()?.substringBefore(':').orEmpty()
        }

        val candidates = mutableListOf<String>()
        if (sysVisible) {
            candidates.add(MODULE_SYSTEM_LIB)
        }
        if (targetPkg.isNotBlank()) {
            val cacheStage = stageSpeedhackInTargetCache(pid, targetPkg)
            if (cacheStage.ok) {
                candidates.add(cacheStage.output.trim())
            }
        }
        val devStage = stageSpeedhackInDir("/dev/.sys_cache")
        if (devStage.ok) {
            candidates.add(devStage.output.trim())
        }
        val tmpStage = stageSpeedhackInDir("/data/local/tmp/.sys_cache")
        if (tmpStage.ok) {
            candidates.add(tmpStage.output.trim())
        }
        if (targetUid == 0) {
            val adbStage = stageSpeedhackInDir("/data/adb/tmp/.sys_cache")
            if (adbStage.ok) {
                candidates.add(adbStage.output.trim())
            }
        }

        if (candidates.isEmpty()) {
            return DaemonReply(false, "Chưa chuẩn bị được thư viện libtime_sync.so cho tiến trình mục tiêu")
        }

        val sleepFlag = if (hookSleep) 1 else 0
        var lastReply = DaemonReply(false, "Không thể tăng tốc")

        for (soPath in candidates.distinct()) {
            for (tryIdx in 0..1) {
                val reply = sendSocketCommand(pid, token, "speed_enable $soPath $sleepFlag")
                if (reply.ok && reply.output.trim().startsWith("SPEED_OK")) {
                    return reply
                }

                // Target process closed during attach/injection
                if (!isPidAliveForPackage(pid, targetPkg, useRoot)) {
                    return DaemonReply(false, "Không thể tăng tốc")
                }

                val out = reply.output.trim()
                if (out.contains("TracerPid=")) {
                    return DaemonReply(false, "Không thể tăng tốc")
                }
                if (out.isNotEmpty()) {
                    lastReply = DaemonReply(false, out.removePrefix("SPEED_ERR").trim().ifEmpty { out })
                }
                if (out.contains("Lenh khong hop le") ||
                    out.contains("32-bit") ||
                    out.contains("64-bit") ||
                    out.contains("Khong tim duoc symbol he thong") ||
                    out.contains("khong tim thay GOT")
                ) {
                    return lastReply
                }

                // Retry once on transient ptrace attach/hang before switching to next path
                val isTransientPtrace = out.contains("ptrace attach") ||
                    out.contains("bi treo") ||
                    out.contains("waitpid")
                if (isTransientPtrace && tryIdx == 0) {
                    delay(250L)
                    continue
                }
                break
            }
        }

        return lastReply
    }

    suspend fun disableLiveSpeedhack(
        pid: Int,
        token: String
    ): DaemonReply {
        if (pid <= 1 || token.isBlank()) {
            return DaemonReply(false, "Chưa kết nối PID")
        }
        val dis = sendSocketCommand(pid, token, "speed_disable")
        if (!dis.ok || dis.output.contains("Lenh khong hop le")) {
            sendSocketCommand(pid, token, "speed_reset")
            return sendSocketCommand(pid, token, "speed_unbind")
        }
        return dis
    }
}
