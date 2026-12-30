package com.stillvoice.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.stillvoice.app.ui.theme.StillVoiceTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class BackdropMode {
    IDLE,
    RECORDING,
    PAUSED,
    ENHANCING,
    PLAYING,
}

private data class AcousticRipple(
    val id: Long,
    val origin: Offset,
    val bornMs: Long,
    val useTeal: Boolean,
)

private val MINI_WAVE_HEIGHTS = floatArrayOf(0.32f, 0.75f, 1.0f, 0.62f, 0.28f)
private val MARK_BASE_HEIGHTS = floatArrayOf(0.32f, 0.62f, 0.92f, 0.62f, 0.32f)

/**
 * WhatsApp-style seamless tiled acoustic doodle wallpaper + subtle, GPU-light,
 * touch- & audio-reactive motion layer.
 *
 * Performance-audited:
 * - Zero Path / FloatArray / Brush allocations inside the DrawScope loop (reuses a single cached [Path]).
 * - In [BackdropMode.IDLE], continuous 60 FPS loop animations are parked so idle screens consume 0% CPU/GPU
 *   until touched (ripple) or active (recording/enhancing/playing).
 * - Passively observes taps on [PointerEventPass.Initial] WITHOUT consuming events so
 *   buttons, sliders, scrolls, and waveform drags always remain 100% responsive.
 */
