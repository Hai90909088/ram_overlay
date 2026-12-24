package com.ramdaemon.overlay

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class RamDaemonApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val trace = throwable.stackTraceToString().take(1200)
                AppPrefs(this).lastOverlayError =
                    "${throwable.javaClass.simpleName}: ${throwable.message}\n$trace"
            } catch (_: Throwable) {
            }
            previousHandler?.uncaughtException(thread, throwable)
        }

        val prefs = AppPrefs(this)
        prefs.token = ""
        if (prefs.packageName.isNotBlank()) {
            prefs.pid = 0
        }
        appScope.launch {
            try {
                RamDaemonClient.cleanupStaleDaemonsOnLaunch(this@RamDaemonApp, prefs.useRoot)
            } catch (_: Throwable) {
            }
        }
    }
}
