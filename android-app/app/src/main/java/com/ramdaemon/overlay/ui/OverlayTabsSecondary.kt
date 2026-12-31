package com.ramdaemon.overlay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round

private val SPEED_PRESET_VALUES = doubleArrayOf(0.1, 1.0, 3.0, 5.0, 10.0, 50.0, 500.0)

private fun speedRateToSliderPos(rate: Double): Float {
    val clamped = rate.coerceIn(0.1, 500.0)
    val minLog = log10(0.1)
    val maxLog = log10(500.0)
    return ((log10(clamped) - minLog) / (maxLog - minLog)).toFloat().coerceIn(0f, 1f)
}

private fun sliderPosToSpeedRate(pos: Float): Double {
    val minLog = log10(0.1)
    val maxLog = log10(500.0)
    val raw = 10.0.pow(minLog + pos.coerceIn(0f, 1f) * (maxLog - minLog))
    for (p in SPEED_PRESET_VALUES) {
        if (abs(raw - p) / p < 0.045) return p
    }
    return when {
        raw < 1.0 -> round(raw * 10.0) / 10.0
        raw < 10.0 -> round(raw * 2.0) / 2.0
        raw < 100.0 -> round(raw)
        else -> (round(raw / 5.0) * 5.0)
    }.coerceIn(0.1, 500.0)
}

