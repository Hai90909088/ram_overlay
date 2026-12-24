package com.ramdaemon.overlay

import android.content.Context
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

    fun getBuiltInBinaryPath(context: Context): String {
        val fNew = File(context.applicationInfo.nativeLibraryDir, "libsys_sync.so")
        if (fNew.exists()) return fNew.absolutePath
        return File(context.applicationInfo.nativeLibraryDir, "libramdaemon.so").absolutePath
    }

    fun getSpeedhackLibPath(context: Context): String {
        val fNew = File(context.applicationInfo.nativeLibraryDir, "libtime_sync.so")
        if (fNew.exists()) return fNew.absolutePath
        return File(context.applicationInfo.nativeLibraryDir, "libspeedhack.so").absolutePath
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

    /**
     * Stages libramdaemon.so into an executable root-accessible path (/data/local/tmp/.ramdaemon
     * or /dev/.ramdaemon) to avoid SELinux denials on apk_data_file / app_data_file.
     */
    private suspend fun resolveRootEnv(context: Context, useRoot: Boolean): Pair<String, String> {
        val appFilesDir = getWorkDir(context).absolutePath
        if (useRoot) {
            cachedRootEnv?.let { return it }
        }
        val srcBin = getBuiltInBinaryPath(context)
        if (!useRoot || !File(srcBin).exists()) {
            return srcBin to appFilesDir
        }

        return envStageLock.withLock {
            cachedRootEnv?.let { return@withLock it }
            val candidates = listOf(
                "/data/adb/tmp",
                "/data/adb/.sys_sync",
                "/dev/.sys_sync",
                "/data/local/tmp/.sys_sync"
            )

            for (stageDir in candidates) {
                val stageBin = "$stageDir/sys_sync"
                val stageCmd = """
                    DIR=${shellEscape(stageDir)}
                    SRC=${shellEscape(srcBin)}
                    BIN=${shellEscape(stageBin)}
                    mkdir -p "${'$'}DIR" 2>/dev/null || exit 1
                    chmod 0755 "${'$'}DIR" 2>/dev/null || true
                    NEED_COPY=0
                    if [ ! -x "${'$'}BIN" ]; then
                      NEED_COPY=1
                    elif command -v cmp >/dev/null 2>&1; then
                      cmp -s "${'$'}SRC" "${'$'}BIN" 2>/dev/null || NEED_COPY=1
                    else
                      NEED_COPY=1
                    fi
                    if [ "${'$'}NEED_COPY" -eq 1 ]; then
                      TMP_BIN="${'$'}BIN.tmp.${'$'}${'$'}"
                      (cp -f "${'$'}SRC" "${'$'}TMP_BIN" 2>/dev/null || cat "${'$'}SRC" > "${'$'}TMP_BIN" 2>/dev/null) || { rm -f "${'$'}TMP_BIN" 2>/dev/null; exit 1; }
                      chmod 0755 "${'$'}TMP_BIN" 2>/dev/null || { rm -f "${'$'}TMP_BIN" 2>/dev/null; exit 1; }
                      if command -v chcon >/dev/null 2>&1; then
                        chcon u:object_r:magisk_file:s0 "${'$'}DIR" "${'$'}TMP_BIN" 2>/dev/null || \
                        chcon u:object_r:adb_data_file:s0 "${'$'}DIR" "${'$'}TMP_BIN" 2>/dev/null || \
                        chcon u:object_r:device:s0 "${'$'}DIR" "${'$'}TMP_BIN" 2>/dev/null || \
                        chcon u:object_r:shell_data_file:s0 "${'$'}DIR" "${'$'}TMP_BIN" 2>/dev/null || true
                      fi
                      mv -f "${'$'}TMP_BIN" "${'$'}BIN" 2>/dev/null || { rm -f "${'$'}TMP_BIN" 2>/dev/null; exit 1; }
                    fi
                    "${'$'}BIN" --help >/dev/null 2>&1
                    RC=${'$'}?
                    if [ "${'$'}RC" -eq 126 ] || [ "${'$'}RC" -eq 127 ]; then
                      exit 1
                    fi
                    echo "STAGED:${'$'}BIN:${'$'}DIR"
                """.trimIndent()

                val res = execCommand(true, stageCmd)
                if (res.ok && res.output.contains("STAGED:")) {
                    val env = stageBin to stageDir
                    cachedRootEnv = env
                    return@withLock env
                }
            }

            // Fallback to nativeLibraryDir + filesDir if staging dirs are blocked
            srcBin to appFilesDir
        }
    }

    suspend fun getEnvironmentDiagnostic(context: Context, useRoot: Boolean): String {
        val (bin, workDir) = resolveRootEnv(context, useRoot)
        if (!useRoot) {
            val mounted = withContext(Dispatchers.IO) { File("/system/bin/sys_sync").exists() }
            val modStr = if (mounted) {
                "Trạng thái Module: ĐÃ NẠP (Hoạt động tốt)"
            } else {
                "Trạng thái Module: CHƯA XÁC MINH (Bật quyền Root để kiểm tra /data/adb)"
            }
            return "Chế độ Non-Root | $modStr\nBinary: $bin"
        }
        val diag = execCommand(
            true,
            """
                MOD_STATE="CHƯA NẠP (Chưa cài module qua APatch/KernelSU)"
                if [ -d /data/adb/modules/sys_sync_service ]; then
                  if [ -f /data/adb/modules/sys_sync_service/remove ]; then
                    MOD_STATE="ĐANG CHỜ XÓA (Cần Reboot)"
                  elif [ -f /data/adb/modules/sys_sync_service/disable ]; then
                    MOD_STATE="ĐÃ TẮT (Bị disable trong APatch/KernelSU)"
                  elif [ -d /data/adb/modules_update/sys_sync_service ]; then
                    MOD_STATE="ĐÃ CẬP NHẬT (Cần Reboot để áp dụng)"
                  else
                    MOD_STATE="ĐÃ NẠP (Hoạt động tốt)"
                  fi
                elif [ -d /data/adb/modules_update/sys_sync_service ]; then
                  MOD_STATE="ĐÃ CÀI (Cần Reboot máy để kích hoạt)"
                elif [ -f /data/adb/tmp/.sys_sync_ready ] || [ -x /system/bin/sys_sync ]; then
                  MOD_STATE="ĐÃ NẠP (Hoạt động tốt)"
                fi
                echo "INFO=uid=${'$'}(id -u 2>/dev/null) | SELinux=${'$'}(getenforce 2>/dev/null || echo unknown) | ctx=${'$'}(id -Z 2>/dev/null || echo unknown)"
                echo "MOD=${'$'}MOD_STATE"
            """.trimIndent()
        )
        val lines = diag.output.lines()
        val infoLine = lines.firstOrNull { it.startsWith("INFO=") }?.removePrefix("INFO=")?.trim().orEmpty()
        val modLine = lines.firstOrNull { it.startsWith("MOD=") }?.removePrefix("MOD=")?.trim()
            ?: "CHƯA NẠP (Không kiểm tra được module)"
        return "$infoLine\nTrạng thái Module: $modLine\nBinary thực thi: $bin\nWorkDir: $workDir"
    }

    private suspend fun isPidAliveForPackage(
        pid: Int,
        packageName: String,
        useRoot: Boolean,
        exactOnly: Boolean = false
    ): Boolean {
        if (pid <= 1) return false
        val pkg = packageName.trim()
        val cmd = if (pkg.isEmpty()) {
            "[ -d /proc/$pid ] && echo OK"
        } else {
            val escapedPkg = shellEscape(pkg)
            val pattern = if (exactOnly) escapedPkg else "$escapedPkg|$escapedPkg:*"
            """
                if [ -r /proc/$pid/cmdline ]; then
                  C=${'$'}(tr '\0' '\n' < /proc/$pid/cmdline 2>/dev/null | { IFS= read -r l || [ -n "${'$'}l" ]; [ -n "${'$'}l" ] && printf '%s' "${'$'}l"; })
                  C=${'$'}{C%% *}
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
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return 0 to "Chưa nhập tên package"

        val (bin, workDir) = resolveRootEnv(context, useRoot)
        val escapedPkg = shellEscape(pkg)
        val escapedBin = shellEscape(bin)

        // 1. Gọi nhanh bằng C binary 'findpid' (~2-4ms), fallback pidof nếu binary chưa chạy được
        val fastCmd = """
            if [ -x $escapedBin ]; then
              OUT=${'$'}($escapedBin findpid $escapedPkg 2>/dev/null || true)
              if [ -n "${'$'}OUT" ]; then
                echo "${'$'}OUT"
              fi
            fi
            if [ -z "${'$'}{OUT:-}" ]; then
              P=${'$'}(pidof $escapedPkg 2>/dev/null || true)
              if [ -n "${'$'}P" ]; then
                echo "PIDOF:${'$'}P"
              fi
            fi
        """.trimIndent()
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

        if (pidFromBin > 0) {
            return pidFromBin to "Đã tìm thấy PID $pidFromBin cho $pkg"
        }
        if (pidofCandidates.isNotEmpty()) {
            val pid = pidofCandidates.first()
            return pid to "Đã tìm thấy PID $pid cho $pkg"
        }

        // 2. Fallback: đối chiếu từ ps -A (1 lệnh duy nhất, không dùng vòng lặp /proc trong shell)
        val procs = listProcesses(useRoot)
        val exactMatch = procs
            .filter { it.name == pkg }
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

        // 3. Fallback cuối: --pkg daemon status
        val probeCmd = "cd ${shellEscape(workDir)} && $escapedBin --pkg $escapedPkg daemon status"
        val probe = execCommand(useRoot, probeCmd)
        val m = Regex("pid=(\\d+)").find(probe.output)
        val pidFromStatus = m?.groupValues?.get(1)?.toIntOrNull() ?: 0
        if (pidFromStatus > 0) {
            return pidFromStatus to "Đã tìm thấy PID $pidFromStatus cho $pkg"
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
        val srcBin = getBuiltInBinaryPath(context)
        if (!File(srcBin).exists()) {
            return@withLock AutoConnectResult(false, 0, "", "Thiếu binary tích hợp engine trong APK")
        }

        val (bin, workDir) = resolveRootEnv(context, useRoot)

        var targetPid = explicitPid
        val logs = StringBuilder()

        if (packageName.isNotBlank()) {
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
        val cmd = "cd ${shellEscape(workDir)} && ${shellEscape(bin)} --pid $pid daemon stop"
        return execCommand(useRoot, cmd)
    }

    private val mailboxLock = Mutex()

    suspend fun sendSocketCommand(pid: Int, token: String, command: String): DaemonReply =
        withContext(Dispatchers.IO) {
            if (pid <= 0) {
                return@withContext DaemonReply(false, "PID không hợp lệ ($pid)")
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
        val cmd = """
            ps -A -o PID,RSS,ARGS 2>/dev/null || ps -A -o PID,NAME 2>/dev/null || {
              for d in /proc/[0-9]*; do
                [ -r "${'$'}d/cmdline" ] || continue
                c=${'$'}(tr '\0' '\n' < "${'$'}d/cmdline" 2>/dev/null | { IFS= read -r l || [ -n "${'$'}l" ]; [ -n "${'$'}l" ] && printf '%s' "${'$'}l"; })
                c=${'$'}{c%% *}
                [ -z "${'$'}c" ] && continue
                r=""
                if [ -r "${'$'}d/status" ]; then
                  while IFS= read -r line; do
                    case "${'$'}line" in
                      VmRSS:*)
                        set -- ${'$'}line
                        r=${'$'}2
                        break
                        ;;
                    esac
                  done < "${'$'}d/status"
                fi
                echo "${'$'}{d#/proc/} ${'$'}{r:-0} ${'$'}c"
              done
            }
        """.trimIndent()
        val reply = execCommand(useRoot, cmd)
        if (!reply.ok) return@withContext emptyList()
        val list = mutableListOf<ProcessItem>()
        for (line in reply.output.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("PID", ignoreCase = true)) continue
            val parts = trimmed.split(Regex("\\s+"), limit = 3)
            if (parts.size < 2) continue
            val pid = parts[0].toIntOrNull() ?: continue
            if (pid <= 1) continue
            val rssMaybe = if (parts.size >= 3) parts[1].toLongOrNull() else null
            val rssKb: Long
            val rawName: String
            if (rssMaybe != null) {
                rssKb = rssMaybe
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
        val file = File(getWorkDir(context), ".sys_sync_watchval_$pid")
        val altFile = if (!file.exists()) File(getWorkDir(context), ".ramdaemon_watchval_$pid") else file
        if (!altFile.exists()) return@withContext emptyList()
        try {
            altFile.readLines(Charsets.UTF_8).mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 3) null else WatchRow(parts[0], parts[1], parts[2])
            }
        } catch (_: Exception) {
            emptyList()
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

    private suspend fun stageSpeedhackInTargetCache(
        context: Context,
        pkg: String
    ): DaemonReply = withContext(Dispatchers.IO) {
        if (pkg.isBlank() || pkg.contains('/') || pkg.contains("..")) {
            return@withContext DaemonReply(false, "Package không hợp lệ")
        }
        val soPath = getSpeedhackLibPath(context)
        if (!File(soPath).exists()) {
            return@withContext DaemonReply(false, "Thiếu thư viện time_sync trong APK")
        }
        val escSo = shellEscape(soPath)
        val escPkg = shellEscape(pkg)
        val cmd = """
            APP_DIR=""
            for base in /data/user/0 /data/data; do
              if [ -d "${'$'}base"/$escPkg ]; then
                APP_DIR="${'$'}base"/$escPkg
                break
              fi
            done
            if [ -z "${'$'}APP_DIR" ]; then
              echo "ERR:Khong tim thay thu muc du lieu cua $pkg"
              exit 1
            fi
            STAGE_DIR="${'$'}APP_DIR/cache/.sys_cache"
            STAGE_SO="${'$'}STAGE_DIR/libclk.so"
            mkdir -p "${'$'}STAGE_DIR" 2>/dev/null || { echo "ERR:Khong tao duoc thu muc cache"; exit 1; }
            OWNER=${'$'}(stat -c '%u:%g' "${'$'}APP_DIR" 2>/dev/null || true)
            chmod 0755 "${'$'}APP_DIR/cache" "${'$'}STAGE_DIR" 2>/dev/null || true
            if [ ! -f "${'$'}STAGE_SO" ] || ! cmp -s $escSo "${'$'}STAGE_SO" 2>/dev/null; then
              cp -f $escSo "${'$'}STAGE_SO.tmp" 2>/dev/null || cat $escSo > "${'$'}STAGE_SO.tmp" 2>/dev/null || { rm -f "${'$'}STAGE_SO.tmp" 2>/dev/null; echo "ERR:Khong copy duoc libclk.so"; exit 1; }
              chmod 0755 "${'$'}STAGE_SO.tmp" 2>/dev/null || true
              mv -f "${'$'}STAGE_SO.tmp" "${'$'}STAGE_SO" 2>/dev/null || { rm -f "${'$'}STAGE_SO.tmp" 2>/dev/null; exit 1; }
            else
              chmod 0755 "${'$'}STAGE_SO" 2>/dev/null || true
            fi
            if [ -n "${'$'}OWNER" ]; then
              chown "${'$'}OWNER" "${'$'}STAGE_DIR" "${'$'}STAGE_SO" 2>/dev/null || true
            fi
            chcon u:object_r:apk_data_file:s0 "${'$'}STAGE_SO" 2>/dev/null || chcon u:object_r:system_file:s0 "${'$'}STAGE_SO" 2>/dev/null || true
            echo "STAGED:${'$'}STAGE_SO"
        """.trimIndent()
        val res = execCommand(true, cmd, timeoutMs = 15_000L)
        val line = res.output.lines().firstOrNull { it.startsWith("STAGED:") }
        if (!res.ok || line == null) {
            return@withContext DaemonReply(false, res.output.ifBlank { "Không chuẩn bị được libclk.so trong cache target" })
        }
        DaemonReply(true, line.removePrefix("STAGED:").trim())
    }

    private suspend fun stageSpeedhackLibrary(context: Context, useRoot: Boolean): DaemonReply = withContext(Dispatchers.IO) {
        if (!useRoot) {
            return@withContext DaemonReply(false, "Tiêm nóng Speed Engine (GOT Hook) cần quyền Root; bạn vẫn có thể gắn địa chỉ TimeScale thủ công")
        }
        val soPath = getSpeedhackLibPath(context)
        if (!File(soPath).exists()) {
            return@withContext DaemonReply(false, "Thiếu thư viện time_sync trong APK")
        }
        val escSo = shellEscape(soPath)
        val stageDirs = listOf("/data/adb/tmp/.sys_cache", "/dev/.sys_cache", "/data/local/tmp/.sys_cache")
        for (stagedDir in stageDirs) {
            val stagedSo = "$stagedDir/libclk.so"
            val cmd = """
                if [ ! -r $escSo ]; then
                  echo "ERR:Khong doc duoc thu vien clk"
                  exit 1
                fi
                for oldw in ${'$'}(getprop 2>/dev/null | grep -E '^\[wrap\.[^]]+\]:.*(libtime_sync|libspeedhack|libclk\.so|\.sys_cache)' | sed -n 's/^\[\(wrap\.[^]]*\)\].*/\1/p'); do
                  setprop "${'$'}oldw" "" 2>/dev/null || true
                done
                rm -f /data/local/tmp/libtime_sync.so /data/local/tmp/libspeedhack.so 2>/dev/null || true
                mkdir -p $stagedDir 2>/dev/null || exit 1
                chmod 0755 $stagedDir 2>/dev/null || true
                chcon u:object_r:magisk_file:s0 $stagedDir 2>/dev/null || chcon u:object_r:adb_data_file:s0 $stagedDir 2>/dev/null || chcon u:object_r:apk_data_file:s0 $stagedDir 2>/dev/null || chcon u:object_r:system_file:s0 $stagedDir 2>/dev/null || true
                if [ ! -f $stagedSo ] || ! cmp -s $escSo $stagedSo 2>/dev/null; then
                  cp $escSo ${stagedSo}.tmp && chmod 0755 ${stagedSo}.tmp && mv -f ${stagedSo}.tmp $stagedSo
                else
                  chmod 0755 $stagedSo 2>/dev/null || true
                fi
                chcon u:object_r:magisk_file:s0 $stagedSo 2>/dev/null || chcon u:object_r:adb_data_file:s0 $stagedSo 2>/dev/null || chcon u:object_r:apk_data_file:s0 $stagedSo 2>/dev/null || chcon u:object_r:system_file:s0 $stagedSo 2>/dev/null || true
                echo "STAGED:$stagedSo"
            """.trimIndent()
            val res = execCommand(true, cmd, timeoutMs = 15_000L)
            if (res.ok && res.output.contains("STAGED:")) {
                return@withContext DaemonReply(true, stagedSo)
            }
        }
        DaemonReply(false, "Không chuẩn bị được libclk.so")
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

        val directSo = getSpeedhackLibPath(context)
        if (!File(directSo).exists()) {
            return DaemonReply(false, "Thiếu thư viện time_sync trong APK")
        }

        val sleepFlag = if (hookSleep) 1 else 0
        val directReply = sendSocketCommand(pid, token, "speed_enable $directSo $sleepFlag")
        if (directReply.ok && directReply.output.trim().startsWith("SPEED_OK")) {
            return directReply
        }

        // Check if anti-cheat killed the target process during injection attempt
        if (!isPidAliveForPackage(pid, pkg, useRoot)) {
            return DaemonReply(
                false,
                "Game đã tự đóng (Anti-cheat phát hiện ptrace attach và kill tiến trình). Hãy dùng tính năng Gắn ô nhớ TimeScale thủ công thay vì tiêm nóng .so."
            )
        }

        val out = directReply.output.trim()
        if (out.contains("Lenh khong hop le") ||
            out.contains("32-bit") ||
            out.contains("64-bit") ||
            out.contains("TracerPid=") ||
            out.contains("ptrace attach")
        ) {
            return directReply
        }

        var lastReply = directReply
        var targetPkg = pkg
        if (targetPkg.isBlank()) {
            val cmdlineRes = execCommand(true, "tr '\\0' '\\n' < /proc/$pid/cmdline 2>/dev/null | head -n 1")
            targetPkg = cmdlineRes.output.trim().substringBefore(':')
        }

        if (targetPkg.isNotBlank()) {
            val cacheStage = stageSpeedhackInTargetCache(context, targetPkg)
            if (cacheStage.ok) {
                val cacheReply = sendSocketCommand(pid, token, "speed_enable ${cacheStage.output.trim()} $sleepFlag")
                if (cacheReply.ok && cacheReply.output.trim().startsWith("SPEED_OK")) {
                    return cacheReply
                }
                if (cacheReply.output.isNotBlank()) {
                    lastReply = cacheReply
                }
            }
        }

        val stageRes = stageSpeedhackLibrary(context, useRoot)
        if (stageRes.ok) {
            val stagedSo = stageRes.output.trim()
            val stagedReply = sendSocketCommand(pid, token, "speed_enable $stagedSo $sleepFlag")
            if (stagedReply.ok && stagedReply.output.trim().startsWith("SPEED_OK")) {
                return stagedReply
            }
            if (stagedReply.output.isNotBlank()) {
                lastReply = stagedReply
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
