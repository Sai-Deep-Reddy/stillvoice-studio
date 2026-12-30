package com.stillvoice.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.stillvoice.app.ui.theme.MonoMicro
import com.stillvoice.app.ui.theme.MonoReadout
import com.stillvoice.app.ui.theme.StillVoiceTheme
import java.util.Locale

/**
 * Calibrated studio dBFS meter (-60 dB to 0 dB) with RMS bar, peak hold indicator,
 * and unmistakable terracotta ember CLIP warning badge at >= -0.5 dBFS.
 */
@Composable
fun DbMeterBar(
    rmsDb: Float,
    peakDb: Float,
    isClipping: Boolean,
    modifier: Modifier = Modifier,
    showScale: Boolean = false,
) {
    val colors = StillVoiceTheme.colors
    val minDb = -60f
    val rmsNorm = ((rmsDb - minDb) / -minDb).coerceIn(0f, 1f)
    val peakNorm = ((peakDb - minDb) / -minDb).coerceIn(0f, 1f)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val formatted = if (rmsDb <= -59.5f) "-∞ dB" else String.format(Locale.US, "%+.1f dB", rmsDb)
            Text(
                text = formatted,
                style = MonoMicro,
                color = if (isClipping) colors.ember else colors.textMuted,
            )

            if (isClipping) {
                Text(
                    text = "CLIP",
                    style = MonoMicro,
                    color = colors.onEmber,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(colors.ember)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            } else {
                val peakStr = if (peakDb <= -59.5f) "PK -∞" else String.format(Locale.US, "PK %+.1f", peakDb)
                Text(
                    text = peakStr,
                    style = MonoMicro,
                    color = colors.textMuted.copy(alpha = 0.7f),
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        val barShape = RoundedCornerShape(999.dp)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(barShape)
                .background(colors.surfaceElevated)
                .border(0.5.dp, colors.border, barShape),
        ) {
            val w = size.width
            val h = size.height
            val segCount = 36
            val gap = 2.dp.toPx()
            val segW = ((w - gap * (segCount - 1)) / segCount).coerceAtLeast(1f)
            val corner = CornerRadius(1.dp.toPx(), 1.dp.toPx())

            for (i in 0 until segCount) {
                val segFrac = (i + 1).toFloat() / segCount
                val segDb = minDb + segFrac * (-minDb)
                val lit = segFrac <= rmsNorm
                val segColor = when {
                    !lit -> colors.border.copy(alpha = 0.4f)
                    segDb >= -3f -> colors.ember
                    segDb >= -12f -> colors.brass
                    else -> colors.teal
                }
                drawRoundRect(
                    color = segColor,
                    topLeft = Offset(i * (segW + gap), 0.5.dp.toPx()),
                    size = Size(segW, h - 1.dp.toPx()),
                    cornerRadius = corner,
                )
            }

            if (peakNorm > 0.02f) {
                val px = (peakNorm * w).coerceIn(2f, w - 2f)
                drawRect(
                    color = if (isClipping) colors.ember else colors.textPrimary,
                    topLeft = Offset(px - 1.dp.toPx(), 0f),
                    size = Size(2.dp.toPx(), h),
                )
            }
        }

        if (showScale) {
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("-60", style = MonoMicro, color = colors.textMuted.copy(alpha = 0.65f))
                Text("-36", style = MonoMicro, color = colors.textMuted.copy(alpha = 0.65f))
                Text("-18", style = MonoMicro, color = colors.textMuted.copy(alpha = 0.65f))
                Text("-6", style = MonoMicro, color = colors.textMuted.copy(alpha = 0.65f))
                Text("0", style = MonoMicro, color = colors.ember.copy(alpha = 0.85f))
            }
        }
    }
}
