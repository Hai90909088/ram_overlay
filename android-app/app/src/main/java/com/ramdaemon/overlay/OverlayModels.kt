package com.ramdaemon.overlay

import androidx.annotation.ColorRes
import java.util.Locale
import kotlin.math.abs

enum class ScanOp(val symbol: String, val hint: String) {
    EXACT("=", "Matches addresses equal to the input value"),
    CHANGED("!=", "Matches addresses whose value changed"),
    UNCHANGED("==", "Matches addresses whose value stayed unchanged"),
    INCREASED(">", "Matches addresses whose value increased"),
    DECREASED("<", "Matches addresses whose value decreased"),
    UNKNOWN("?", "Captures unknown initial snapshot across selected regions")
}

enum class KbMode { ABC, NUM, HEX }

enum class KbFieldId {
    PROCESS_SEARCH,
    SCAN_VALUE,
    SPEED_CUSTOM,
    SPEED_BIND_ADDR,
    CUSTOM_REGION_FILTER,
    OVERLAY_PACKAGE,
    OVERLAY_PID,
    OVERLAY_TOKEN,
    SHEET_NEW_VALUE,
    BATCH_EDIT_VALUE
}

enum class ActiveSheet {
    NONE,
    EDIT_SINGLE,
    BATCH_EDIT,
    DATA_TYPES
}

data class RegionDef(
    val mask: Int,
    val key: String,
    val label: String
)

data class DataTypeDef(
    val key: String,
    val subtitle: String
)

val ALL_MEMORY_REGIONS = listOf(
    RegionDef(1 shl 0, "anon", "Anonymous"),
    RegionDef(1 shl 1, "cpp_alloc", "C++ Alloc (malloc, scudo...)"),
    RegionDef(1 shl 2, "cpp_bss", "C++ BSS"),
    RegionDef(1 shl 3, "cpp_data", "C++ Data"),
    RegionDef(1 shl 4, "java_heap", "Java Heap"),
    RegionDef(1 shl 5, "stack", "Stack"),
    RegionDef(1 shl 6, "ashmem", "Ashmem"),
    RegionDef(1 shl 7, "native_libs", "Native Libraries"),
    RegionDef(1 shl 8, "files", "Files")
)

val ALL_DATA_TYPES = listOf(
    DataTypeDef("BYTE", "1 Byte • 8-bit int"),
    DataTypeDef("SHORT", "2 Bytes • 16-bit int"),
    DataTypeDef("FLOAT16", "2 Bytes • Half float"),
    DataTypeDef("INT", "4 Bytes • 32-bit int"),
    DataTypeDef("LONG", "8 Bytes • 64-bit int"),
    DataTypeDef("FLOAT", "4 Bytes • Single float"),
    DataTypeDef("DOUBLE", "8 Bytes • Double float"),
    DataTypeDef("BIGDOUBLE", "16 Bytes • Mantissa/Exp"),
    DataTypeDef("OBSCURED_INT", "8 Bytes • XOR-Pair Int"),
    DataTypeDef("OBSCURED_FLOAT", "8 Bytes • XOR-Pair Float")
)

fun formatSpeedRateLabel(rate: Double): String {
    val rounded = kotlin.math.round(rate * 100.0) / 100.0
    return if (abs(rounded - rounded.toLong()) < 0.01) {
        "${rounded.toLong()}x"
    } else {
        String.format(Locale.US, "%.2fx", rounded).replace(Regex("0+x$"), "x")
    }
}

@ColorRes
fun speedTierNameAndColorRes(rate: Double): Pair<String, Int> {
    return when {
        rate < 0.95 -> "SLOW-MO" to R.color.rd_accent_blue
        rate <= 1.05 -> "NORMAL" to R.color.rd_accent_emerald
        rate <= 5.5 -> "BOOST" to R.color.rd_accent_emerald
        rate <= 25.0 -> "TURBO" to R.color.rd_accent_cyan
        rate <= 100.0 -> "ULTRA" to R.color.rd_accent_amber
        else -> "HYPER" to R.color.rd_accent_red
    }
}
