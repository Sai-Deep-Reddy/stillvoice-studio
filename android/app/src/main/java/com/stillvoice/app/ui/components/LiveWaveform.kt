package com.stillvoice.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.stillvoice.app.ui.theme.StillVoiceTheme
import com.stillvoice.app.ui.util.WaveformVisual
import kotlin.math.max

private val HEADROOM_GUIDES = floatArrayOf(0.24f, 0.39f)

/**
 * High-FPS scrolling studio bar waveform for live capture.
 * Uses perceptual dBFS-scaled bars, cached background gradient, and zero per-bar object allocations.
 */
@Composable
fun LiveWaveform(
    amplitudes: List<Float>,
    isRecording: Boolean,
    isPaused: Boolean,
    isClipping: Boolean = false,
    modifier: Modifier = Modifier,
    height: Dp = 168.dp,
    activeColor: Color = StillVoiceTheme.colors.brass,
    idleColor: Color = StillVoiceTheme.colors.border,
) {
    val colors = StillVoiceTheme.colors
    val shape = RoundedCornerShape(18.dp)
    val barBaseColor = when {
        isClipping -> colors.ember
        isRecording && !isPaused -> activeColor
        isPaused -> colors.brass.copy(alpha = 0.55f)
        else -> idleColor
    }
    val bgBrush = remember(colors.surfaceCard, colors.surfaceElevated, colors.isDark) {
        Brush.verticalGradient(
            colors = listOf(
                colors.surfaceCard,
                colors.surfaceElevated.copy(alpha = if (colors.isDark) 0.55f else 0.7f),
                colors.surfaceCard,
            ),
        )
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(bgBrush)
            .border(
                width = 1.dp,
                color = if (isClipping) colors.ember.copy(alpha = 0.75f) else colors.border,
                shape = shape,
            ),
    ) {
        val w = size.width
        val h = size.height
        val centerY = h / 2f
        val horizontalPad = 16.dp.toPx()
        val usableW = (w - horizontalPad * 2f).coerceAtLeast(1f)

        // Subtle studio center rule
        drawLine(
            color = colors.border.copy(alpha = 0.75f),
            start = Offset(horizontalPad, centerY),
            end = Offset(w - horizontalPad, centerY),
            strokeWidth = 1.dp.toPx(),
        )

        // Hairline headroom guides (-6 dB / -18 dB visual reference)
        for (frac in HEADROOM_GUIDES) {
            val offset = h * frac
            drawLine(
                color = colors.borderSubtle.copy(alpha = 0.85f),
                start = Offset(horizontalPad, centerY - offset),
                end = Offset(w - horizontalPad, centerY - offset),
                strokeWidth = 0.65.dp.toPx(),
            )
            drawLine(
                color = colors.borderSubtle.copy(alpha = 0.85f),
                start = Offset(horizontalPad, centerY + offset),
                end = Offset(w - horizontalPad, centerY + offset),
                strokeWidth = 0.65.dp.toPx(),
            )
        }

        // Subtle vertical quarter ticks
        for (t in 1..3) {
            val tx = horizontalPad + usableW * (t / 4f)
            drawLine(
                color = colors.borderSubtle.copy(alpha = 0.55f),
                start = Offset(tx, 10.dp.toPx()),
                end = Offset(tx, h - 10.dp.toPx()),
                strokeWidth = 0.5.dp.toPx(),
            )
        }

        val maxBars = 68
        val gap = 2.6.dp.toPx()
        val barWidth = ((usableW - gap * (maxBars - 1)) / maxBars).coerceAtLeast(1.8.dp.toPx())
        val cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
        val maxBarHeight = (h - 26.dp.toPx()).coerceAtLeast(10f)
        val minBarHeight = 3.dp.toPx()

        val sliceSize = amplitudes.size.coerceAtMost(maxBars)
        val startIdx = (amplitudes.size - sliceSize).coerceAtLeast(0)
        val offsetIndex = maxBars - sliceSize
        val idleSlotColor = colors.border.copy(alpha = 0.4f)

        for (i in 0 until maxBars) {
            val rawAmp = if (i < offsetIndex) 0f else amplitudes[startIdx + (i - offsetIndex)].coerceIn(0f, 1f)
            val shaped = WaveformVisual.shapeLiveBar(rawAmp)
            val barH = max(minBarHeight, shaped * maxBarHeight)
            val x = horizontalPad + i * (barWidth + gap)
            val y = centerY - barH / 2f

            if (i < offsetIndex) {
                drawRoundRect(
                    color = idleSlotColor,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barH),
                    cornerRadius = cornerRadius,
                )
            } else {
                val recencyAlpha = 0.42f + 0.58f * ((i - offsetIndex + 1).toFloat() / sliceSize.coerceAtLeast(1))
                val col = if (rawAmp >= 0.94f) {
                    colors.ember
                } else {
                    barBaseColor.copy(alpha = recencyAlpha)
                }
                drawRoundRect(
                    color = col,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barH),
                    cornerRadius = cornerRadius,
                )
            }
        }
    }
}
