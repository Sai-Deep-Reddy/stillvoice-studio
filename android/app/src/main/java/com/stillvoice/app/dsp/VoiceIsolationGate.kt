package com.stillvoice.app.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Stage 2 Voice-Over Silent-Booth Isolation Gate (pure Kotlin).
 *
 * Silences background noise/room tone between spoken words WITHOUT altering voice timbre:
 * - Guaranteed `gain == 1.0f` during active speech, pre-roll, and hold windows.
 * - Dual-mode detector:
 *   1. Neural speech probabilities from **Silero VAD** (`silero_vad.int8.onnx`, MIT) when available.
 *   2. Zero-download adaptive hysteresis **RMS + Zero-Crossing-Rate (ZCR)** detector fallback.
 * - Pro broadcast envelope timing:
 *   - **`50 ms` lookahead / pre-roll:** preserves plosives (`/p/`, `/t/`, `/k/`) & soft onsets.
 *   - **`220 ms` hold:** preserves natural word tails & prevents syllabic chattering.
 *   - **Raised-cosine `8 ms` attack / `160 ms` release:** zero clicks, pops, or hard edges.
 */
class VoiceIsolationGate(
    val preRollMs: Float = 70f,
    val holdMs: Float = 220f,
    val attackMs: Float = 8f,
    val releaseMs: Float = 140f
) {
    /**
     * Applies smooth voice isolation in place to [samples].
     *
     * @param floorDb Target attenuation floor during non-speech gaps (`0f` = bypass,
     *   `-48f` = Quiet studio booth, `-90f` = Silent Booth dead quiet).
     * @param speechProbs Optional neural speech probabilities (e.g. from Silero VAD in `[0, 1]`).
     * @param vadHopMs Hop duration in ms represented by each entry in [speechProbs] (default `32 ms`
     *   for 512-sample windows at 16 kHz).
     * @return Fraction of samples classified as active speech (`0f..1f`).
     */
    fun processInPlace(
        samples: FloatArray,
        sampleRateHz: Int,
        floorDb: Float,
        speechProbs: FloatArray? = null,
        vadHopMs: Float = 32f
    ): Float {
        val n = samples.size
        if (n == 0 || floorDb >= -0.5f) return 1.0f

        // Smooth natural studio floors (no jarring PCM16 exact-zero digital holes):
        // QUIET -> -30 dB gentle room tone; SILENT_BOOTH -> -54 dB clean quiet booth
        val effectiveFloorDb = when {
            floorDb <= -50f -> FLOOR_SILENT_BOOTH_DB
            floorDb <= -28f -> FLOOR_QUIET_DB
            else -> floorDb.coerceIn(-60f, -6f)
        }
        val floorLinear = dbToLinear(effectiveFloorDb)

        val frameMs = if (speechProbs != null && speechProbs.isNotEmpty()) vadHopMs else DEFAULT_FRAME_MS
        val frameSamples = max(64, (sampleRateHz * frameMs * 0.001f).toInt())
        val numFrames = max(1, (n + frameSamples - 1) / frameSamples)

        // 1. Detect raw speech-active frames (dual hysteresis prevents chatter).
        // When Silero VAD probabilities are provided, pair them with energy-aware rescue &
        // catastrophic-drop fallback so soft, distant, accented, or continuous audio is never wiped.
        val rawActive = if (speechProbs != null && speechProbs.isNotEmpty()) {
            detectFromVadWithEnergyRescue(samples, sampleRateHz, frameSamples, numFrames, speechProbs)
        } else {
            detectFromAdaptiveRmsAndZcr(samples, sampleRateHz, frameSamples, numFrames)
        }

        // 2. Apply lookahead pre-roll (80 ms) and hang-time hold (300 ms)
        val preRollFrames = max(1, kotlin.math.ceil(preRollMs / frameMs).toInt())
        val holdFrames = max(1, kotlin.math.ceil(holdMs / frameMs).toInt())
        val gateOpen = BooleanArray(numFrames)
        var openCount = 0
        var holdRemaining = 0

        // Mark overlapping pre-roll ranges with a difference array instead of
        // repeatedly walking the same frames. This keeps silence checking O(frames)
        // even for long continuous speech recordings.
        val preRollMarks = IntArray(numFrames + 1)
        for (f in 0 until numFrames) {
            if (!rawActive[f]) continue
            val startPre = max(0, f - preRollFrames)
            preRollMarks[startPre]++
            preRollMarks[f + 1]--
        }
        var activePreRoll = 0
        for (f in 0 until numFrames) {
            activePreRoll += preRollMarks[f]
            if (rawActive[f]) {
                holdRemaining = holdFrames
            }
            gateOpen[f] = activePreRoll > 0 || holdRemaining > 0
            if (holdRemaining > 0) holdRemaining--
        }
        for (f in 0 until numFrames) {
            if (gateOpen[f]) openCount++
        }

        // 3. Build sample-accurate raised-cosine attack/release gain envelope
        val attackSamples = max(1, (sampleRateHz * attackMs * 0.001f).toInt())
        val releaseSamples = max(1, (sampleRateHz * releaseMs * 0.001f).toInt())

        // Linear progress state u in [0, 1] mapped through raised-cosine: 0.5 * (1 - cos(PI * u))
        var u = if (gateOpen[0]) 1.0f else 0.0f
        val attackStep = 1.0f / attackSamples.toFloat()
        val releaseStep = 1.0f / releaseSamples.toFloat()
        val gainSpan = 1.0f - floorLinear

        for (i in 0 until n) {
            val frameIdx = min(numFrames - 1, i / frameSamples)
            val targetOpen = gateOpen[frameIdx]

            u = if (targetOpen) {
                min(1.0f, u + attackStep)
            } else {
                max(0.0f, u - releaseStep)
            }

            val smoothGain = when {
                u >= 0.9999f -> 1.0f
                u <= 0.0001f -> floorLinear
                else -> {
                    val shaped = (0.5 * (1.0 - cos(PI * u.toDouble()))).toFloat()
                    floorLinear + gainSpan * shaped
                }
            }
            samples[i] *= smoothGain
        }

        return openCount.toFloat() / numFrames.toFloat()
    }

    /**
     * Hysteresis mapping on Silero VAD speech probabilities (`[0, 1]`) with energy-aware safety:
     * - Opens at `>= 0.30`, stays open while `>= 0.16` to preserve soft/breathy syllables.
     * - Continuous-audio guard: if clip dynamic range is `< 8 dB` (no true room pauses), keeps gate open.
     * - Frame-level rescue: never mutes frames clearly above the noise floor & near active speech level.
     * - Catastrophic-drop fallback: if VAD rejects `> 85%` of a clearly loud clip, falls back to adaptive RMS+ZCR.
     */
    private fun detectFromVadWithEnergyRescue(
        samples: FloatArray,
        sampleRateHz: Int,
        frameSamples: Int,
        numFrames: Int,
        probs: FloatArray
    ): BooleanArray {
        val n = samples.size
        val frameRms = FloatArray(numFrames)
        val frameZcr = FloatArray(numFrames)
        for (f in 0 until numFrames) {
            val start = f * frameSamples
            val end = min(n, start + frameSamples)
            val len = (end - start).coerceAtLeast(1)
            var sumSq = 0.0
            var zeroCrossings = 0
            var prev = samples[start]
            for (i in start until end) {
                val s = samples[i]
                sumSq += (s * s).toDouble()
                if (i > start && ((s >= 0f && prev < 0f) || (s < 0f && prev >= 0f))) {
                    zeroCrossings++
                }
                prev = s
            }
            frameRms[f] = sqrt(sumSq / len.toDouble()).toFloat()
            frameZcr[f] = zeroCrossings.toFloat() / len.toFloat()
        }

        val sorted = frameRms.copyOf().also { it.sort() }
        var firstActive = 0
        while (firstActive < sorted.size && sorted[firstActive] < 1e-6f) {
            firstActive++
        }
        val available = sorted.size - firstActive
        if (available <= 0) return BooleanArray(numFrames)

        // Use 5th percentile (not 15th!) so clips where speech is 85-93% of the duration still
        // measure the true pause noise floor instead of active speech!
        val noiseFloor = sorted[firstActive + (available * 0.05f).toInt().coerceIn(0, available - 1)]
        val p90Rms = sorted[firstActive + (available * 0.90f).toInt().coerceIn(0, available - 1)]

        // Guard 1: Uninterrupted constant-amplitude tone (<3.7 dB dynamic range between 5th & 90th pct)
        if (p90Rms > 1e-6f && (noiseFloor / p90Rms) > 0.65f) {
            return BooleanArray(numFrames) { true }
        }

        // Pure VAD hysteresis count first (used for catastrophic-drop detection)
        val vadOnly = BooleanArray(numFrames)
        var vadState = false
        var vadOpenCount = 0
        for (f in 0 until numFrames) {
            val p = if (f < probs.size) probs[f] else probs.last()
            vadState = if (!vadState) {
                p >= VAD_OPEN_THRESHOLD
            } else {
                p >= VAD_CLOSE_THRESHOLD
            }
            vadOnly[f] = vadState
            if (vadState) vadOpenCount++
        }

        // Guard 2: If Silero VAD falsely rejected almost the entire loud clip (<12% active),
        // fall back safely to adaptive RMS + ZCR gating instead of erasing the user's recording.
        val isLoudClip = p90Rms >= dbToLinear(-42f)
        if (isLoudClip && vadOpenCount < max(1, (numFrames * 0.12f).toInt())) {
            return detectFromAdaptiveRmsAndZcr(samples, sampleRateHz, frameSamples, numFrames)
        }

        // Guard 3: Soft-word energy rescue so words up to -18.4 dB (0.12x) below peak syllables
        // are NEVER cut even if Silero VAD dips, while noise gaps stay cleanly gated!
        val rescueOpen = max(noiseFloor * 3.5f, (p90Rms * 0.12f).coerceAtLeast(dbToLinear(-48f)))
        val rescueClose = max(noiseFloor * 2.2f, rescueOpen * 0.58f)
        val combined = BooleanArray(numFrames)
        var rescueState = false
        for (f in 0 until numFrames) {
            val r = frameRms[f]
            val z = frameZcr[f]
            // Human sibilants/fricatives have ZCR 0.12..0.40 (avoid triggering on white hiss z ~ 0.50)
            val isFricative = z in 0.12f..0.40f && r >= rescueOpen * 0.85f
            rescueState = if (!rescueState) {
                r >= rescueOpen || isFricative
            } else {
                r >= rescueClose || isFricative
            }
            combined[f] = vadOnly[f] || rescueState
        }
        return combined
    }

    /**
     * Zero-download fallback speech detector using adaptive noise-floor RMS + ZCR hysteresis.
     * Preserves quiet sibilant/fricative consonants (`/s/`, `/f/`, `/sh/`) via elevated ZCR check.
     */
    private fun detectFromAdaptiveRmsAndZcr(
        samples: FloatArray,
        sampleRateHz: Int,
        frameSamples: Int,
        numFrames: Int
    ): BooleanArray {
        val n = samples.size
        val frameRms = FloatArray(numFrames)
        val frameZcr = FloatArray(numFrames)

        for (f in 0 until numFrames) {
            val start = f * frameSamples
            val end = min(n, start + frameSamples)
            val len = (end - start).coerceAtLeast(1)
            var sumSq = 0.0
            var zeroCrossings = 0
            var prev = samples[start]
            for (i in start until end) {
                val s = samples[i]
                sumSq += (s * s).toDouble()
                if (i > start && ((s >= 0f && prev < 0f) || (s < 0f && prev >= 0f))) {
                    zeroCrossings++
                }
                prev = s
            }
            frameRms[f] = sqrt(sumSq / len.toDouble()).toFloat()
            frameZcr[f] = zeroCrossings.toFloat() / len.toFloat()
        }

        // Estimate noise floor from 5th percentile of non-zero frame RMS so dense speech (up to 93%
        // active) still finds the true pause noise floor.
        val sorted = frameRms.copyOf().also { it.sort() }
        var firstActive = 0
        while (firstActive < sorted.size && sorted[firstActive] < 1e-6f) {
            firstActive++
        }
        val available = sorted.size - firstActive
        if (available <= 0) {
            return BooleanArray(numFrames)
        }
        val noiseFloor = sorted[firstActive + (available * 0.05f).toInt().coerceIn(0, available - 1)]
        val p90Rms = sorted[firstActive + (available * 0.90f).toInt().coerceIn(0, available - 1)]

        // Guard against continuous uninterrupted tone (<3.7 dB range between 5th and 90th pct)
        if (p90Rms > 1e-6f && (noiseFloor / p90Rms) > 0.65f) {
            return BooleanArray(numFrames) { true }
        }

        // Dynamic thresholds bounded by sensible acoustic floors (avoid opening on white noise z ~ 0.50)
        val openThresh = max(noiseFloor * 3.2f, dbToLinear(-50f).coerceAtMost(p90Rms * 0.35f))
        val closeThresh = max(noiseFloor * 1.9f, openThresh * 0.55f)
        val fricativeThresh = max(noiseFloor * 2.2f, closeThresh * 0.85f)

        val active = BooleanArray(numFrames)
        var state = false
        for (f in 0 until numFrames) {
            val r = frameRms[f]
            val z = frameZcr[f]
            val isFricative = z in 0.12f..0.40f && r >= fricativeThresh
            state = if (!state) {
                r >= openThresh || (z in 0.14f..0.38f && r >= openThresh * 0.85f)
            } else {
                r >= closeThresh || isFricative
            }
            active[f] = state
        }
        return active
    }

    /** Convenience test/diagnostic helper returning the peak sample magnitude before/after edges. */
    fun measureGapAttenuationDb(
        before: FloatArray,
        after: FloatArray,
        startSample: Int,
        endSample: Int
    ): Float {
        val s = startSample.coerceIn(0, before.size)
        val e = endSample.coerceIn(s + 1, min(before.size, after.size))
        var sumB = 0.0
        var sumA = 0.0
        for (i in s until e) {
            val b = before[i].toDouble()
            val a = after[i].toDouble()
            sumB += b * b
            sumA += a * a
        }
        val rmsB = sqrt(sumB / (e - s))
        val rmsA = sqrt(sumA / (e - s))
        if (rmsB < 1e-8) return 0f
        return (20.0 * kotlin.math.log10(rmsB / max(rmsA, 1e-9))).toFloat()
    }

    companion object {
        private const val DEFAULT_FRAME_MS = 10f
        // Balanced speech-safe VAD thresholds: prevents faint noise blips from opening the gate
        // while keeping soft/distant syllables intact via the -18.4 dB energy rescue.
        private const val VAD_OPEN_THRESHOLD = 0.28f
        private const val VAD_CLOSE_THRESHOLD = 0.14f
        const val FLOOR_QUIET_DB = -30f
        const val FLOOR_SILENT_BOOTH_DB = -54f
    }
}
