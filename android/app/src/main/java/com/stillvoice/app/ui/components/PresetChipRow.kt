package com.stillvoice.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stillvoice.app.ui.theme.StillVoiceTheme

data class SegmentedOption<T>(
    val value: T,
    val label: String,
)

/**
 * Clean minimal segmented pill selector used for Preset selection and A/B switching.
 */
@Composable
fun <T> SegmentedPillRow(
    options: List<SegmentedOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    useTealAccent: Boolean = false,
) {
    val colors = StillVoiceTheme.colors
    val containerShape = RoundedCornerShape(999.dp)
    val accentBg = if (useTealAccent) colors.teal else colors.brass
    val accentFg = if (useTealAccent) colors.onTeal else colors.onBrass

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(containerShape)
            .background(colors.surfaceCard)
            .border(1.dp, colors.border, containerShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { option ->
            val isSelected = option.value == selected
            val bg by animateColorAsState(
                targetValue = if (isSelected) accentBg else colors.surfaceCard.copy(alpha = 0f),
                animationSpec = tween(150),
                label = "segBg",
            )
            val fg by animateColorAsState(
                targetValue = if (isSelected) accentFg else colors.textMuted,
                animationSpec = tween(150),
                label = "segFg",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(bg)
                    .clickable { onSelect(option.value) }
                    .padding(horizontal = if (options.size >= 5) 3.dp else 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = option.label,
                    style = if (options.size >= 5) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
