package com.stillvoice.app.ui.util

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

/**
 * Shared perceptual dBFS visual scaling for waveform rendering.
 * Maps quiet-to-loud speech (-54 dBFS .. 0 dBFS) onto [0f, 1f] so normal
 * handheld recordings look clear and expressive instead of flat linear slivers.
 */
object WaveformVisual {
    const val MIN_DB = -54f

    fun linearToPerceptual(linearAmplitude: Float, gamma: Double = 0.92): Float {
        val a = abs(linearAmplitude)
        if (a <= 1e-4f) return 0f
        val db = (20f * log10(a)).coerceIn(MIN_DB, 0f)
        val norm = ((db - MIN_DB) / -MIN_DB).coerceIn(0f, 1f)
        return norm.toDouble().pow(gamma).toFloat().coerceIn(0f, 1f)
    }

    /**
     * For live waveform bars coming from VoiceRecorderEngine (already perceptual dBFS-mapped),
     * apply only gentle lift so both pre-recorded and live bars sit in a balanced studio range.
     */
    fun shapeLiveBar(normalizedAmp: Float): Float {
        val clamped = normalizedAmp.coerceIn(0f, 1f)
        if (clamped <= 0.01f) return 0f
        return clamped.toDouble().pow(0.92).toFloat().coerceIn(0f, 1f)
    }
}