@Composable
fun AcousticBackdrop(
    mode: BackdropMode = BackdropMode.IDLE,
    modifier: Modifier = Modifier,
    audioLevel: Float = 0f,
    isClipping: Boolean = false,
    accentOverride: Color? = null,
    progressFraction: Float = 0f,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = StillVoiceTheme.colors
    val isDark = colors.isDark
    val ripples = remember { mutableStateListOf<AcousticRipple>() }
    var frameClockMs by remember { mutableLongStateOf(0L) }
    var nextId = remember { 0L }
    val reusablePath = remember { Path() }

    val smoothLevel by animateFloatAsState(
        targetValue = if (mode == BackdropMode.IDLE) 0f else audioLevel.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 220f),
        label = "backdropLevel",
    )

    // Only run continuous infinite transitions when actively recording/paused/enhancing/playing
    val isAnimatedMode = mode != BackdropMode.IDLE
    val phase = if (isAnimatedMode) {
        val infinite = rememberInfiniteTransition(label = "acousticLoop")
        val animPhase by infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = if (mode == BackdropMode.ENHANCING) 3800 else 8000,
                    easing = LinearEasing,
                ),
                repeatMode = RepeatMode.Restart,
            ),
            label = "wavePhase",
        )
        animPhase
    } else {
        0f
    }

    val breathe = if (isAnimatedMode) {
        val infinite = rememberInfiniteTransition(label = "acousticBreathe")
        val animBreathe by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3800, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "breathe",
        )
        animBreathe
    } else {
        0.35f
    }

    val rippleLifeMs = 1100L
    LaunchedEffect(ripples.size) {
        while (ripples.isNotEmpty()) {
            withFrameMillis { now ->
                frameClockMs = now
                for (i in ripples.indices) {
                    if (ripples[i].bornMs < 0L) {
                        ripples[i] = ripples[i].copy(bornMs = now)
                    }
                }
                ripples.removeAll { it.bornMs >= 0L && now - it.bornMs >= rippleLifeMs }
            }
        }
    }

    val endBg = if (isDark) colors.surfaceDim else colors.surfaceDim.copy(alpha = 0.65f)
    val bgBrush = remember(colors.background, endBg) {
        Brush.verticalGradient(colors = listOf(colors.background, colors.background, endBg))
    }
    val primaryAccent = accentOverride ?: when (mode) {
        BackdropMode.RECORDING -> if (isClipping) colors.ember else colors.teal
        BackdropMode.ENHANCING -> colors.teal
        BackdropMode.PLAYING -> colors.teal
        else -> colors.teal
    }
    val secondaryAccent = if (isDark) Color(0xFF263840) else colors.teal

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgBrush)
            .pointerInput(mode) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                        val down = event.changes.firstOrNull { it.changedToDownIgnoreConsumed() }
                        if (down != null) {
                            if (ripples.size >= 4) ripples.removeAt(0)
                            val useTeal = mode == BackdropMode.ENHANCING || mode == BackdropMode.PLAYING
                            ripples.add(
                                AcousticRipple(
                                    id = nextId++,
                                    origin = down.position,
                                    bornMs = -1L,
                                    useTeal = useTeal,
                                ),
                            )
                        }
                    }
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // 1. Clean cool studio ambient lighting
            val auraCenterX = if (mode == BackdropMode.PLAYING) {
                (w * (0.12f + 0.76f * progressFraction.coerceIn(0f, 1f)))
            } else {
                w * 0.5f
            }
            val topGlowColor = if (isClipping) {
                colors.ember.copy(alpha = if (isDark) 0.08f else 0.07f)
            } else if (isDark) {
                colors.teal.copy(alpha = 0.055f)
            } else {
                colors.teal.copy(alpha = 0.065f)
            }
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(topGlowColor, Color.Transparent),
                    center = Offset(auraCenterX, if (mode == BackdropMode.RECORDING) h * 0.52f else h * 0.14f),
                    radius = w * 0.88f,
                ),
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(secondaryAccent.copy(alpha = if (isDark) 0.045f else 0.04f), Color.Transparent),
                    center = Offset(w * 0.85f, h * 0.90f),
                    radius = w * 0.72f,
                ),
            )

            // 2. Seamless WhatsApp-style tiled acoustic doodle wallpaper (~18%–22% opacity)
            val baseAlpha = if (isDark) {
                0.185f + smoothLevel * 0.038f
            } else {
                0.200f + smoothLevel * 0.035f
            }
            val tileColor = colors.textMuted.copy(alpha = baseAlpha)
            val tintTileColor = primaryAccent.copy(alpha = (baseAlpha * 1.20f).coerceAtMost(0.32f))
            val driftY = if (mode == BackdropMode.RECORDING || mode == BackdropMode.ENHANCING) {
                sin(phase) * 3.dp.toPx()
            } else {
                0f
            }
            drawAcousticDoodleWallpaper(
                width = w,
                height = h,
                color = tileColor,
                accentColor = tintTileColor,
                offsetY = driftY,
                scratchPath = reusablePath,
            )

            // 3. Mode-specific living acoustic overlay (subtle 7%–13%)
            when (mode) {
                BackdropMode.IDLE -> {
                    val arcCenter = Offset(w * 0.5f, h * 0.04f)
                    val baseR = w * 0.34f
                    val ringStroke = Stroke(width = 1.dp.toPx())
                    for (i in 0..2) {
                        val r = baseR + i * 38.dp.toPx() + breathe * 12.dp.toPx()
                        drawCircle(
                            color = colors.teal.copy(alpha = (0.065f - i * 0.018f).coerceAtLeast(0.018f)),
                            radius = r,
                            center = arcCenter,
                            style = ringStroke,
                        )
                    }
                }

                BackdropMode.RECORDING, BackdropMode.PAUSED -> {
                    val dockCenter = Offset(w * 0.5f, h * 0.86f)
                    val ringColor = if (isClipping) colors.ember else colors.brass
                    val reactiveBoost = if (mode == BackdropMode.RECORDING) smoothLevel * 44.dp.toPx() else 0f
                    val ringStroke = Stroke(width = 1.dp.toPx())
                    for (i in 0..3) {
                        val radius = 58.dp.toPx() + i * 48.dp.toPx() + reactiveBoost * (0.45f + i * 0.2f) + breathe * 8.dp.toPx()
                        val alpha = ((0.11f + smoothLevel * 0.08f) - i * 0.025f).coerceIn(0.02f, 0.16f)
                        drawCircle(
                            color = ringColor.copy(alpha = if (mode == BackdropMode.PAUSED) alpha * 0.45f else alpha),
                            radius = radius,
                            center = dockCenter,
                            style = ringStroke,
                        )
                    }

                    val horizonY = h * 0.44f
                    val ampBase = 10.dp.toPx() + smoothLevel * 22.dp.toPx()
                    drawSoftSine(reusablePath, w, horizonY, ampBase, 2.0f, phase, ringColor.copy(alpha = 0.09f))
                    drawSoftSine(reusablePath, w, horizonY + 8.dp.toPx(), ampBase * 0.65f, 2.6f, -phase * 1.15f, colors.teal.copy(alpha = 0.075f))
                }

                BackdropMode.ENHANCING -> {
                    val centerY = h * 0.48f
                    val steps = 48
                    val startX = w * 0.36f
                    val endX = w * 1.02f
                    for (layer in 0..1) {
                        reusablePath.reset()
                        for (s in 0..steps) {
                            val t = s.toFloat() / steps
                            val x = startX + (endX - startX) * t
                            val amp = (6.dp.toPx() + layer * 10.dp.toPx()) * t
                            val y = centerY + sin(t * 2.4f * PI.toFloat() - phase + layer * 0.9f) * amp
                            if (s == 0) reusablePath.moveTo(x, y) else reusablePath.lineTo(x, y)
                        }
                        drawPath(
                            path = reusablePath,
                            color = colors.teal.copy(alpha = 0.13f - layer * 0.04f),
                            style = Stroke(width = (1.4f - layer * 0.3f).dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                }

                BackdropMode.PLAYING -> {
                    val origin = Offset(auraCenterX, h * 0.44f)
                    val stroke = Stroke(width = 1.dp.toPx())
                    for (i in 0..2) {
                        val r = 64.dp.toPx() + i * 54.dp.toPx() + breathe * 14.dp.toPx()
                        drawCircle(
                            color = primaryAccent.copy(alpha = (0.095f - i * 0.025f).coerceAtLeast(0.02f)),
                            radius = r,
                            center = origin,
                            style = stroke,
                        )
                    }
                    drawSoftSine(reusablePath, w, h * 0.44f, 14.dp.toPx() + smoothLevel * 10.dp.toPx(), 1.8f, phase, primaryAccent.copy(alpha = 0.085f))
                }
            }

            // 4. Touch-interactive expanding acoustic ripple rings
            val now = frameClockMs
            val rippleStroke = Stroke(width = 1.1.dp.toPx())
            ripples.forEach { r ->
                if (r.bornMs >= 0L) {
                    val elapsed = (now - r.bornMs).coerceIn(0L, rippleLifeMs)
                    val t = elapsed.toFloat() / rippleLifeMs.toFloat()
                    if (t < 1f) {
                        val eased = 1f - (1f - t) * (1f - t)
                        val radius = 12.dp.toPx() + eased * 130.dp.toPx()
                        val alpha = (1f - t) * 0.34f
                        val col = if (r.useTeal) colors.teal else colors.brass
                        drawCircle(
                            color = col.copy(alpha = alpha),
                            radius = radius,
                            center = r.origin,
                            style = rippleStroke,
                        )
                    }
                }
            }
        }

        content()
    }
}

