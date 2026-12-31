package com.ramdaemon.overlay

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import com.ramdaemon.overlay.databinding.OverlayMenuBinding
import java.util.Locale

private enum class KbKeyStyle { NORMAL, CYAN_ACCENT, CLEAR, CONFIRM }

private data class KbKeySpec(
    val label: String,
    val action: String = label,
    val weight: Float = 1f,
    val style: KbKeyStyle = KbKeyStyle.NORMAL
)

class OverlayKeyboardHelper(
    private val context: Context,
    private val binding: OverlayMenuBinding,
    private val onRequestSystemFocus: () -> Unit,
    private val onRestoreNoFocus: () -> Unit,
    private val onProcessSearchChanged: (String) -> Unit
) {
    var kbVisible: Boolean = false
        private set
    var activeField: KbFieldId? = null
        private set
    var kbMode: KbMode = KbMode.NUM
        private set
    var kbShiftEnabled: Boolean = false
        private set
    var kbCursor: Int = 0
        private set

    private var useBuiltInKeyboard: Boolean = true
    private var suppressWatchers: Boolean = false

    private val fieldViews: Map<KbFieldId, EditText> = mapOf(
        KbFieldId.PROCESS_SEARCH to binding.etProcessSearch,
        KbFieldId.SCAN_VALUE to binding.etScanValue,
        KbFieldId.SPEED_CUSTOM to binding.etSpeedCustom,
        KbFieldId.SPEED_BIND_ADDR to binding.etSpeedBindAddr,
        KbFieldId.CUSTOM_REGION_FILTER to binding.etCustomRegionFilter,
        KbFieldId.OVERLAY_PACKAGE to binding.etOverlayPackage,
        KbFieldId.OVERLAY_PID to binding.etOverlayPid,
        KbFieldId.OVERLAY_TOKEN to binding.etOverlayToken,
        KbFieldId.SHEET_NEW_VALUE to binding.etSheetNewValue,
        KbFieldId.BATCH_EDIT_VALUE to binding.etBatchEditVal
    )

    fun bind() {
        fieldViews.forEach { (fieldId, editText) ->
            editText.setOnClickListener {
                if (useBuiltInKeyboard) {
                    open(fieldId)
                } else {
                    onRequestSystemFocus()
                }
            }
            editText.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    if (useBuiltInKeyboard) {
                        open(fieldId)
                    } else {
                        onRequestSystemFocus()
                    }
                }
            }
            editText.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_GO
                ) {
                    onRestoreNoFocus()
                }
                false
            }
        }

        binding.etProcessSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!suppressWatchers) {
                    onProcessSearchChanged(s?.toString().orEmpty())
                }
            }
        })

        binding.btnKbCursorLeft.setOnClickListener { moveCursor(-1) }
        binding.btnKbCursorRight.setOnClickListener { moveCursor(1) }
        binding.btnKbModeAbc.setOnClickListener {
            kbMode = KbMode.ABC
            renderKeyboard()
        }
        binding.btnKbModeNum.setOnClickListener {
            kbMode = KbMode.NUM
            renderKeyboard()
        }
        binding.btnKbModeHex.setOnClickListener {
            kbMode = KbMode.HEX
            renderKeyboard()
        }
        binding.btnKbHide.setOnClickListener { hide() }
    }

    fun applyKeyboardMode(useBuiltIn: Boolean) {
        useBuiltInKeyboard = useBuiltIn
        fieldViews.values.forEach { et ->
            if (useBuiltIn) {
                et.showSoftInputOnFocus = false
                et.isFocusable = false
                et.isFocusableInTouchMode = false
                et.isCursorVisible = false
            } else {
                et.isFocusable = true
                et.isFocusableInTouchMode = true
                et.showSoftInputOnFocus = true
                et.isCursorVisible = true
            }
        }
        if (!useBuiltIn) {
            hide()
        } else {
            updateActiveFieldHighlights()
        }
    }

    fun setFieldTextProgrammatically(field: KbFieldId, value: String) {
        val et = fieldViews[field] ?: return
        suppressWatchers = true
        if (et.text?.toString() != value) {
            et.setText(value)
        }
        suppressWatchers = false
        if (field == KbFieldId.PROCESS_SEARCH) {
            onProcessSearchChanged(value)
        }
        if (kbVisible && activeField == field) {
            kbCursor = kbCursor.coerceIn(0, value.length)
            updatePreviewText()
        }
    }

    fun getFieldText(field: KbFieldId): String {
        return fieldViews[field]?.text?.toString().orEmpty()
    }

    fun open(field: KbFieldId) {
        onRestoreNoFocus()
        val switchingTarget = activeField != field
        activeField = field
        if (switchingTarget || !kbVisible) {
            kbMode = preferredModeForField(field)
            kbShiftEnabled = false
        }
        val text = getFieldText(field)
        if (switchingTarget || kbCursor < 0 || kbCursor > text.length) {
            kbCursor = text.length
        }
        kbVisible = true
        binding.builtInKeyboardOverlay.visibility = View.VISIBLE
        updateActiveFieldHighlights()
        renderKeyboard()
    }

    fun hide() {
        kbVisible = false
        activeField = null
        binding.builtInKeyboardOverlay.visibility = View.GONE
        updateActiveFieldHighlights()
    }

    private fun preferredModeForField(field: KbFieldId): KbMode {
        return when (field) {
            KbFieldId.OVERLAY_TOKEN, KbFieldId.SPEED_BIND_ADDR -> KbMode.HEX
            KbFieldId.PROCESS_SEARCH, KbFieldId.OVERLAY_PACKAGE, KbFieldId.CUSTOM_REGION_FILTER -> KbMode.ABC
            else -> KbMode.NUM
        }
    }

    private fun moveCursor(delta: Int) {
        val field = activeField ?: return
        val len = getFieldText(field).length
        val current = kbCursor.coerceIn(0, len)
        kbCursor = (current + delta).coerceIn(0, len)
        updatePreviewText()
    }

    private fun handleKeyAction(action: String) {
        val field = activeField ?: return
        val cur = getFieldText(field)
        val cursor = kbCursor.coerceIn(0, cur.length)

        when (action) {
            "SHIFT" -> {
                kbShiftEnabled = !kbShiftEnabled
                renderKeyRows()
                return
            }
            "CLR" -> {
                kbCursor = 0
                setFieldTextProgrammatically(field, "")
            }
            "BACKSPACE" -> {
                if (cursor > 0) {
                    val next = cur.removeRange(cursor - 1, cursor)
                    kbCursor = cursor - 1
                    setFieldTextProgrammatically(field, next)
                }
            }
            "SIGN" -> {
                if (cur.startsWith("-")) {
                    kbCursor = (cursor - 1).coerceAtLeast(0)
                    setFieldTextProgrammatically(field, cur.substring(1))
                } else {
                    kbCursor = (cursor + 1).coerceAtMost(cur.length + 1)
                    setFieldTextProgrammatically(field, "-$cur")
                }
            }
            "ENTER", "OK" -> {
                hide()
                return
            }
            "SPACE" -> {
                val next = cur.substring(0, cursor) + " " + cur.substring(cursor)
                kbCursor = cursor + 1
                setFieldTextProgrammatically(field, next)
            }
            else -> {
                val next = cur.substring(0, cursor) + action + cur.substring(cursor)
                kbCursor = cursor + action.length
                setFieldTextProgrammatically(field, next)
            }
        }
    }

    private fun updateActiveFieldHighlights() {
        val active = if (kbVisible) activeField else null
        fieldViews.forEach { (fieldId, et) ->
            if (fieldId == KbFieldId.PROCESS_SEARCH) return@forEach
            val bgRes = when {
                active == fieldId -> R.drawable.bg_input_active
                fieldId == KbFieldId.CUSTOM_REGION_FILTER -> R.drawable.bg_card_glass
                else -> R.drawable.bg_input
            }
            et.setBackgroundResource(bgRes)
        }
    }

    private fun updatePreviewText() {
        val field = activeField
        val targetText = if (field != null) getFieldText(field) else ""
        val safeCursor = kbCursor.coerceIn(0, targetText.length)
        val ssb = SpannableStringBuilder()
        ssb.append(targetText.substring(0, safeCursor))
        val pipeStart = ssb.length
        ssb.append("|")
        ssb.setSpan(
            ForegroundColorSpan(ContextCompat.getColor(context, R.color.rd_accent_cyan)),
            pipeStart,
            pipeStart + 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        ssb.setSpan(
            StyleSpan(Typeface.BOLD),
            pipeStart,
            pipeStart + 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        ssb.append(targetText.substring(safeCursor))
        binding.tvKbPreview.text = ssb
    }

    private fun renderKeyboard() {
        updatePreviewText()
        updateModeChip(binding.btnKbModeAbc, kbMode == KbMode.ABC)
        updateModeChip(binding.btnKbModeNum, kbMode == KbMode.NUM)
        updateModeChip(binding.btnKbModeHex, kbMode == KbMode.HEX)
        renderKeyRows()
    }

    private fun updateModeChip(btn: AppCompatButton, active: Boolean) {
        btn.setBackgroundResource(if (active) R.drawable.bg_card_selected else R.drawable.bg_button_secondary)
        btn.setTextColor(
            ContextCompat.getColor(
                context,
                if (active) R.color.rd_accent_cyan else R.color.rd_text_secondary
            )
        )
    }

    private fun renderKeyRows() {
        val container = binding.kbKeysContainer
        container.removeAllViews()
        val density = context.resources.displayMetrics.density
        val keyHeightPx = ((if (kbMode == KbMode.ABC) 34 else 38) * density).toInt()
        val gapPx = (4 * density).toInt()

        val rows = buildKeyRows()
        rows.forEachIndexed { rowIdx, row ->
            val rowLayout = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIdx > 0) topMargin = gapPx
                }
            }
            row.forEachIndexed { keyIdx, spec ->
                val btn = AppCompatButton(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, keyHeightPx, spec.weight).apply {
                        if (keyIdx > 0) marginStart = gapPx
                    }
                    minWidth = 0
                    minHeight = 0
                    setPadding(0, 0, 0, 0)
                    isAllCaps = false
                    maxLines = 1
                    text = spec.label
                    setBackgroundResource(
                        when (spec.style) {
                            KbKeyStyle.NORMAL -> R.drawable.bg_kb_key_normal
                            KbKeyStyle.CYAN_ACCENT -> R.drawable.bg_kb_key_cyan
                            KbKeyStyle.CLEAR -> R.drawable.bg_kb_key_clear
                            KbKeyStyle.CONFIRM -> R.drawable.bg_kb_key_confirm
                        }
                    )
                    val textColorRes = when (spec.style) {
                        KbKeyStyle.NORMAL -> R.color.rd_text_primary
                        KbKeyStyle.CYAN_ACCENT -> R.color.rd_accent_cyan
                        KbKeyStyle.CLEAR -> R.color.rd_accent_red
                        KbKeyStyle.CONFIRM -> R.color.rd_bg_dark
                    }
                    setTextColor(ContextCompat.getColor(context, textColorRes))
                    textSize = when {
                        spec.label == "SPACE" || spec.label == "CLR" -> 10.5f
                        kbMode == KbMode.ABC && spec.label.length == 1 -> 13f
                        else -> 14f
                    }
                    setTypeface(
                        typeface,
                        if (spec.style == KbKeyStyle.CONFIRM || spec.style == KbKeyStyle.CYAN_ACCENT) {
                            Typeface.BOLD
                        } else {
                            Typeface.NORMAL
                        }
                    )
                    setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        handleKeyAction(spec.action)
                    }
                }
                rowLayout.addView(btn)
            }
            container.addView(rowLayout)
        }
    }

    private fun buildKeyRows(): List<List<KbKeySpec>> {
        return when (kbMode) {
            KbMode.ABC -> {
                fun ch(lower: String): KbKeySpec {
                    val v = if (kbShiftEnabled) lower.uppercase(Locale.US) else lower
                    return KbKeySpec(v, v)
                }
                listOf(
                    listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { KbKeySpec(it) },
                    listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map(::ch),
                    listOf("a", "s", "d", "f", "g", "h", "j", "k", "l").map(::ch) + listOf(
                        KbKeySpec("["),
                        KbKeySpec("]")
                    ),
                    listOf(
                        KbKeySpec(
                            "⇧",
                            "SHIFT",
                            1.15f,
                            if (kbShiftEnabled) KbKeyStyle.CYAN_ACCENT else KbKeyStyle.NORMAL
                        )
                    ) + listOf("z", "x", "c", "v", "b", "n", "m").map(::ch) + listOf(
                        KbKeySpec("-"),
                        KbKeySpec("="),
                        KbKeySpec("/"),
                        KbKeySpec("←", "BACKSPACE", 1.15f)
                    ),
                    listOf(
                        KbKeySpec("0x", "0x", 1.0f, KbKeyStyle.CYAN_ACCENT),
                        KbKeySpec("CLR", "CLR", 1.15f, KbKeyStyle.CLEAR),
                        KbKeySpec("~", "~", 0.85f),
                        KbKeySpec("SPACE", "SPACE", 2.4f),
                        KbKeySpec("\"", "\"", 0.8f),
                        KbKeySpec(":", ":", 0.8f),
                        KbKeySpec(";", ";", 0.8f),
                        KbKeySpec(",", ",", 0.8f),
                        KbKeySpec(".", ".", 0.8f),
                        KbKeySpec("↵", "ENTER", 1.05f),
                        KbKeySpec("✓", "OK", 1.35f, KbKeyStyle.CONFIRM)
                    )
                )
            }
            KbMode.HEX -> listOf(
                listOf(
                    KbKeySpec("A", "A", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("B", "B", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("C", "C", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("["),
                    KbKeySpec("✕", "CLR", 1f, KbKeyStyle.CLEAR)
                ),
                listOf(
                    KbKeySpec("D", "D", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("E", "E", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("F", "F", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("]"),
                    KbKeySpec("←", "BACKSPACE")
                ),
                listOf(
                    KbKeySpec("1"),
                    KbKeySpec("2"),
                    KbKeySpec("3"),
                    KbKeySpec(";"),
                    KbKeySpec(":")
                ),
                listOf(
                    KbKeySpec("4"),
                    KbKeySpec("5"),
                    KbKeySpec("6"),
                    KbKeySpec("-"),
                    KbKeySpec("*")
                ),
                listOf(
                    KbKeySpec("7"),
                    KbKeySpec("8"),
                    KbKeySpec("9"),
                    KbKeySpec("0x", "0x", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("+")
                ),
                listOf(
                    KbKeySpec("~"),
                    KbKeySpec("0"),
                    KbKeySpec("%"),
                    KbKeySpec("."),
                    KbKeySpec(","),
                    KbKeySpec("?"),
                    KbKeySpec("✓", "OK", 1.35f, KbKeyStyle.CONFIRM)
                )
            )
            KbMode.NUM -> listOf(
                listOf(
                    KbKeySpec("1"),
                    KbKeySpec("2"),
                    KbKeySpec("3"),
                    KbKeySpec("-"),
                    KbKeySpec("✕", "CLR", 1f, KbKeyStyle.CLEAR)
                ),
                listOf(
                    KbKeySpec("4"),
                    KbKeySpec("5"),
                    KbKeySpec("6"),
                    KbKeySpec("+/-", "SIGN", 1f, KbKeyStyle.CYAN_ACCENT),
                    KbKeySpec("←", "BACKSPACE")
                ),
                listOf(
                    KbKeySpec("7"),
                    KbKeySpec("8"),
                    KbKeySpec("9"),
                    KbKeySpec(";"),
                    KbKeySpec(":")
                ),
                listOf(
                    KbKeySpec("."),
                    KbKeySpec("0"),
                    KbKeySpec(","),
                    KbKeySpec("e"),
                    KbKeySpec("✓", "OK", 1f, KbKeyStyle.CONFIRM)
                )
            )
        }
    }
}
