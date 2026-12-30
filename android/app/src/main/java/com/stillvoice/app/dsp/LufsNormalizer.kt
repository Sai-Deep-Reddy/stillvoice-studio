package com.stillvoice.app.dsp

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.tan

/**
 * ITU-R BS.1770-4 K-weighting loudness meter & 2-pass integrated LUFS normalizer
 * (pure Kotlin, zero allocations during accumulation).
 *
 * Implements:
 * - Dynamic Stage 1 high-shelf pre-filter (+4 dB @ ~1681.97 Hz) & Stage 2 RLB HPF (~38.13 Hz)
 *   for ANY sample rate (48 kHz, 44.1 kHz, etc.) using exact bilinear transform equations.
 * - 400 ms gating blocks with 75% overlap (100 ms step).
 * - Absolute gate (-70 LUFS) and relative gate (L_abs - 10 LU).
 * - 2-pass gain computation targeting -16.0 LUFS (Apple Podcasts / Spotify standard).
 */
class LufsNormalizer(
    private var sampleRate: Float = 48_000f,
    private var targetLufs: Float = DEFAULT_TARGET_LUFS
) {
    private val stage1 = BiquadFilter()
    private val stage2 = BiquadFilter()

    private var blockSizeSamples: Int = 1
    private var stepSizeSamples: Int = 1
    private var samplesInStep: Int = 0
    private var currentStepSumSq: Double = 0.0

    // Rolling ring of the last 4 x 100 ms step energies to form 400 ms overlapping blocks
    private val stepEnergies = DoubleArray(4)
    private var stepWriteIdx: Int = 0
    private var completedSteps: Int = 0

    // Dynamically grown compact array of 100 ms block mean-square values (only 10 doubles/sec!)
    private var blockPowers = DoubleArray(600) // Pre-allocated for 60s without resizing
    private var blockCount: Int = 0

    init {
        configure(sampleRate, targetLufs)
    }

    fun configure(sampleRate: Float, targetLufs: Float = DEFAULT_TARGET_LUFS) {
        this.sampleRate = sampleRate
        this.targetLufs = targetLufs
        configureKWeightingFilters(sampleRate)
        stepSizeSamples = max(1, (sampleRate * 0.1f).toInt()) // 100 ms
        blockSizeSamples = stepSizeSamples * 4                 // 400 ms
        reset()
    }

    fun reset() {
        stage1.reset()
        stage2.reset()
        samplesInStep = 0
        currentStepSumSq = 0.0
        stepEnergies.fill(0.0)
        stepWriteIdx = 0
        completedSteps = 0
        blockCount = 0
    }

    /** Feed a mono chunk into the K-weighted loudness accumulator (Pass 1). */
    fun analyzeChunk(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        val end = offset + length
        for (i in offset until end) {
            val k1 = stage1.processSampleDouble(buffer[i].toDouble())
            val k2 = stage2.processSampleDouble(k1)
            currentStepSumSq += k2 * k2
            samplesInStep++
            if (samplesInStep >= stepSizeSamples) {
                commitStep(currentStepSumSq / stepSizeSamples.toDouble())
                currentStepSumSq = 0.0
                samplesInStep = 0
            }
        }
    }

    /** Measure integrated LUFS from an in-memory mono buffer without modifying it. */
    fun measureIntegratedLufs(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset): Float {
        reset()
        analyzeChunk(samples, offset, length)
        return finalizeIntegratedLufs()
    }

    /**
     * Compute integrated LUFS from all accumulated 400 ms K-weighted gating blocks.
     * Returns [Float.NEGATIVE_INFINITY] if the signal is silent / below -70 LUFS.
     */
    fun finalizeIntegratedLufs(): Float {
        // Handle very short clips (< 400 ms) gracefully using accumulated energy
        if (blockCount == 0) {
            val partialSteps = completedSteps
            val partialEnergy = when {
                partialSteps > 0 -> {
                    var sum = 0.0
                    for (i in 0 until partialSteps) sum += stepEnergies[i]
                    sum / partialSteps.toDouble()
                }
                samplesInStep > 0 -> currentStepSumSq / samplesInStep.toDouble()
                else -> 0.0
            }
            if (partialEnergy <= 1e-12) return Float.NEGATIVE_INFINITY
            return (-0.691 + 10.0 * log10(partialEnergy)).toFloat()
        }

        // Step 1: Absolute gate at -70 LUFS
        val absGatePower = 10.0.pow((ABSOLUTE_GATE_LUFS + 0.691) / 10.0)
        var absSum = 0.0
        var absCount = 0
        for (i in 0 until blockCount) {
            val p = blockPowers[i]
            if (p > absGatePower) {
                absSum += p
                absCount++
            }
        }
        if (absCount == 0) return Float.NEGATIVE_INFINITY

        val absMean = absSum / absCount.toDouble()
        val ungatedLufs = -0.691 + 10.0 * log10(absMean)

        // Step 2: Relative gate at (L_abs - 10 LU)
        val relGateLufs = ungatedLufs - 10.0
        val relGatePower = 10.0.pow((relGateLufs + 0.691) / 10.0)
        var relSum = 0.0
        var relCount = 0
        for (i in 0 until blockCount) {
            val p = blockPowers[i]
            if (p > relGatePower) {
                relSum += p
                relCount++
            }
        }
        if (relCount == 0) return ungatedLufs.toFloat()

        val relMean = relSum / relCount.toDouble()
        return (-0.691 + 10.0 * log10(relMean)).toFloat()
    }

    /**
     * Computes linear gain multiplier required to bring the analyzed audio to [targetLufs].
     * Caps boost to [maxGainDb] so near-silent recordings aren't massively amplified.
     */
    fun computeGainDb(
        measuredLufs: Float = finalizeIntegratedLufs(),
        maxGainDb: Float = 24f,
        minGainDb: Float = -24f
    ): Float {
        if (!measuredLufs.isFinite() || measuredLufs <= ABSOLUTE_GATE_LUFS) {
            return 0f
        }
        return (targetLufs - measuredLufs).coerceIn(minGainDb, maxGainDb)
    }

    fun computeGainLinear(
        measuredLufs: Float = finalizeIntegratedLufs(),
        maxGainDb: Float = 24f,
        minGainDb: Float = -24f
    ): Float = dbToLinear(computeGainDb(measuredLufs, maxGainDb, minGainDb))

    /** Apply 2-pass LUFS normalization in place (resets internal analyzer). */
    fun normalizeInPlace(
        samples: FloatArray,
        offset: Int = 0,
        length: Int = samples.size - offset,
        maxGainDb: Float = 24f
    ): Float {
        val measured = measureIntegratedLufs(samples, offset, length)
        val gainDb = computeGainDb(measured, maxGainDb)
        val gain = dbToLinear(gainDb)
        val end = offset + length
        for (i in offset until end) {
            samples[i] *= gain
        }
        return gainDb
    }

    private fun commitStep(stepMeanSquare: Double) {
        stepEnergies[stepWriteIdx] = stepMeanSquare
        stepWriteIdx = (stepWriteIdx + 1) and 3
        completedSteps++
        if (completedSteps >= 4) {
            val blockMean = (stepEnergies[0] + stepEnergies[1] + stepEnergies[2] + stepEnergies[3]) * 0.25
            if (blockCount >= blockPowers.size) {
                blockPowers = blockPowers.copyOf(blockPowers.size * 2)
            }
            blockPowers[blockCount++] = blockMean
        }
    }

    /**
     * Exact ITU-R BS.1770-4 K-weighting bilinear transform coefficients for arbitrary sample rate.
     */
    private fun configureKWeightingFilters(fs: Float) {
        val fsD = fs.toDouble()

        // Stage 1: Acoustic head-model high-shelf pre-filter (+3.9998 dB)
        val f0Shelf = 1681.974450955533
        val gShelfDb = 3.999843853973347
        val qShelf = 0.7071752369554196
        val kShelf = tan(PI * f0Shelf / fsD)
        val vh = 10.0.pow(gShelfDb / 20.0)
        val vb = vh.pow(0.4996667741545416)
        val kSqShelf = kShelf * kShelf
        val a0Shelf = 1.0 + kShelf / qShelf + kSqShelf
        val b0Shelf = (vh + vb * kShelf / qShelf + kSqShelf) / a0Shelf
        val b1Shelf = 2.0 * (kSqShelf - vh) / a0Shelf
        val b2Shelf = (vh - vb * kShelf / qShelf + kSqShelf) / a0Shelf
        val a1Shelf = 2.0 * (kSqShelf - 1.0) / a0Shelf
        val a2Shelf = (1.0 - kShelf / qShelf + kSqShelf) / a0Shelf
        stage1.setCoefficients(b0Shelf, b1Shelf, b2Shelf, 1.0, a1Shelf, a2Shelf)

        // Stage 2: Revised Low-frequency B-weighting (RLB) high-pass filter
        val f0Hpf = 38.13547087602444
        val qHpf = 0.5003270373238773
        val kHpf = tan(PI * f0Hpf / fsD)
        val kSqHpf = kHpf * kHpf
        val a0Hpf = 1.0 + kHpf / qHpf + kSqHpf
        val a1Hpf = 2.0 * (kSqHpf - 1.0) / a0Hpf
        val a2Hpf = (1.0 - kHpf / qHpf + kSqHpf) / a0Hpf
        stage2.setCoefficients(1.0, -2.0, 1.0, a0Hpf, a1Hpf * a0Hpf, a2Hpf * a0Hpf)
    }

    companion object {
        const val DEFAULT_TARGET_LUFS: Float = -16.0f
        const val ABSOLUTE_GATE_LUFS: Double = -70.0
    }
}
