package com.stillvoice.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.stillvoice.app.ui.theme.MonoReadout
import com.stillvoice.app.ui.theme.StillVoiceTheme
import kotlin.math.roundToInt

/**
 * Blend control between raw original voice (0% Dry) and processed signal (100% Wet).
 */
@Composable
fun WetDrySlider(
    wetPercent: Float,
    onWetPercentChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String = "Enhance Mix",
    onChangeFinished: (() -> Unit)? = null,
) {
    val colors = StillVoiceTheme.colors
    val pct = (wetPercent.coerceIn(0f, 1f) * 100f).roundToInt()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = colors.textPrimary,
            )
            Text(
                text = when {
                    pct == 0 -> "0% · Original"
                    pct == 100 -> "100% · Full"
                    else -> "$pct% Wet / ${100 - pct}% Dry"
                },
                style = MonoReadout,
                color = if (pct > 0) colors.teal else colors.textMuted,
            )
        }

        Slider(
            value = wetPercent.coerceIn(0f, 1f),
            onValueChange = onWetPercentChange,
            onValueChangeFinished = onChangeFinished,
            enabled = enabled,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = colors.teal,
                activeTrackColor = colors.teal,
                inactiveTrackColor = colors.surfaceHigh,
                disabledThumbColor = colors.textMuted,
                disabledActiveTrackColor = colors.border,
            ),
        )
    }
}
