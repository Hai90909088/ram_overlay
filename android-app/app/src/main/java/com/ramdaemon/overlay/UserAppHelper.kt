package com.ramdaemon.overlay

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class UserAppItem(
    val appName: String,
    val packageName: String,
    val icon: Drawable?,
    val isSystemApp: Boolean,
    val pid: Int = 0,
    val rssKb: Long = 0L,
    val processName: String = packageName
)

object UserAppHelper {
    private fun normalizeProcessBaseName(raw: String): String {
        return raw.trim()
            .substringBefore(' ')
            .substringBefore('/')
            .substringBefore(':')
    }

    private fun findAppInfoForProcess(
        processName: String,
        installedMap: Map<String, ApplicationInfo>
    ): Pair<String, ApplicationInfo>? {
        val trimmed = processName.trim()
        if (trimmed.isEmpty()) return null

        val exactPkg = normalizeProcessBaseName(trimmed)
        installedMap[exactPkg]?.let { return exactPkg to it }

        var bestPkg: String? = null
        var bestInfo: ApplicationInfo? = null
        for ((pkg, info) in installedMap) {
            val matched = trimmed == pkg || trimmed.startsWith("$pkg:") || trimmed.startsWith("$pkg.")
            if (!matched) continue
            if (bestPkg == null || pkg.length > bestPkg.length) {
                bestPkg = pkg
                bestInfo = info
            }
        }
        return if (bestPkg != null && bestInfo != null) bestPkg to bestInfo else null
    }

    suspend fun loadRunningApps(
        context: Context,
        useRoot: Boolean
    ): List<UserAppItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val selfPkg = context.packageName

        val runningByPid = LinkedHashMap<Int, ProcessItem>()
        for (p in RamDaemonClient.listProcesses(useRoot)) {
            runningByPid[p.pid] = p
        }

        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            @Suppress("DEPRECATION")
            val amProcs = am?.runningAppProcesses.orEmpty()
            for (ap in amProcs) {
                val name = ap.processName?.trim().orEmpty()
                if (ap.pid > 1 && name.isNotEmpty() && !runningByPid.containsKey(ap.pid)) {
                    runningByPid[ap.pid] = ProcessItem(pid = ap.pid, name = name, rssKb = 0L)
                }
            }
        } catch (_: Exception) {
        }

        if (runningByPid.isEmpty()) {
            return@withContext emptyList()
        }

        val installedMap = HashMap<String, ApplicationInfo>()
        try {
            val installed = pm.getInstalledApplications(0)
            for (info in installed) {
                installedMap[info.packageName] = info
            }
        } catch (_: Exception) {
        }

        val bestProcByPkg = LinkedHashMap<String, ProcessItem>()

        for (proc in runningByPid.values) {
            val procName = proc.name.trim()
            if (procName.isEmpty() || procName.startsWith("[")) continue
            if (procName == "ps" || procName == "sh" || procName == "su" ||
                procName.endsWith("/ps") || procName.endsWith("/sh") || procName.endsWith("/su")
            ) {
                continue
            }

            val resolved = findAppInfoForProcess(procName, installedMap) ?: continue
            val pkgName = resolved.first
            if (pkgName == selfPkg) continue
            val info = resolved.second
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            if (isSystem) continue

            val existing = bestProcByPkg[pkgName]
            val isCandidateExact = procName == pkgName
            val isExistingExact = existing?.name == pkgName
            val shouldReplace = when {
                existing == null -> true
                isCandidateExact && !isExistingExact -> true
                !isCandidateExact && isExistingExact -> false
                else -> proc.rssKb > existing.rssKb || (proc.rssKb == existing.rssKb && proc.pid > existing.pid)
            }
            if (shouldReplace) {
                bestProcByPkg[pkgName] = proc.copy(name = procName)
            }
        }

        val result = ArrayList<UserAppItem>(bestProcByPkg.size)
        for ((pkgName, proc) in bestProcByPkg) {
            val info = installedMap[pkgName] ?: continue
            val baseLabel = try {
                pm.getApplicationLabel(info)?.toString()?.trim().orEmpty()
            } catch (_: Exception) {
                pkgName
            }.ifEmpty { pkgName }

            val icon = try {
                pm.getApplicationIcon(info)
            } catch (_: Exception) {
                null
            }

            result.add(
                UserAppItem(
                    appName = baseLabel,
                    packageName = pkgName,
                    icon = icon,
                    isSystemApp = false,
                    pid = proc.pid,
                    rssKb = proc.rssKb,
                    processName = proc.name
                )
            )
        }

        result.sortedBy { it.appName.lowercase(Locale.getDefault()) }
    }
}
