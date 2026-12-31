package com.ramdaemon.overlay.ui

import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ramdaemon.overlay.R
import kotlin.math.abs

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun OverlayBubbleContent(
    state: OverlayUiState,
    onBubbleDragStart: () -> Unit,
    onBubbleDragDelta: (dx: Int, dy: Int) -> Unit,
    onBubbleDragEnd: (moved: Boolean) -> Unit,
    onBubbleTap: () -> Unit,
    onMiniSpeedDown: () -> Unit,
    onMiniSpeedUp: () -> Unit,
    onMiniSpeedReset: () -> Unit,
    onMiniSpeedOpenTab: () -> Unit,
    onHoldTurboStart: () -> Unit,
    onHoldTurboStop: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val touchSlop = remember(context) { ViewConfiguration.get(context).scaledTouchSlop }

    // Mutable drag tracker stored outside composition to avoid recomposition during drag
    val dragState = remember {
        object {
            var initialRawX = 0f
            var initialRawY = 0f
            var moved = false
        }
    }

    val bubbleSize = state.bubbleSizeDp.coerceIn(44, 112)
    val logoSize = (bubbleSize * 0.68f).dp
    val dotSize = (bubbleSize * 0.20f).coerceAtLeast(8f).dp

    val rateLabel = formatSpeedRateLabel(state.currentSpeedRate)
    val (_, tierColor) = speedTierNameAndColor(state.currentSpeedRate)
    val showSpeedBadge = abs(state.currentSpeedRate - 1.0) > 0.01

    val dotFillColor = when (state.isConnected) {
        true -> RdColors.AccentEmerald
        false -> RdColors.AccentAmber
        null -> RdColors.BubbleBg
    }

    Row(
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Central floating orb
        Box(
            modifier = Modifier
                .size(bubbleSize.dp)
                .shadow(8.dp, CircleShape)
                .clip(CircleShape)
                .background(RdColors.BubbleBg, CircleShape)
                .border(2.dp, RdColors.AccentCyan, CircleShape)
                .pointerInteropFilter { event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            dragState.initialRawX = event.rawX
                            dragState.initialRawY = event.rawY
                            dragState.moved = false
                            onBubbleDragStart()
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = (event.rawX - dragState.initialRawX).toInt()
                            val dy = (event.rawY - dragState.initialRawY).toInt()
                            if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                                dragState.moved = true
                            }
                            if (dragState.moved) {
                                onBubbleDragDelta(dx, dy)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            val wasMoved = dragState.moved
                            onBubbleDragEnd(wasMoved)
                            if (!wasMoved) {
                                onBubbleTap()
                            }
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            onBubbleDragEnd(dragState.moved)
                            true
                        }
                        else -> false
                    }
                }
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_rd_logo),
                contentDescription = "RamDaemon Overlay",
                modifier = Modifier
                    .size(logoSize)
                    .align(Alignment.Center)
            )

            if (showSpeedBadge) {
                val badgeShape = RoundedCornerShape(10.dp)
                val isHyper = state.currentSpeedRate >= 100.0
                val badgeBrush = if (isHyper) {
                    Brush.horizontalGradient(listOf(RdColors.SpeedHyperStart, RdColors.SpeedHyperEnd))
                } else {
                    Brush.horizontalGradient(listOf(RdColors.SpeedActiveStart, RdColors.SpeedActiveEnd))
                }
                val badgeBorder = if (isHyper) RdColors.SpeedHyperBorder else RdColors.SpeedActiveBorder
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 2.dp)
                        .clip(badgeShape)
                        .background(badgeBrush, badgeShape)
                        .border(1.dp, badgeBorder, badgeShape)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = rateLabel,
                        color = if (isHyper) Color.White else RdColors.BgDark,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .size(dotSize)
                    .clip(CircleShape)
                    .background(dotFillColor, CircleShape)
                    .border(1.5.dp, RdColors.AccentCyan, CircleShape)
            )
        }

        // Mini Speed HUD
        if (state.speedMiniHud) {
            Spacer(modifier = Modifier.width(6.dp))
            val miniShape = RoundedCornerShape(18.dp)
            Row(
                modifier = Modifier
                    .height(36.dp)
                    .shadow(8.dp, miniShape)
                    .clip(miniShape)
                    .background(RdColors.SpeedMiniHudBg, miniShape)
                    .border(1.2.dp, RdColors.SpeedMiniHudBorder, miniShape)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clickable(onClick = onMiniSpeedDown),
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
                        .defaultMinSize(minWidth = 40.dp)
                        .clickable(onClick = onMiniSpeedOpenTab)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = rateLabel,
                        color = tierColor,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clickable(onClick = onMiniSpeedUp),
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
                        .width(26.dp)
                        .height(28.dp)
                        .clickable(onClick = onMiniSpeedReset),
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

        // Hold-to-Turbo button
        if (state.speedHoldTurbo) {
            Spacer(modifier = Modifier.width(6.dp))
            val jumpShape = RoundedCornerShape(18.dp)
            val activeShape = RoundedCornerShape(10.dp)
            val hyperBrush = Brush.horizontalGradient(listOf(RdColors.SpeedHyperStart, RdColors.SpeedHyperEnd))
            Row(
                modifier = Modifier
                    .height(36.dp)
                    .shadow(8.dp, jumpShape)
                    .clip(jumpShape)
                    .background(RdColors.SpeedJumpHudBg, jumpShape)
                    .border(1.2.dp, RdColors.SpeedJumpHudBorder, jumpShape)
                    .padding(horizontal = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .height(28.dp)
                        .defaultMinSize(minWidth = 32.dp)
                        .then(
                            if (state.isHoldTurboActive) {
                                Modifier
                                    .clip(activeShape)
                                    .background(hyperBrush, activeShape)
                                    .border(1.dp, RdColors.SpeedHyperBorder, activeShape)
                            } else {
                                Modifier
                            }
                        )
                        .pointerInteropFilter { event ->
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    onHoldTurboStart()
                                    true
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    onHoldTurboStop()
                                    true
                                }
                                else -> true
                            }
                        }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (state.isHoldTurboActive) formatSpeedRateLabel(state.speedBurstRate) else "⚡",
                        color = if (state.isHoldTurboActive) Color.White else RdColors.AccentRed,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
