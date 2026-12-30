package com.stillvoice.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush

/**
 * Subtle studio hardware ambient backdrop layered behind screen content.
 * Keeps #121416 slate calm and dignified in dark mode, with soft warm-paper depth in light mode.
 */
@Composable
fun Modifier.studioBackdrop(): Modifier {
    val colors = StillVoiceTheme.colors
    val topGlow = if (colors.isDark) {
        colors.brass.copy(alpha = 0.065f)
    } else {
        colors.brass.copy(alpha = 0.08f)
    }
    val bottomGlow = if (colors.isDark) {
        colors.teal.copy(alpha = 0.055f)
    } else {
        colors.teal.copy(alpha = 0.06f)
    }
    val endBg = if (colors.isDark) colors.surfaceDim else colors.surfaceDim.copy(alpha = 0.65f)

    return this
        .background(
            Brush.verticalGradient(
                colors = listOf(colors.background, colors.background, endBg),
            ),
        )
        .drawBehind {
            val w = size.width
            val h = size.height
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(topGlow, colors.background.copy(alpha = 0f)),
                    center = Offset(w * 0.5f, h * 0.06f),
                    radius = w * 0.9f,
                ),
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(bottomGlow, colors.background.copy(alpha = 0f)),
                    center = Offset(w * 0.85f, h * 0.92f),
                    radius = w * 0.75f,
                ),
            )
        }
}
