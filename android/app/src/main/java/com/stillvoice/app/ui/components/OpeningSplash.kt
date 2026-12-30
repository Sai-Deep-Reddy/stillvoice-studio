package com.stillvoice.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.stillvoice.app.ui.theme.StillVoiceTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Ultra-lightweight WhatsApp/YouTube-style launch animation (~850 ms total).
 * Uses only GPU-composited `graphicsLayer` transforms (no Lottie, no bitmaps,
 * no infinite animations) and invokes [onFinished] so the caller removes it
 * from composition completely — zero ongoing CPU or memory overhead.
 */
@Composable
fun OpeningSplashOverlay(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StillVoiceTheme.colors
    val markAlpha = remember { Animatable(0f) }
    val markScale = remember { Animatable(0.80f) }
    val ringScale = remember { Animatable(0.85f) }
    val ringAlpha = remember { Animatable(0f) }
    val titleAlpha = remember { Animatable(0f) }
    val titleOffsetY = remember { Animatable(12f) }
    val overlayAlpha = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        // Phase 1: crisp icon pop + subtle ring ripple
        launch { markAlpha.animateTo(1f, tween(280, easing = FastOutSlowInEasing)) }
        launch { markScale.animateTo(1f, tween(360, easing = FastOutSlowInEasing)) }
        launch {
            delay(60)
            ringAlpha.snapTo(0.45f)
            launch { ringScale.animateTo(1.75f, tween(520, easing = FastOutSlowInEasing)) }
            launch { ringAlpha.animateTo(0f, tween(520, easing = FastOutSlowInEasing)) }
        }
        // Phase 2: wordmark settles smoothly
        launch {
            delay(130)
            launch { titleAlpha.animateTo(1f, tween(280, easing = FastOutSlowInEasing)) }
            launch { titleOffsetY.animateTo(0f, tween(320, easing = FastOutSlowInEasing)) }
        }
        // Phase 3: brief hold then smooth fade straight into the app
        delay(620)
        overlayAlpha.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
        onFinished()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = overlayAlpha.value }
            .background(colors.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .graphicsLayer {
                            scaleX = ringScale.value
                            scaleY = ringScale.value
                            alpha = ringAlpha.value
                        }
                        .border(2.dp, colors.teal, CircleShape),
                )
                StillVoiceMark(
                    size = 64.dp,
                    isActive = false,
                    modifier = Modifier.graphicsLayer {
                        scaleX = markScale.value
                        scaleY = markScale.value
                        alpha = markAlpha.value
                    },
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "StillVoice",
                style = MaterialTheme.typography.headlineMedium,
                color = colors.textPrimary,
                modifier = Modifier.graphicsLayer {
                    alpha = titleAlpha.value
                    translationY = titleOffsetY.value * density
                },
            )
        }
    }
}
