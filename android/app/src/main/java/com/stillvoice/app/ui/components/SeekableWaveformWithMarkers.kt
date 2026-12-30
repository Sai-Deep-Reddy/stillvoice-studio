package com.stillvoice.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.stillvoice.app.ui.theme.StillVoiceTheme
import com.stillvoice.app.ui.util.WaveformVisual
import kotlin.math.abs
import kotlin.math.max

data class WaveformMarkerPin(
    val id: String,
    val positionFraction: Float,
    val label: String,
)

private const val SEEK_WAVEFORM_BARS = 74

/**
 * Interactive studio waveform seekbar with cached perceptual dBFS bar heights,
 * hairline grid ticks, marker pins, glowing playhead cap, and non-destructive trim window.
 */
@Composable
fun SeekableWaveformWithMarkers(
    peaks: FloatArray,
    progress: Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    markers: List<WaveformMarkerPin> = emptyList(),
    trimStartFraction: Float? = null,
    trimEndFraction: Float? = null,
    cutRangesFraction: List<Pair<Float, Float>> = emptyList(),
    accentColor: Color = StillVoiceTheme.colors.brass,
    height: Dp = 176.dp,
) {
    val colors = StillVoiceTheme.colors
    val shape = RoundedCornerShape(18.dp)
    val latestOnSeek by rememberUpdatedState(onSeek)
    val safeProgress = progress.coerceIn(0f, 1f)

    // Precompute perceptual dBFS bar heights only when `peaks` changes (not on every 45ms playback tick!)
    val barAmps = remember(peaks) {
        FloatArray(SEEK_WAVEFORM_BARS) { i ->
            if (peaks.isEmpty()) {
                0.08f
            } else {
                val startIdx = (i * peaks.size) / SEEK_WAVEFORM_BARS
                val endIdx = (((i + 1) * peaks.size) / SEEK_WAVEFORM_BARS)
                    .coerceAtLeast(startIdx + 1)
                    .coerceAtMost(peaks.size)
                var maxVal = 0f
                for (j in startIdx until endIdx) {
                    val v = abs(peaks[j])
                    if (v > maxVal) maxVal = v
                }
                WaveformVisual.linearToPerceptual(maxVal)
            }
        }
    }

    val bgBrush = remember(colors.surfaceCard, colors.surfaceElevated, colors.isDark) {
        Brush.verticalGradient(
            colors = listOf(
                colors.surfaceCard,
                colors.surfaceElevated.copy(alpha = if (colors.isDark) 0.52f else 0.72f),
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
            .border(1.dp, colors.border, shape)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val pad = 16.dp.toPx()
                    val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                    val frac = ((offset.x - pad) / usable).coerceIn(0f, 1f)
                    latestOnSeek(frac)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val pad = 16.dp.toPx()
                    val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                    val frac = ((change.position.x - pad) / usable).coerceIn(0f, 1f)
                    latestOnSeek(frac)
                }
            },
    ) {
        val w = size.width
        val h = size.height
        val padX = 16.dp.toPx()
        val usableW = (w - padX * 2f).coerceAtLeast(1f)
        val centerY = h / 2f
        val topPad = 22.dp.toPx()
        val maxBarH = (h - topPad * 2f).coerceAtLeast(12f)
        val minBarH = 3.dp.toPx()

        val hasTrim = trimStartFraction != null && trimEndFraction != null &&
            (trimStartFraction > 0.005f || trimEndFraction < 0.995f)
        val tStart = (trimStartFraction ?: 0f).coerceIn(0f, 1f)
        val tEnd = (trimEndFraction ?: 1f).coerceIn(tStart, 1f)

        // Subtle baseline & quarter ticks
        drawLine(
            color = colors.border.copy(alpha = 0.65f),
            start = Offset(padX, centerY),
            end = Offset(w - padX, centerY),
            strokeWidth = 1.dp.toPx(),
        )
        for (tick in 1..7) {
            val tx = padX + usableW * (tick / 8f)
            val tickH = if (tick % 2 == 0) h - 20.dp.toPx() else h * 0.45f
            drawLine(
                color = colors.borderSubtle.copy(alpha = if (tick % 2 == 0) 0.6f else 0.35f),
                start = Offset(tx, centerY - tickH / 2f),
                end = Offset(tx, centerY + tickH / 2f),
                strokeWidth = 0.5.dp.toPx(),
            )
        }

        val gap = 2.4.dp.toPx()
        val barW = ((usableW - gap * (SEEK_WAVEFORM_BARS - 1)) / SEEK_WAVEFORM_BARS).coerceAtLeast(1.6.dp.toPx())
        val corner = CornerRadius(barW / 2f, barW / 2f)
        val outsideTrimColor = colors.border.copy(alpha = 0.32f)
        val unplayedColor = colors.textMuted.copy(alpha = 0.34f)
        val playedColor = accentColor.copy(alpha = 0.92f)

        for (i in 0 until SEEK_WAVEFORM_BARS) {
            val frac = i.toFloat() / (SEEK_WAVEFORM_BARS - 1)
            val barH = max(minBarH, barAmps[i] * maxBarH)
            val x = padX + i * (barW + gap)
            val y = centerY - barH / 2f

            val played = frac <= safeProgress
            val insideTrim = !hasTrim || (frac in tStart..tEnd)
            val insideCut = cutRangesFraction.any { (cs, ce) -> frac >= cs && frac <= ce }
            val col = when {
                insideCut -> colors.ember.copy(alpha = 0.28f)
                !insideTrim -> outsideTrimColor
                played -> playedColor
                else -> unplayedColor
            }
            drawRoundRect(
                color = col,
                topLeft = Offset(x, y),
                size = Size(barW, barH),
                cornerRadius = corner,
            )
        }

        // Shaded ember overlays for deleted / cut-out clip segments
        cutRangesFraction.forEach { (csRaw, ceRaw) ->
            val cs = csRaw.coerceIn(0f, 1f)
            val ce = ceRaw.coerceIn(cs, 1f)
            if (ce > cs) {
                val x1 = padX + cs * usableW
                val x2 = padX + ce * usableW
                drawRect(
                    color = colors.ember.copy(alpha = 0.16f),
                    topLeft = Offset(x1, 0f),
                    size = Size((x2 - x1).coerceAtLeast(2f), h),
                )
                drawLine(
                    color = colors.ember.copy(alpha = 0.72f),
                    start = Offset(x1, 0f),
                    end = Offset(x1, h),
                    strokeWidth = 1.5.dp.toPx(),
                )
                drawLine(
                    color = colors.ember.copy(alpha = 0.72f),
                    start = Offset(x2, 0f),
                    end = Offset(x2, h),
                    strokeWidth = 1.5.dp.toPx(),
                )
            }
        }

        // Trim shading & vertical brass handles
        if (hasTrim) {
            val sx = padX + tStart * usableW
            val ex = padX + tEnd * usableW
            drawRect(
                color = colors.background.copy(alpha = 0.56f),
                topLeft = Offset(0f, 0f),
                size = Size(sx, h),
            )
            drawRect(
                color = colors.background.copy(alpha = 0.56f),
                topLeft = Offset(ex, 0f),
                size = Size(w - ex, h),
            )
            drawRect(
                color = accentColor.copy(alpha = 0.08f),
                topLeft = Offset(sx, 0f),
                size = Size((ex - sx).coerceAtLeast(0f), h),
            )
            val handleCorner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            val handleSize = Size(6.dp.toPx(), 28.dp.toPx())
            for (hx in floatArrayOf(sx, ex)) {
                drawLine(
                    color = colors.brass,
                    start = Offset(hx, 0f),
                    end = Offset(hx, h),
                    strokeWidth = 2.dp.toPx(),
                )
                drawRoundRect(
                    color = colors.brass,
                    topLeft = Offset(hx - 3.dp.toPx(), centerY - 14.dp.toPx()),
                    size = handleSize,
                    cornerRadius = handleCorner,
                )
            }
        }

        // Marker pins along top
        markers.forEach { marker ->
            val mx = padX + marker.positionFraction.coerceIn(0f, 1f) * usableW
            drawLine(
                color = colors.teal.copy(alpha = 0.52f),
                start = Offset(mx, 14.dp.toPx()),
                end = Offset(mx, h - 10.dp.toPx()),
                strokeWidth = 1.dp.toPx(),
            )
            drawCircle(
                color = colors.teal.copy(alpha = 0.25f),
                radius = 7.dp.toPx(),
                center = Offset(mx, 12.dp.toPx()),
            )
            drawCircle(
                color = colors.teal,
                radius = 3.8.dp.toPx(),
                center = Offset(mx, 12.dp.toPx()),
            )
        }

        // Glowing playhead line with pill cap
        val playX = padX + safeProgress * usableW
        drawLine(
            color = accentColor.copy(alpha = 0.22f),
            start = Offset(playX, 6.dp.toPx()),
            end = Offset(playX, h - 6.dp.toPx()),
            strokeWidth = 7.dp.toPx(),
        )
        drawLine(
            color = colors.textPrimary,
            start = Offset(playX, 8.dp.toPx()),
            end = Offset(playX, h - 8.dp.toPx()),
            strokeWidth = 2.dp.toPx(),
        )
        drawRoundRect(
            color = colors.textPrimary,
            topLeft = Offset(playX - 4.dp.toPx(), 3.dp.toPx()),
            size = Size(8.dp.toPx(), 10.dp.toPx()),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
        )
    }
}
