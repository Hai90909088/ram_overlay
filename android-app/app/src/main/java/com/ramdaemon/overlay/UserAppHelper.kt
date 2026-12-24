package com.ramdaemon.overlay

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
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

class UserAppListAdapter(
    private val context: Context
) : BaseAdapter() {

    enum class FilterMode { ALL, USER }

    private var allItems: List<UserAppItem> = emptyList()
    private var filteredItems: List<UserAppItem> = emptyList()
    private var currentQuery: String = ""
    private var filterMode: FilterMode = FilterMode.ALL

    fun submitList(items: List<UserAppItem>) {
        allItems = items
        recompute()
    }

    fun applyFilter(query: String) {
        currentQuery = query.trim().lowercase()
        recompute()
    }

    fun setFilterMode(mode: FilterMode) {
        filterMode = mode
        recompute()
    }

    var onKillClick: ((UserAppItem) -> Unit)? = null

    fun countAll(): Int = allItems.size
    fun countUser(): Int = allItems.size

    private fun recompute() {
        filteredItems = allItems.filter { item ->
            val modeOk = when (filterMode) {
                FilterMode.ALL -> true
                FilterMode.USER -> true
            }
            val queryOk = currentQuery.isEmpty() ||
                item.appName.lowercase().contains(currentQuery) ||
                item.packageName.lowercase().contains(currentQuery) ||
                item.processName.lowercase().contains(currentQuery) ||
                (item.pid > 0 && item.pid.toString().contains(currentQuery))
            modeOk && queryOk
        }
        notifyDataSetChanged()
    }

    override fun getCount(): Int = filteredItems.size

    override fun getItem(position: Int): UserAppItem = filteredItems[position]

    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val view = convertView ?: LayoutInflater.from(context)
            .inflate(R.layout.item_user_app, parent, false)
        val item = filteredItems[position]
        val ivIcon = view.findViewById<ImageView>(R.id.ivAppIcon)
        val tvName = view.findViewById<TextView>(R.id.tvAppName)
        val tvPkg = view.findViewById<TextView>(R.id.tvAppPackage)
        val tvBadgeTop = view.findViewById<TextView>(R.id.tvAppBadgeTop)
        val tvBadgeBottom = view.findViewById<TextView>(R.id.tvAppBadgeBottom)
        val tvKill = view.findViewById<TextView>(R.id.tvKillApp)
        tvKill.visibility = if (item.pid > 0) View.VISIBLE else View.GONE
        tvKill.setOnClickListener { onKillClick?.invoke(item) }

        if (item.icon != null) {
            ivIcon.setImageDrawable(item.icon)
        } else {
            ivIcon.setImageResource(R.drawable.ic_rd_logo)
        }
        tvName.text = item.appName
        tvPkg.text = item.processName
        if (item.pid > 0) {
            tvBadgeTop.text = if (item.rssKb > 0L) {
                String.format(Locale.getDefault(), "%.1f MB", item.rssKb / 1024.0)
            } else if (item.isSystemApp) {
                "SYS"
            } else {
                "USER"
            }
            tvBadgeBottom.text = "PID ${item.pid}"
        } else {
            tvBadgeTop.text = if (item.isSystemApp) "SYS" else "USER"
            tvBadgeBottom.text = "Tap attach"
        }
        return view
    }
}