/**
 * Repeats a staggered grid of crisp minimalist line-art studio doodles:
 * rounded mic, sound wave bars, sine curve, headphone arc, tuning dial,
 * quarter-note, pause bars, equalizer ticks, & acoustic dots.
 */
private fun DrawScope.drawAcousticDoodleWallpaper(
    width: Float,
    height: Float,
    color: Color,
    accentColor: Color,
    offsetY: Float,
    scratchPath: Path,
) {
    val cell = 66.dp.toPx()
    val strokeW = 1.1.dp.toPx()
    val stroke = Stroke(width = strokeW, cap = StrokeCap.Round)
    val cols = (width / cell).toInt() + 2
    val rows = (height / cell).toInt() + 2

    val r11 = 11.dp.toPx()
    val r12 = 12.dp.toPx()
    val r13 = 13.dp.toPx()
    val r10 = 10.dp.toPx()
    val r9 = 9.dp.toPx()

    for (row in -1..rows) {
        val xShift = if (row % 2 == 0) 0f else cell * 0.5f
        for (col in -1..cols) {
            val cx = col * cell + xShift + cell * 0.35f
            val cy = row * cell + cell * 0.35f + offsetY
            val glyph = ((row * 5 + col * 3) and 0x7FFF) % 9
            val angle = (((row * 7 + col * 11) % 5) - 2) * 8f
            val useTint = glyph == 0 || glyph == 2 || glyph == 4
            val c = if (useTint) accentColor else color

            withTransform({
                rotate(degrees = angle, pivot = Offset(cx, cy))
            }) {
                when (glyph) {
                    0 -> drawMiniMic(cx, cy, r11, c, stroke)
                    1 -> drawMiniWaveBars(cx, cy, r12, c, strokeW)
                    2 -> drawMiniSine(scratchPath, cx, cy, r13, c, stroke)
                    3 -> drawMiniHeadphones(cx, cy, r11, c, stroke)
                    4 -> drawMiniDial(cx, cy, r9, c, stroke)
                    5 -> drawMiniNote(cx, cy, r10, c, stroke)
                    6 -> drawMiniPauseBars(cx, cy, r9, c, strokeW)
                    7 -> drawMiniEqTicks(cx, cy, r12, c, strokeW)
                    else -> {
                        drawCircle(color = c, radius = 1.4.dp.toPx(), center = Offset(cx - 4.dp.toPx(), cy - 3.dp.toPx()))
                        drawCircle(color = c, radius = 1.0.dp.toPx(), center = Offset(cx + 5.dp.toPx(), cy + 2.dp.toPx()))
                        drawCircle(color = c, radius = 1.2.dp.toPx(), center = Offset(cx, cy + 6.dp.toPx()))
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawMiniMic(cx: Float, cy: Float, r: Float, color: Color, stroke: Stroke) {
    drawRoundRect(
        color = color,
        topLeft = Offset(cx - r * 0.34f, cy - r * 0.78f),
        size = Size(r * 0.68f, r * 1.0f),
        cornerRadius = CornerRadius(r * 0.34f, r * 0.34f),
        style = stroke,
    )
    drawArc(
        color = color,
        startAngle = 0f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(cx - r * 0.6f, cy - r * 0.55f),
        size = Size(r * 1.2f, r * 1.05f),
        style = stroke,
    )
    drawLine(color, Offset(cx, cy + r * 0.5f), Offset(cx, cy + r * 0.85f), stroke.width, StrokeCap.Round)
    drawLine(color, Offset(cx - r * 0.35f, cy + r * 0.85f), Offset(cx + r * 0.35f, cy + r * 0.85f), stroke.width, StrokeCap.Round)
}

private fun DrawScope.drawMiniWaveBars(cx: Float, cy: Float, r: Float, color: Color, strokeW: Float) {
    val spacing = r * 0.38f
    for (i in MINI_WAVE_HEIGHTS.indices) {
        val x = cx + (i - 2) * spacing
        val half = r * 0.65f * MINI_WAVE_HEIGHTS[i]
        drawLine(color, Offset(x, cy - half), Offset(x, cy + half), strokeW * 1.25f, StrokeCap.Round)
    }
}

private fun DrawScope.drawMiniSine(path: Path, cx: Float, cy: Float, r: Float, color: Color, stroke: Stroke) {
    path.reset()
    val segs = 16
    for (i in 0..segs) {
        val t = i.toFloat() / segs
        val x = cx - r + t * (2f * r)
        val y = cy + sin(t * 2f * PI.toFloat()) * (r * 0.38f)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color, style = stroke)
}

private fun DrawScope.drawMiniHeadphones(cx: Float, cy: Float, r: Float, color: Color, stroke: Stroke) {
    drawArc(
        color = color,
        startAngle = 180f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(cx - r * 0.78f, cy - r * 0.65f),
        size = Size(r * 1.56f, r * 1.35f),
        style = stroke,
    )
    drawRoundRect(color, Offset(cx - r * 0.92f, cy - r * 0.05f), Size(r * 0.34f, r * 0.7f), CornerRadius(r * 0.16f), style = stroke)
    drawRoundRect(color, Offset(cx + r * 0.58f, cy - r * 0.05f), Size(r * 0.34f, r * 0.7f), CornerRadius(r * 0.16f), style = stroke)
}

private fun DrawScope.drawMiniDial(cx: Float, cy: Float, r: Float, color: Color, stroke: Stroke) {
    drawCircle(color = color, radius = r * 0.78f, center = Offset(cx, cy), style = stroke)
    drawLine(
        color = color,
        start = Offset(cx, cy),
        end = Offset(cx + r * 0.42f, cy - r * 0.42f),
        strokeWidth = stroke.width,
        cap = StrokeCap.Round,
    )
    drawCircle(color = color, radius = 1.dp.toPx(), center = Offset(cx - r * 0.95f, cy - r * 0.35f))
    drawCircle(color = color, radius = 1.dp.toPx(), center = Offset(cx + r * 0.95f, cy - r * 0.35f))
}

private fun DrawScope.drawMiniNote(cx: Float, cy: Float, r: Float, color: Color, stroke: Stroke) {
    drawOval(
        color = color,
        topLeft = Offset(cx - r * 0.52f, cy + r * 0.15f),
        size = Size(r * 0.68f, r * 0.48f),
        style = stroke,
    )
    drawLine(color, Offset(cx + r * 0.14f, cy + r * 0.35f), Offset(cx + r * 0.14f, cy - r * 0.72f), stroke.width, StrokeCap.Round)
    drawLine(color, Offset(cx + r * 0.14f, cy - r * 0.72f), Offset(cx + r * 0.62f, cy - r * 0.45f), stroke.width, StrokeCap.Round)
}

private fun DrawScope.drawMiniPauseBars(cx: Float, cy: Float, r: Float, color: Color, strokeW: Float) {
    drawLine(color, Offset(cx - r * 0.32f, cy - r * 0.58f), Offset(cx - r * 0.32f, cy + r * 0.58f), strokeW * 1.4f, StrokeCap.Round)
    drawLine(color, Offset(cx + r * 0.32f, cy - r * 0.58f), Offset(cx + r * 0.32f, cy + r * 0.58f), strokeW * 1.4f, StrokeCap.Round)
}

private fun DrawScope.drawMiniEqTicks(cx: Float, cy: Float, r: Float, color: Color, strokeW: Float) {
    for (i in -1..1) {
        val x = cx + i * r * 0.45f
        val knobOffset = when (i) {
            -1 -> -r * 0.2f
            0 -> r * 0.25f
            else -> -r * 0.35f
        }
        drawLine(color, Offset(x, cy - r * 0.58f), Offset(x, cy + r * 0.58f), strokeW * 0.9f, StrokeCap.Round)
        drawCircle(color, radius = r * 0.14f, center = Offset(x, cy + knobOffset))
    }
}

private fun DrawScope.drawSoftSine(
    path: Path,
    width: Float,
    centerY: Float,
    amplitude: Float,
    frequency: Float,
    phase: Float,
    color: Color,
) {
    path.reset()
    val segments = 64
    for (i in 0..segments) {
        val t = i.toFloat() / segments
        val x = width * t
        val env = sin(t * PI.toFloat())
        val y = centerY + sin(t * frequency * 2f * PI.toFloat() + phase) * amplitude * env
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round),
    )
}

/**
 * Crisp 5-bar StillVoice brand mark matching the Option 1 adaptive launcher icon:
 * slate-teal outer, patina-teal inner, warm brass center peak.
 * Gently animates in sync with [audioLevel] when [isActive] is true.
 */
@Composable
fun StillVoiceMark(
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    audioLevel: Float = 0f,
    isActive: Boolean = false,
) {
    val colors = StillVoiceTheme.colors
    val sway = if (isActive) {
        val infinite = rememberInfiniteTransition(label = "markPulse")
        val animSway by infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "markSway",
        )
        animSway
    } else {
        0f
    }

    val outerColor = if (colors.isDark) Color(0xFF4F6B6C) else Color(0xFF6B8A8B)
    val innerColor = colors.teal
    val centerColor = colors.brass

    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val centerY = h / 2f
        val barCount = 5
        val gap = w * 0.085f
        val barW = ((w - gap * (barCount - 1)) / barCount).coerceAtLeast(1.5f)
        val corner = CornerRadius(barW / 2f, barW / 2f)

        for (i in 0 until barCount) {
            val animMod = if (isActive) {
                val wave = 0.82f + 0.18f * cos(sway + i * 0.9f)
                val boost = 0.85f + audioLevel.coerceIn(0f, 1f) * 0.32f
                (wave * boost).coerceIn(0.28f, 1.0f)
            } else {
                1f
            }
            val barH = (h * MARK_BASE_HEIGHTS[i] * animMod).coerceIn(barW, h)
            val x = i * (barW + gap)
            val y = centerY - barH / 2f
            val col = when (i) {
                0, 4 -> outerColor
                1, 3 -> innerColor
                else -> centerColor
            }
            drawRoundRect(
                color = col,
                topLeft = Offset(x, y),
                size = Size(barW, barH),
                cornerRadius = corner,
            )
        }
    }
}
