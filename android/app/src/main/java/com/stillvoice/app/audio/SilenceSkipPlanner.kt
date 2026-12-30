package com.stillvoice.app.audio

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure, adaptive skip-silence planner designed to never cut quiet speech,
 * word tails, or consonant onsets, while leaving a comfortable natural pause
 * (~420 ms total) across every skipped dead-air gap.
 */
object SilenceSkipPlanner {

    const val DEFAULT_BIN_MS = 50L
    const val MIN_SILENCE_MS = 900L        // ignore natural pauses shorter than 0.9 s
    const val TRAILING_KEEP_MS = 200L      // keep 200 ms after last voice (protects word endings)
    const val LEADING_PRE_ROLL_MS = 220L   // land 220 ms before next voice (protects onset consonants)
    const val MIN_SKIP_JUMP_MS = 350L      // skip only if it actually saves >= 350 ms

    /**
     * Computes an adaptive linear peak threshold from 50 ms envelope bins so quiet
     * recordings and soft voices are never misclassified as silence.
     * Returns `null` when the clip is too short or essentially flat/silent.
     */
    fun computeAdaptiveThreshold(
        bins: FloatArray,
        configuredThresholdLinear: Float
    ): Float? {
        if (bins.size < 4) return null
        val sorted = FloatArray(bins.size) { abs(bins[it]) }
        sorted.sort()

        val p10 = sorted[(sorted.size * 0.10f).toInt().coerceIn(0, sorted.lastIndex)]
        val p90 = sorted[(sorted.size * 0.90f).toInt().coerceIn(0, sorted.lastIndex)]
        if (p90 < 0.0025f) return null // whole clip is effectively silent

        val minFloor = 10.0.pow(-60.0 / 20.0).toFloat() // -60 dBFS
        // Never higher than -18.5 dB below typical speech peak (protects soft syllables)
        val speechCap = p90 * 0.12f
        // Stay comfortably above the clip's own background floor
        val noiseGuard = max(minFloor, p10 * 1.6f)
        // Hard safety ceiling so threshold never gets anywhere near main voice level
        val hardCap = p90 * 0.35f

        val candidate = min(configuredThresholdLinear, speechCap)
        return candidate.coerceAtLeast(noiseGuard).coerceAtMost(hardCap)
    }

    /**
     * Given the current playback position [currentPosMs], returns the target timestamp
     * (in ms) to jump to when inside a long dead-air gap, or `null` to keep playing.
     */
    fun findNextJumpTargetMs(
        bins: FloatArray,
        binMs: Long = DEFAULT_BIN_MS,
        currentPosMs: Long,
        durationMs: Long,
        thresholdLinear: Float,
        minSilenceMs: Long = MIN_SILENCE_MS,
        trailingKeepMs: Long = TRAILING_KEEP_MS,
        leadingPreRollMs: Long = LEADING_PRE_ROLL_MS,
        minJumpMs: Long = MIN_SKIP_JUMP_MS
    ): Long? {
        if (bins.isEmpty() || binMs <= 0L || durationMs <= 0L) return null
        val currentIdx = (currentPosMs / binMs).toInt().coerceIn(0, bins.lastIndex)
        if (abs(bins[currentIdx]) >= thresholdLinear) return null

        // Walk backward to find the exact start of this contiguous silent span
        var silStartIdx = currentIdx
        while (silStartIdx > 0 && abs(bins[silStartIdx - 1]) < thresholdLinear) {
            silStartIdx--
        }
        // Walk forward to find the exact end (first non-silent bin)
        var silEndIdx = currentIdx
        while (silEndIdx < bins.size && abs(bins[silEndIdx]) < thresholdLinear) {
            silEndIdx++
        }

        // Do not skip trailing silence at EOF — let clip end naturally
        if (silEndIdx >= bins.size) return null

        val silStartMs = silStartIdx * binMs
        val silEndMs = silEndIdx * binMs
        val totalSilenceMs = silEndMs - silStartMs
        if (totalSilenceMs < minSilenceMs) return null

        // Wait until we've played at least `trailingKeepMs` into the pause (protects word tails)
        val earliestJumpOutMs = silStartMs + trailingKeepMs
        if (currentPosMs < earliestJumpOutMs) return null

        // Land `leadingPreRollMs` before the next voice onset (protects consonants & feels smooth)
        val targetMs = (silEndMs - leadingPreRollMs)
            .coerceAtLeast(earliestJumpOutMs)
            .coerceAtMost(durationMs)

        return if (targetMs - currentPosMs >= minJumpMs) targetMs else null
    }
}