@Composable
fun SpeedTabContent(
    state: OverlayUiState,
    callbacks: OverlayMenuCallbacks
) {
    val displayRate = state.speedPreviewRate ?: state.currentSpeedRate
    val displayLabel = formatSpeedRateLabel(displayRate)
    val (tierName, tierColor) = speedTierNameAndColor(displayRate)

    val heroShape = RoundedCornerShape(12.dp)
    val glassShape = RoundedCornerShape(10.dp)
    val heroBrush = Brush.linearGradient(
        listOf(RdColors.SpeedHeroStart, RdColors.SpeedHeroCenter, RdColors.SpeedHeroEnd)
    )
    val activeBrush = Brush.horizontalGradient(listOf(RdColors.SpeedActiveStart, RdColors.SpeedActiveEnd))
    val hyperBrush = Brush.horizontalGradient(listOf(RdColors.SpeedHyperStart, RdColors.SpeedHyperEnd))

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val compactFixed = maxHeight >= 480.dp
        val containerMod = if (compactFixed) {
            Modifier.fillMaxSize()
        } else {
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
        }

        Column(
            modifier = containerMod,
            verticalArrangement = if (compactFixed) Arrangement.SpaceBetween else Arrangement.spacedBy(6.dp)
        ) {
            // Card 1: Hero Speedometer Cockpit
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(heroShape)
                    .background(heroBrush, heroShape)
                    .border(1.5.dp, RdColors.SpeedHeroBorder, heroShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "⚡ TURBO SPEED ENGINE",
                        color = RdColors.AccentCyan,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(RdColors.BadgeEmeraldBg)
                            .padding(horizontal = 7.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = tierName,
                            color = tierColor,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = displayLabel,
                        color = tierColor,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    RdActionButton(
                        text = "↺ Reset 1x",
                        onClick = callbacks::onSpeedReset1x,
                        textColor = RdColors.AccentAmber,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        horizontalPadding = 10.dp,
                        modifier = Modifier.height(28.dp)
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = state.speedTelemetryText,
                    color = RdColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.5.sp,
                    lineHeight = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RdActionButton(
                        text = "⚡ Tiêm nóng Speed Engine",
                        onClick = callbacks::onSpeedEnableWrap,
                        backgroundColor = RdColors.CyanBright,
                        borderColor = null,
                        textColor = RdColors.BgDark,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        enabled = state.speedInjectButtonsEnabled,
                        modifier = Modifier
                            .weight(1.5f)
                            .height(30.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    RdActionButton(
                        text = "↻",
                        onClick = callbacks::onSpeedRefreshStatus,
                        textColor = RdColors.AccentCyan,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        horizontalPadding = 0.dp,
                        modifier = Modifier
                            .width(32.dp)
                            .height(30.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    RdActionButton(
                        text = "Tắt Hook",
                        onClick = callbacks::onSpeedDisableWrap,
                        textColor = RdColors.AccentRed,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        enabled = state.speedInjectButtonsEnabled,
                        modifier = Modifier.height(30.dp)
                    )
                }
            }

            // Card 2: 7 Speed Presets + Log Slider + Custom Input
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(glassShape)
                    .background(RdColors.BgCard, glassShape)
                    .border(1.dp, RdColors.Border, glassShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "MỨC TỐC ĐỘ NHANH (0.1x → 500x)",
                    color = RdColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(5.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    SpeedPresetButton("0.1x", 0.1, state.currentSpeedRate, RdColors.AccentBlue, activeBrush, hyperBrush, 12.sp, Modifier.weight(1f).height(34.dp)) {
                        callbacks.onApplySpeedPreset(0.1)
                    }
                    SpeedPresetButton("1x", 1.0, state.currentSpeedRate, RdColors.TextPrimary, activeBrush, hyperBrush, 12.sp, Modifier.weight(1f).height(34.dp)) {
                        callbacks.onApplySpeedPreset(1.0)
                    }
                    SpeedPresetButton("3x", 3.0, state.currentSpeedRate, RdColors.AccentEmerald, activeBrush, hyperBrush, 12.sp, Modifier.weight(1f).height(34.dp)) {
                        callbacks.onApplySpeedPreset(3.0)
                    }
                    SpeedPresetButton("5x", 5.0, state.currentSpeedRate, RdColors.AccentEmerald, activeBrush, hyperBrush, 12.sp, Modifier.weight(1f).height(34.dp)) {
                        callbacks.onApplySpeedPreset(5.0)
                    }
                }

                Spacer(modifier = Modifier.height(5.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    SpeedPresetButton("10x", 10.0, state.currentSpeedRate, RdColors.AccentCyan, activeBrush, hyperBrush, 13.sp, Modifier.weight(1f).height(36.dp)) {
                        callbacks.onApplySpeedPreset(10.0)
                    }
                    SpeedPresetButton("50x", 50.0, state.currentSpeedRate, RdColors.AccentAmber, activeBrush, hyperBrush, 13.sp, Modifier.weight(1f).height(36.dp)) {
                        callbacks.onApplySpeedPreset(50.0)
                    }
                    SpeedPresetButton("⚡ 500x", 500.0, state.currentSpeedRate, RdColors.AccentRed, activeBrush, hyperBrush, 13.sp, Modifier.weight(1.25f).height(36.dp)) {
                        callbacks.onApplySpeedPreset(500.0)
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RdActionButton(
                        text = "−",
                        onClick = { callbacks.onSpeedStep(-1) },
                        textColor = RdColors.AccentCyan,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        horizontalPadding = 0.dp,
                        modifier = Modifier
                            .width(28.dp)
                            .height(26.dp)
                    )
                    Slider(
                        value = speedRateToSliderPos(displayRate),
                        onValueChange = { pos ->
                            callbacks.onSpeedSliderPreview(sliderPosToSpeedRate(pos))
                        },
                        onValueChangeFinished = {
                            val target = state.speedPreviewRate ?: state.currentSpeedRate
                            callbacks.onSpeedSliderCommit(target)
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = RdColors.CyanBright,
                            activeTrackColor = RdColors.AccentCyan,
                            inactiveTrackColor = RdColors.BorderInput
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp)
                    )
                    RdActionButton(
                        text = "+",
                        onClick = { callbacks.onSpeedStep(+1) },
                        textColor = RdColors.AccentCyan,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        horizontalPadding = 0.dp,
                        modifier = Modifier
                            .width(28.dp)
                            .height(26.dp)
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(32.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RdInputBox(
                        value = state.speedCustomInput,
                        onValueChange = { state.speedCustomInput = it },
                        placeholder = "Tốc độ tùy chỉnh (0.1 - 500)",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isBuiltInActive = state.kbVisible && state.activeKbField == KbFieldId.SPEED_CUSTOM,
                        builtInCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = { callbacks.onOpenBuiltInKeyboard(KbFieldId.SPEED_CUSTOM) },
                        onSystemFocusRequest = callbacks::onRequestSystemKeyboardFocus,
                        onSystemDone = callbacks::onRestoreNoFocus,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        placeholderColor = RdColors.TextSecondary,
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier
                            .weight(1f)
                            .height(32.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    RdActionButton(
                        text = "Áp dụng",
                        onClick = callbacks::onSpeedApplyCustom,
                        backgroundColor = RdColors.TealActive,
                        borderColor = RdColors.TealBorder,
                        textColor = RdColors.AccentCyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        horizontalPadding = 10.dp,
                        modifier = Modifier.height(32.dp)
                    )
                }
            }

            // Card 3: Hold-to-Turbo Quick Speed Button
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(glassShape)
                    .background(RdColors.BgCard, glassShape)
                    .border(1.dp, RdColors.Border, glassShape)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Text(
                    text = "⚡ GIỮ ĐỂ BẬT NHANH SPEED (BUÔNG TAY TỰ VỀ 1X)",
                    color = RdColors.AccentAmber,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(5.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Khi giữ:",
                        color = RdColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    BurstRateButton("50x", 50.0, state.speedBurstRate, RdColors.AccentAmber, hyperBrush, Modifier.weight(1f).height(28.dp)) {
                        callbacks.onSelectBurstRate(50.0)
                    }
                    Spacer(modifier = Modifier.width(5.dp))
                    BurstRateButton("100x", 100.0, state.speedBurstRate, RdColors.AccentCyan, hyperBrush, Modifier.weight(1f).height(28.dp)) {
                        callbacks.onSelectBurstRate(100.0)
                    }
                    Spacer(modifier = Modifier.width(5.dp))
                    BurstRateButton("500x", 500.0, state.speedBurstRate, RdColors.AccentRed, hyperBrush, Modifier.weight(1f).height(28.dp)) {
                        callbacks.onSelectBurstRate(500.0)
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                RdCompactCheckboxRow(
                    checked = state.speedHoldTurbo,
                    onCheckedChange = callbacks::onSpeedHoldTurboToggle,
                    label = "Hiện nút ⚡ cạnh nút nổi (giữ ${formatSpeedRateLabel(state.speedBurstRate)}, buông về 1x)",
                    checkedBoxColor = RdColors.AccentRed,
                    fontSize = 10.sp
                )
            }

            // Card 4: Options & Zero-Restart TimeScale RAM Binding
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(glassShape)
                    .background(RdColors.BgCard, glassShape)
                    .border(1.dp, RdColors.Border, glassShape)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                RdCompactCheckboxRow(
                    checked = state.speedHookSleep,
                    onCheckedChange = callbacks::onSpeedHookSleepToggle,
                    label = "Đồng bộ Sleep/Delay (tăng tốc cả vòng lặp chờ)",
                    checkedBoxColor = RdColors.AccentCyan,
                    fontSize = 10.5.sp
                )
                RdCompactCheckboxRow(
                    checked = state.speedMiniHud,
                    onCheckedChange = callbacks::onSpeedMiniHudToggle,
                    label = "Hiện thanh Mini Speed HUD cạnh nút nổi",
                    checkedBoxColor = RdColors.AccentEmerald,
                    fontSize = 10.5.sp
                )

                HorizontalDivider(
                    color = RdColors.Border,
                    thickness = 1.dp,
                    modifier = Modifier.padding(vertical = 4.dp)
                )

                Text(
                    text = "GẮN Ô NHỚ TIMESCALE (KHÔNG CẦN RESTART GAME)",
                    color = RdColors.TextSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RdInputBox(
                        value = state.speedBindAddrInput,
                        onValueChange = { state.speedBindAddrInput = it },
                        placeholder = "Địa chỉ hex (vd 0x7a123400)",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isBuiltInActive = state.kbVisible && state.activeKbField == KbFieldId.SPEED_BIND_ADDR,
                        builtInCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = { callbacks.onOpenBuiltInKeyboard(KbFieldId.SPEED_BIND_ADDR) },
                        onSystemFocusRequest = callbacks::onRequestSystemKeyboardFocus,
                        onSystemDone = callbacks::onRestoreNoFocus,
                        textColor = RdColors.TextMono,
                        placeholderColor = RdColors.TextSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        horizontalPadding = 8.dp,
                        modifier = Modifier
                            .weight(1f)
                            .height(30.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    RdActionButton(
                        text = "Gắn f32",
                        onClick = callbacks::onSpeedBindAddr,
                        backgroundColor = RdColors.TealActive,
                        borderColor = RdColors.TealBorder,
                        textColor = RdColors.AccentCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        horizontalPadding = 8.dp,
                        modifier = Modifier.height(30.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    RdActionButton(
                        text = "Gỡ",
                        onClick = callbacks::onSpeedUnbindAddr,
                        textColor = RdColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        horizontalPadding = 8.dp,
                        modifier = Modifier.height(30.dp)
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                RdActionButton(
                    text = "Lấy địa chỉ đầu tiên từ tab Editor làm TimeScale",
                    onClick = callbacks::onSpeedBindFromEditor,
                    textColor = RdColors.AccentEmerald,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                )
            }
        }
    }
}

@Composable
private fun SpeedPresetButton(
    label: String,
    presetVal: Double,
    currentRate: Double,
    idleColor: Color,
    activeBrush: Brush,
    hyperBrush: Brush,
    fontSize: androidx.compose.ui.unit.TextUnit,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val isActive = abs(currentRate - presetVal) / max(presetVal, 0.1) < 0.02
    if (isActive) {
        val isHyper = presetVal >= 100.0
        RdGradientButton(
            text = label,
            onClick = onClick,
            brush = if (isHyper) hyperBrush else activeBrush,
            borderColor = if (isHyper) RdColors.SpeedHyperBorder else RdColors.SpeedActiveBorder,
            textColor = if (isHyper) Color.White else RdColors.BgDark,
            fontSize = fontSize,
            modifier = modifier
        )
    } else {
        RdActionButton(
            text = label,
            onClick = onClick,
            backgroundColor = RdColors.SpeedPresetNormalBg,
            borderColor = RdColors.SpeedPresetNormalBorder,
            cornerRadius = 10.dp,
            textColor = idleColor,
            fontSize = fontSize,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            horizontalPadding = 2.dp,
            modifier = modifier
        )
    }
}

@Composable
private fun BurstRateButton(
    label: String,
    rateVal: Double,
    currentBurst: Double,
    idleColor: Color,
    hyperBrush: Brush,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val active = abs(currentBurst - rateVal) < 1.0
    if (active && rateVal >= 500.0) {
        RdGradientButton(
            text = label,
            onClick = onClick,
            brush = hyperBrush,
            borderColor = RdColors.SpeedHyperBorder,
            textColor = Color.White,
            fontSize = 10.5.sp,
            cornerRadius = 8.dp,
            modifier = modifier
        )
    } else {
        RdActionButton(
            text = label,
            onClick = onClick,
            backgroundColor = if (active) RdColors.TealActive else RdColors.BtnSecondaryBg,
            borderColor = if (active) RdColors.TealBorder else RdColors.BtnSecondaryBorder,
            textColor = if (active) RdColors.AccentCyan else idleColor,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            horizontalPadding = 0.dp,
            modifier = modifier
        )
    }
}

@Composable
fun SettingsTabContent(
    state: OverlayUiState,
    callbacks: OverlayMenuCallbacks
) {
    val showEngine = state.showingScanEngineSettings
    val selectedCount = ALL_MEMORY_REGIONS.count { (state.selectedRegionMask and it.mask) != 0 }
    val selectedTotalBytes = ALL_MEMORY_REGIONS
        .filter { (state.selectedRegionMask and it.mask) != 0 }
        .sumOf { state.cachedRegionSizes[it.key] ?: 0L }
    val summaryText = String.format(
        Locale.US,
        "✓ %d • %.2f MB",
        selectedCount,
        selectedTotalBytes / (1024.0 * 1024.0)
    )
    val glassShape = RoundedCornerShape(12.dp)

    Column(modifier = Modifier.fillMaxSize()) {
        // Header Bar: Memory Regions | ✓ 4 • 0.00 MB | ALL | [Scan Engine]
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (showEngine) "Scan Engine" else "Memory Regions",
                color = RdColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold
            )

            if (!showEngine) {
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(RdColors.BadgeEmeraldBg)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = summaryText,
                        color = RdColors.AccentEmerald,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (!showEngine) {
                Text(
                    text = "ALL",
                    color = RdColors.AccentCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable { callbacks.onToggleRegionsAll() }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }

            Row(
                modifier = Modifier
                    .padding(start = 4.dp)
                    .height(28.dp)
                    .clip(glassShape)
                    .background(RdColors.BgCard, glassShape)
                    .border(1.dp, RdColors.Border, glassShape)
                    .clickable { callbacks.onToggleSettingsSubView() }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_sliders_cyan),
                    contentDescription = "Scan Engine",
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (showEngine) "Regions" else "Scan Engine",
                    color = RdColors.TextPrimary,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (!showEngine) {
            // Sub-view A: Memory Regions List
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                for (reg in ALL_MEMORY_REGIONS) {
                    val checked = (state.selectedRegionMask and reg.mask) != 0
                    val szBytes = state.cachedRegionSizes[reg.key] ?: 0L
                    val szText = String.format(Locale.US, "%.2f MB ⌄", szBytes / (1024.0 * 1024.0))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(glassShape)
                            .background(if (checked) RdColors.BgCardSelected else RdColors.BgCard, glassShape)
                            .border(
                                width = if (checked) 1.5.dp else 1.dp,
                                color = if (checked) RdColors.BorderSelected else RdColors.Border,
                                shape = glassShape
                            )
                            .clickable { callbacks.onToggleRegionMask(reg.mask, !checked) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RdCheckSquare(checked = checked)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = reg.label,
                            color = if (checked) RdColors.AccentCyan else RdColors.TextPrimary,
                            fontSize = if (reg.key == "cpp_alloc") 11.5.sp else 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = szText,
                            color = RdColors.TextSecondary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(1.dp))
                RdInputBox(
                    value = state.customRegionFilter,
                    onValueChange = { state.customRegionFilter = it },
                    placeholder = "Custom Filter (vd: libil2cpp.so)",
                    useBuiltInKeyboard = state.useBuiltInKeyboard,
                    isBuiltInActive = state.kbVisible && state.activeKbField == KbFieldId.CUSTOM_REGION_FILTER,
                    builtInCursor = state.kbCursor,
                    onOpenBuiltInKeyboard = { callbacks.onOpenBuiltInKeyboard(KbFieldId.CUSTOM_REGION_FILTER) },
                    onSystemFocusRequest = callbacks::onRequestSystemKeyboardFocus,
                    onSystemDone = callbacks::onRestoreNoFocus,
                    backgroundColor = RdColors.BgCard,
                    cornerRadius = 12.dp,
                    fontSize = 11.5.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                )
            }
        } else {
            // Sub-view B: Scan Engine & Overlay Settings
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "Package Name (tự động lấy PID)",
                    color = RdColors.TextSecondary,
                    fontSize = 11.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RdInputBox(
                        value = state.overlayPackageInput,
                        onValueChange = { state.overlayPackageInput = it },
                        placeholder = "com.example.game",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isBuiltInActive = state.kbVisible && state.activeKbField == KbFieldId.OVERLAY_PACKAGE,
                        builtInCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = { callbacks.onOpenBuiltInKeyboard(KbFieldId.OVERLAY_PACKAGE) },
                        onSystemFocusRequest = callbacks::onRequestSystemKeyboardFocus,
                        onSystemDone = callbacks::onRestoreNoFocus,
                        textColor = RdColors.TextMono,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        horizontalPadding = 8.dp,
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    RdActionButton(
                        text = "Lấy PID",
                        onClick = callbacks::onOverlayAutoPid,
                        backgroundColor = RdColors.CyanBright,
                        borderColor = null,
                        textColor = RdColors.BgDark,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        horizontalPadding = 10.dp,
                        modifier = Modifier.height(38.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                ) {
                    RdInputBox(
                        value = state.overlayPidInput,
                        onValueChange = { state.overlayPidInput = it },
                        placeholder = "PID",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isBuiltInActive = state.kbVisible && state.activeKbField == KbFieldId.OVERLAY_PID,
                        builtInCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = { callbacks.onOpenBuiltInKeyboard(KbFieldId.OVERLAY_PID) },
                        onSystemFocusRequest = callbacks::onRequestSystemKeyboardFocus,
                        onSystemDone = callbacks::onRestoreNoFocus,
                        fontSize = 11.5.sp,
                        keyboardType = KeyboardType.Number,
                        horizontalPadding = 8.dp,
                        modifier = Modifier
                            .weight(0.8f)
                            .height(36.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    RdInputBox(
                        value = state.overlayTokenInput,
                        onValueChange = { state.overlayTokenInput = it },
                        placeholder = "Token",
                        useBuiltInKeyboard = state.useBuiltInKeyboard,
                        isBuiltInActive = state.kbVisible && state.activeKbField == KbFieldId.OVERLAY_TOKEN,
                        builtInCursor = state.kbCursor,
                        onOpenBuiltInKeyboard = { callbacks.onOpenBuiltInKeyboard(KbFieldId.OVERLAY_TOKEN) },
                        onSystemFocusRequest = callbacks::onRequestSystemKeyboardFocus,
                        onSystemDone = callbacks::onRestoreNoFocus,
                        textColor = RdColors.TextMono,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        horizontalPadding = 8.dp,
                        modifier = Modifier
                            .weight(1.5f)
                            .height(36.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                ) {
                    RdActionButton(
                        text = "Ping",
                        onClick = callbacks::onOverlayPing,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    RdActionButton(
                        text = "Start Engine",
                        onClick = callbacks::onDaemonStartRoot,
                        backgroundColor = RdColors.CyanBright,
                        borderColor = null,
                        textColor = RdColors.BgDark,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .weight(1.1f)
                            .height(34.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    RdActionButton(
                        text = "Stop",
                        onClick = callbacks::onDaemonStopRoot,
                        textColor = RdColors.AccentRed,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                RdCompactCheckboxRow(
                    checked = state.antiDetectMenu,
                    onCheckedChange = callbacks::onAntiDetectToggle,
                    label = "Chống phát hiện menu (ẩn Accessibility, cho phép chụp màn hình)",
                    labelColor = RdColors.AccentEmerald,
                    fontSize = 11.sp
                )
                RdCompactCheckboxRow(
                    checked = state.liveAutoRefresh,
                    onCheckedChange = callbacks::onOverlayLiveRefreshToggle,
                    label = "Tự động làm mới giá trị trực tiếp (~500ms)",
                    labelColor = RdColors.AccentCyan,
                    fontSize = 11.sp
                )

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Kích thước nút nổi: ${state.bubbleSizeDp} dp",
                    color = RdColors.TextSecondary,
                    fontSize = 11.sp
                )
                Slider(
                    value = state.bubbleSizeDp.toFloat().coerceIn(44f, 112f),
                    onValueChange = { callbacks.onBubbleSizeChange(it.toInt().coerceIn(44, 112)) },
                    valueRange = 44f..112f,
                    colors = SliderDefaults.colors(
                        thumbColor = RdColors.AccentCyan,
                        activeTrackColor = RdColors.AccentCyan,
                        inactiveTrackColor = RdColors.BorderInput
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Kiểu bàn phím trong menu nổi",
                    color = RdColors.AccentCyan,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { callbacks.onKeyboardModeChange(true) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RdRadioDot(selected = state.useBuiltInKeyboard)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Bàn phím tích hợp trong menu (chặn bàn phím điện thoại)",
                        color = if (state.useBuiltInKeyboard) RdColors.AccentCyan else RdColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { callbacks.onKeyboardModeChange(false) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RdRadioDot(selected = !state.useBuiltInKeyboard)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Bàn phím điện thoại (IME hệ thống)",
                        color = if (!state.useBuiltInKeyboard) RdColors.AccentCyan else RdColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                RdActionButton(
                    text = "Tắt hoàn toàn Service Nút Nổi",
                    onClick = callbacks::onCloseService,
                    textColor = RdColors.AccentRed,
                    fontSize = 11.5.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}
