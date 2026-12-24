package com.ramdaemon.overlay

import android.content.Context

class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("ramdaemon_overlay_prefs", Context.MODE_PRIVATE)

    var packageName: String
        get() = prefs.getString("target_package", "") ?: ""
        set(value) = prefs.edit().putString("target_package", value.trim()).apply()

    var pid: Int
        get() = prefs.getInt("pid", 0)
        set(value) = prefs.edit().putInt("pid", value).apply()

    var token: String
        get() = prefs.getString("token", "") ?: ""
        set(value) = prefs.edit().putString("token", value.trim()).apply()

    var useRoot: Boolean
        get() = prefs.getBoolean("use_root", true)
        set(value) = prefs.edit().putBoolean("use_root", value).apply()

    var selectedType: String
        get() = prefs.getString("selected_type", "INT") ?: "INT"
        set(value) = prefs.edit().putString("selected_type", value).apply()

    var selectedTypesCsv: String
        get() = prefs.getString("selected_types_csv", "INT") ?: "INT"
        set(value) = prefs.edit().putString("selected_types_csv", value.ifBlank { "INT" }).apply()

    var selectedRegionMask: Int
        get() = prefs.getInt("selected_region_mask", 0x0F)
        set(value) = prefs.edit().putInt("selected_region_mask", value).apply()

    var bubbleSizeDp: Int
        get() = prefs.getInt("bubble_size_dp", 68).coerceIn(44, 112)
        set(value) = prefs.edit().putInt("bubble_size_dp", value.coerceIn(44, 112)).apply()

    var bubbleX: Int
        get() = prefs.getInt("bubble_x", 24)
        set(value) = prefs.edit().putInt("bubble_x", value).apply()

    var bubbleY: Int
        get() = prefs.getInt("bubble_y", 260)
        set(value) = prefs.edit().putInt("bubble_y", value).apply()

    var lastOverlayError: String
        get() = prefs.getString("last_overlay_error", "") ?: ""
        set(value) = prefs.edit().putString("last_overlay_error", value).apply()

    var antiDetectMenu: Boolean
        get() = prefs.getBoolean("anti_detect_menu", true)
        set(value) = prefs.edit().putBoolean("anti_detect_menu", value).apply()

    var useBuiltInKeyboard: Boolean
        get() = prefs.getBoolean("use_built_in_keyboard", true)
        set(value) = prefs.edit().putBoolean("use_built_in_keyboard", value).apply()

    var liveAutoRefresh: Boolean
        get() = prefs.getBoolean("live_auto_refresh", true)
        set(value) = prefs.edit().putBoolean("live_auto_refresh", value).apply()

    var speedMiniHud: Boolean
        get() = prefs.getBoolean("speed_mini_hud", false)
        set(value) = prefs.edit().putBoolean("speed_mini_hud", value).apply()

    var speedHookSleep: Boolean
        get() = prefs.getBoolean("speed_hook_sleep", true)
        set(value) = prefs.edit().putBoolean("speed_hook_sleep", value).apply()

    // Hold-to-Turbo controls (press & hold floating ⚡ button -> turbo speed, release -> 1x)
    var speedBurstRate: Double
        get() = prefs.getFloat("speed_burst_rate", 100f).toDouble().coerceIn(5.0, 500.0)
        set(value) = prefs.edit().putFloat("speed_burst_rate", value.coerceIn(5.0, 500.0).toFloat()).apply()

    var speedHoldTurbo: Boolean
        get() = prefs.getBoolean("speed_hold_turbo", true)
        set(value) = prefs.edit().putBoolean("speed_hold_turbo", value).apply()
}
