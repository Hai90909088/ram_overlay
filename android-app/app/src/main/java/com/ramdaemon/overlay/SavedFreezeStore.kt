package com.ramdaemon.overlay

import android.content.Context

data class SavedFreezeSignature(
    val lastAddrHex: String = "",
    val typeName: String = "",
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
    val hasStatic: Boolean get() = false
    val hasPattern: Boolean get() = false
    val hasCore: Boolean get() = false
}

object SavedFreezeStore {
    fun parseHexAddr(hex: String): Long? = null
    fun formatHexAddr(addr: Long): String = ""
    fun byteSizeForType(typeName: String): Int = 4
    fun load(context: Context, packageName: String): List<SavedFreezeSignature> = emptyList()
    fun saveAll(context: Context, packageName: String, items: List<SavedFreezeSignature>) {}
    fun clear(context: Context, packageName: String) {}
    fun linkSiblings(rawItems: List<SavedFreezeSignature>): List<SavedFreezeSignature> = rawItems
    fun parseCaptureOutput(output: String, addrHex: String, typeName: String, valueStr: String, allowWeak: Boolean = false): SavedFreezeSignature? = null
    fun parseLiveValue(output: String): String? = null
    fun parseResolveAddresses(output: String): Pair<String, List<String>> = "none" to emptyList()
}
