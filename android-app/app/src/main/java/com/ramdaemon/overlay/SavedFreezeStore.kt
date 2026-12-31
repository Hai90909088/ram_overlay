package com.ramdaemon.overlay

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class SavedFreezeSignature(
    val addrHex: String = "",
    val typeName: String = "i32",
    val valueStr: String = "",
    val regMaskHex: String = "0x0",
    val libName: String = "-",
    val libOffsetHex: String = "0x0",
    val targetOff: Int = 0,
    val align: Int = 1,
    val pattern: String = "-",
    val coreTargetOff: Int = 0,
    val corePattern: String = "-",
    val capturedLiveVal: String = "-",
    val anchorIdx: Int = -1,
    val relDelta: Long = 0L,
    val twinAnchorIdx: Int = -1
) {
    val hasStatic: Boolean get() = libName.isNotBlank() && libName != "-"
    val hasPattern: Boolean get() = pattern.isNotBlank() && pattern != "-"
    val hasCore: Boolean get() = corePattern.isNotBlank() && corePattern != "-"
}

object SavedFreezeStore {
    private const val PREFS_NAME = "ramdaemon_saved_freezes"

    fun parseHexAddr(hex: String): Long? {
        return try {
            val clean = hex.trim().removePrefix("0x").removePrefix("0X")
            clean.toLong(16)
        } catch (e: Exception) {
            null
        }
    }

    fun formatHexAddr(addr: Long): String {
        return "0x" + java.lang.Long.toHexString(addr)
    }

    fun byteSizeForType(typeName: String): Int {
        return when (typeName.lowercase()) {
            "i8", "u8" -> 1
            "i16", "u16", "f16" -> 2
            "i32", "u32", "f32" -> 4
            "i64", "u64", "f64" -> 8
            "obs_i32", "obs_f32" -> 8
            else -> 4
        }
    }

    fun load(context: Context, packageName: String): List<SavedFreezeSignature> {
        if (packageName.isBlank()) return emptyList()
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val jsonStr = prefs.getString(packageName, null) ?: return emptyList()
            val arr = JSONArray(jsonStr)
            val list = mutableListOf<SavedFreezeSignature>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    SavedFreezeSignature(
                        addrHex = obj.optString("addrHex", ""),
                        typeName = obj.optString("typeName", "i32"),
                        valueStr = obj.optString("valueStr", ""),
                        regMaskHex = obj.optString("regMaskHex", "0x0"),
                        libName = obj.optString("libName", "-"),
                        libOffsetHex = obj.optString("libOffsetHex", "0x0"),
                        targetOff = obj.optInt("targetOff", 0),
                        align = obj.optInt("align", 1),
                        pattern = obj.optString("pattern", "-"),
                        coreTargetOff = obj.optInt("coreTargetOff", 0),
                        corePattern = obj.optString("corePattern", "-"),
                        capturedLiveVal = obj.optString("capturedLiveVal", "-"),
                        anchorIdx = obj.optInt("anchorIdx", -1),
                        relDelta = obj.optLong("relDelta", 0L),
                        twinAnchorIdx = obj.optInt("twinAnchorIdx", -1)
                    )
                )
            }
            return list
        } catch (e: Exception) {
            return emptyList()
        }
    }

    fun saveAll(context: Context, packageName: String, items: List<SavedFreezeSignature>) {
        if (packageName.isBlank()) return
        try {
            val arr = JSONArray()
            for (item in items) {
                val obj = JSONObject().apply {
                    put("addrHex", item.addrHex)
                    put("typeName", item.typeName)
                    put("valueStr", item.valueStr)
                    put("regMaskHex", item.regMaskHex)
                    put("libName", item.libName)
                    put("libOffsetHex", item.libOffsetHex)
                    put("targetOff", item.targetOff)
                    put("align", item.align)
                    put("pattern", item.pattern)
                    put("coreTargetOff", item.coreTargetOff)
                    put("corePattern", item.corePattern)
                    put("capturedLiveVal", item.capturedLiveVal)
                    put("anchorIdx", item.anchorIdx)
                    put("relDelta", item.relDelta)
                    put("twinAnchorIdx", item.twinAnchorIdx)
                }
                arr.put(obj)
            }
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(packageName, arr.toString()).apply()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun clear(context: Context, packageName: String) {
        if (packageName.isBlank()) return
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().remove(packageName).apply()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun linkSiblings(rawItems: List<SavedFreezeSignature>): List<SavedFreezeSignature> = rawItems

    fun parseCaptureOutput(
        output: String,
        addrHex: String,
        typeName: String,
        valueStr: String,
        allowWeak: Boolean = false
    ): SavedFreezeSignature? {
        return SavedFreezeSignature(
            addrHex = addrHex,
            typeName = typeName,
            valueStr = valueStr
        )
    }

    fun parseLiveValue(output: String): String? {
        return output.trim().ifBlank { null }
    }

    fun parseResolveAddresses(output: String): Pair<String, List<String>> {
        return "none" to emptyList()
    }
}
