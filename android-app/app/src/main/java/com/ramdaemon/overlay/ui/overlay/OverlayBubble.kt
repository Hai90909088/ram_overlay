package com.ramdaemon.overlay.ui.overlay

import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.R
import com.ramdaemon.overlay.formatSpeedRateLabel
import com.ramdaemon.overlay.ui.theme.JetBrainsMonoFontFamily
import com.ramdaemon.overlay.ui.theme.RdColors
import com.ramdaemon.overlay.ui.theme.speedTierInfo
import kotlin.math.abs

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun OverlayBubbleContent(
    state: OverlayUiState,
    onOrbDown: (Float, Float) -> Unit,
    onOrbMove: (Float, Float) -> Unit,
    onOrbUp: () -> Unit,
    onStepSpeedDown: () -> Unit,
    onStepSpeedUp: () -> Unit,
    onResetSpeed1x: () -> Unit,
    onOpenSpeedTab: () -> Unit,
    onStartHoldTurbo: () -> Unit,
    onStopHoldTurbo: () -> Unit
) {
    val view = LocalView.current
    val bubbleDp = state.bubbleSizeDp.coerceIn(44, 112)
    val dotDp = (bubbleDp * 0.20f).coerceAtLeast(8f).dp
    val rateLabel = formatSpeedRateLabel(state.currentSpeedRate)
    val (_, tierColor) = speedTierInfo(state.currentSpeedRate)
    val showSpeedBadge = abs(state.currentSpeedRate - 1.0) > 0.01

    Row(
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Central Floating Orb
        Box(
            modifier = Modifier
                .size(bubbleDp.dp)
                .clip(CircleShape)
                .background(RdColors.BubbleBg)
                .border(2.dp, RdColors.AccentCyan, CircleShape)
                .pointerInteropFilter { event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            onOrbDown(event.rawX, event.rawY)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            onOrbMove(event.rawX, event.rawY)
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            onOrbUp()
                            true
                        }
                        else -> false
                    }
                }
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_rd_logo),
                contentDescription = stringResource(id = R.string.app_name),
                modifier = Modifier
                    .size((bubbleDp * 0.68f).dp)
                    .align(Alignment.Center)
            )

            if (showSpeedBadge) {
                val isHyper = state.currentSpeedRate >= 100.0
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 2.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isHyper) RdColors.AccentRed else RdColors.AccentCyan)
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = rateLabel,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isHyper) Color.White else RdColors.BgDark
                    )
                }
            }

            val dotColor = when (state.isConnected) {
                true -> RdColors.AccentEmerald
                false -> RdColors.AccentAmber
                null -> RdColors.AccentCyan
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .size(dotDp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .border(1.5.dp, RdColors.BgDark, CircleShape)
            )
        }

        // Mini Speed HUD next to bubble
        if (state.speedMiniHud) {
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = RdColors.BubbleBg,
                border = BorderStroke(1.dp, RdColors.TealBorder),
                shadowElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier
                        .height(36.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onStepSpeedDown),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "◀",
                            color = RdColors.AccentCyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .widthIn(min = 40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onOpenSpeedTab)
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = rateLabel,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = tierColor
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onStepSpeedUp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "▶",
                            color = RdColors.AccentCyan,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .widthIn(min = 26.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onResetSpeed1x)
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "1x",
                            color = RdColors.AccentAmber,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Hold-to-Turbo button next to bubble
        if (state.speedHoldTurbo) {
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (state.isHoldTurboActive) RdColors.AccentRed else RdColors.BubbleBg,
                border = BorderStroke(
                    1.dp,
                    if (state.isHoldTurboActive) RdColors.AccentAmber else RdColors.AccentRed.copy(alpha = 0.7f)
                ),
                shadowElevation = 6.dp
            ) {
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .widthIn(min = 38.dp)
                        .pointerInteropFilter { event ->
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    onStartHoldTurbo()
                                    true
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    onStopHoldTurbo()
                                    true
                                }
                                else -> true
                            }
                        }
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (state.isHoldTurboActive) formatSpeedRateLabel(state.speedBurstRate) else "⚡",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (state.isHoldTurboActive) Color.White else RdColors.AccentRed
                    )
                }
            }
        }
    }
}
