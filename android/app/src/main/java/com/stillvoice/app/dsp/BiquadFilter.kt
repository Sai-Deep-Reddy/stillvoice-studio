package com.stillvoice.app.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin, zero-allocation RBJ biquad filter using Direct Form II Transposed
 * with Double precision state to prevent low-frequency limit cycles and denormals.
 */
class BiquadFilter {
    private var b0: Double = 1.0
    private var b1: Double = 0.0
    private var b2: Double = 0.0
    private var a1: Double = 0.0
    private var a2: Double = 0.0

    private var z1: Double = 0.0
    private var z2: Double = 0.0

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }

    fun setCoefficients(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
        val invA0 = 1.0 / a0
        this.b0 = b0 * invA0
        this.b1 = b1 * invA0
        this.b2 = b2 * invA0
        this.a1 = a1 * invA0
        this.a2 = a2 * invA0
    }

    fun configureBypass() {
        b0 = 1.0
        b1 = 0.0
        b2 = 0.0
        a1 = 0.0
        a2 = 0.0
    }

    fun configureHighPass(sampleRate: Float, cutoffHz: Float, q: Float = BUTTERWORTH_Q) {
        val fc = cutoffHz.toDouble().coerceIn(5.0, sampleRate * 0.45)
        val w0 = 2.0 * PI * fc / sampleRate.toDouble()
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q.toDouble().coerceAtLeast(0.1))

        val b0 = (1.0 + cosW0) * 0.5
        val b1 = -(1.0 + cosW0)
        val b2 = (1.0 + cosW0) * 0.5
        val a0 = 1.0 + alpha
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha
        setCoefficients(b0, b1, b2, a0, a1, a2)
    }

    fun configureLowPass(sampleRate: Float, cutoffHz: Float, q: Float = BUTTERWORTH_Q) {
        val fc = cutoffHz.toDouble().coerceIn(10.0, sampleRate * 0.48)
        val w0 = 2.0 * PI * fc / sampleRate.toDouble()
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q.toDouble().coerceAtLeast(0.1))

        val b0 = (1.0 - cosW0) * 0.5
        val b1 = 1.0 - cosW0
        val b2 = (1.0 - cosW0) * 0.5
        val a0 = 1.0 + alpha
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha
        setCoefficients(b0, b1, b2, a0, a1, a2)
    }

    /** Constant 0 dB peak gain band-pass filter (ideal for sidechain detection). */
    fun configureBandPass(sampleRate: Float, centerHz: Float, q: Float) {
        val fc = centerHz.toDouble().coerceIn(20.0, sampleRate * 0.45)
        val w0 = 2.0 * PI * fc / sampleRate.toDouble()
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q.toDouble().coerceAtLeast(0.1))

        setCoefficients(alpha, 0.0, -alpha, 1.0 + alpha, -2.0 * cosW0, 1.0 - alpha)
    }

    fun configurePeakingEq(sampleRate: Float, freqHz: Float, q: Float, gainDb: Float) {
        if (abs(gainDb) < 0.001f) {
            configureBypass()
            return
        }
        val fc = freqHz.toDouble().coerceIn(10.0, sampleRate * 0.45)
        val a = 10.0.pow(gainDb.toDouble() / 40.0)
        val w0 = 2.0 * PI * fc / sampleRate.toDouble()
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q.toDouble().coerceAtLeast(0.1))

        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW0
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha / a
        setCoefficients(b0, b1, b2, a0, a1, a2)
    }

    fun configureHighShelf(sampleRate: Float, freqHz: Float, gainDb: Float, slope: Float = 1.0f) {
        if (abs(gainDb) < 0.001f) {
            configureBypass()
            return
        }
        val fc = freqHz.toDouble().coerceIn(20.0, sampleRate * 0.45)
        val a = 10.0.pow(gainDb.toDouble() / 40.0)
        val w0 = 2.0 * PI * fc / sampleRate.toDouble()
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val s = slope.toDouble().coerceIn(0.1, 2.0)
        val alpha = sinW0 * 0.5 * sqrt(max(0.0, (a + 1.0 / a) * (1.0 / s - 1.0) + 2.0))
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

        val b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
        val b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
        val b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
        val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
        val a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
        val a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
        setCoefficients(b0, b1, b2, a0, a1, a2)
    }

    fun configureLowShelf(sampleRate: Float, freqHz: Float, gainDb: Float, slope: Float = 1.0f) {
        if (abs(gainDb) < 0.001f) {
            configureBypass()
            return
        }
        val fc = freqHz.toDouble().coerceIn(20.0, sampleRate * 0.45)
        val a = 10.0.pow(gainDb.toDouble() / 40.0)
        val w0 = 2.0 * PI * fc / sampleRate.toDouble()
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val s = slope.toDouble().coerceIn(0.1, 2.0)
        val alpha = sinW0 * 0.5 * sqrt(max(0.0, (a + 1.0 / a) * (1.0 / s - 1.0) + 2.0))
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

        val b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
        val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
        val b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
        val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
        val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
        val a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
        setCoefficients(b0, b1, b2, a0, a1, a2)
    }

    /** Process a single sample with zero allocation. */
    fun processSample(x: Float): Float {
        val xd = x.toDouble()
        val y = b0 * xd + z1
        z1 = b1 * xd - a1 * y + z2
        z2 = b2 * xd - a2 * y
        // Flush denormals
        if (abs(z1) < 1e-18) z1 = 0.0
        if (abs(z2) < 1e-18) z2 = 0.0
        return y.toFloat()
    }

    /** Process a single sample in Double precision (used by K-weighting meter). */
    fun processSampleDouble(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        if (abs(z1) < 1e-24) z1 = 0.0
        if (abs(z2) < 1e-24) z2 = 0.0
        return y
    }

    /** Process a slice of a FloatArray in place. */
    fun processInPlace(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        val end = offset + length
        for (i in offset until end) {
            buffer[i] = processSample(buffer[i])
        }
    }

    companion object {
        const val BUTTERWORTH_Q: Float = 0.70710677f
        const val BUTTERWORTH_4TH_Q1: Float = 0.5411961f
        const val BUTTERWORTH_4TH_Q2: Float = 1.306563f
    }
}

/**
 * 2nd-order (12 dB/oct) or 4th-order (24 dB/oct) Butterworth high-pass filter
 * for stripping wind, handling thumps, and sub-bass rumble (70-100 Hz).
 */
class HighPassFilter(
    sampleRate: Float = 48_000f,
    cutoffHz: Float = 80f,
    fourthOrder: Boolean = true
) {
    private val stage1 = BiquadFilter()
    private val stage2 = BiquadFilter()
    private var useStage2: Boolean = fourthOrder

    init {
        configure(sampleRate, cutoffHz, fourthOrder)
    }

    fun configure(sampleRate: Float, cutoffHz: Float, fourthOrder: Boolean = true) {
        useStage2 = fourthOrder
        if (fourthOrder) {
            stage1.configureHighPass(sampleRate, cutoffHz, BiquadFilter.BUTTERWORTH_4TH_Q1)
            stage2.configureHighPass(sampleRate, cutoffHz, BiquadFilter.BUTTERWORTH_4TH_Q2)
        } else {
            stage1.configureHighPass(sampleRate, cutoffHz, BiquadFilter.BUTTERWORTH_Q)
            stage2.configureBypass()
        }
    }

    fun reset() {
        stage1.reset()
        stage2.reset()
    }

    fun processSample(x: Float): Float {
        val s1 = stage1.processSample(x)
        return if (useStage2) stage2.processSample(s1) else s1
    }

    fun processInPlace(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        stage1.processInPlace(buffer, offset, length)
        if (useStage2) {
            stage2.processInPlace(buffer, offset, length)
        }
    }
}

/**
 * Zero-phase-notch dynamic vocal de-esser targeting 5.0–7.5 kHz sibilance with zero allocations.
 *
 * Uses a single constant-0dB-peak bandpass filter ([sidechainBand]) with 0° phase at center
 * frequency and subtracts `sib * (1f - smoothGainLinear)` smoothly from `x`.
 * When `smoothGainLinear == 1f`, output is 100% bit-exact `x` — zero crossover phase notch,
 * zero 1-sample switching clicks, and zero timbre alteration on normal vowels!
 */
class SplitBandDeEsser(
    private var sampleRate: Float = 48_000f,
    lowHz: Float = 5_000f,
    highHz: Float = 7_500f,
    private var thresholdDb: Float = -24f,
    private var maxReductionDb: Float = 8f,
    private var ratio: Float = 4f
) {
    private val sidechainBand = BiquadFilter()

    private var envLinear: Float = 0f
    private var smoothGainLinear: Float = 1f
    private var attackCoeff: Float = 0f
    private var releaseCoeff: Float = 0f
    private var gainSmoothCoeff: Float = 0f
    private var thresholdLinear: Float = 0f
    private var enabled: Boolean = true

    init {
        configure(sampleRate, lowHz, highHz, thresholdDb, maxReductionDb, ratio, enabled = true)
    }

    fun configure(
        sampleRate: Float,
        lowHz: Float = 5_000f,
        highHz: Float = 7_500f,
        thresholdDb: Float = -24f,
        maxReductionDb: Float = 8f,
        ratio: Float = 4f,
        enabled: Boolean = true
    ) {
        this.sampleRate = sampleRate
        this.thresholdDb = thresholdDb
        this.maxReductionDb = maxReductionDb.coerceIn(0f, 18f)
        this.ratio = ratio.coerceAtLeast(1f)
        this.enabled = enabled

        val center = sqrt(lowHz * highHz)
        val bandwidth = (highHz - lowHz).coerceAtLeast(500f)
        val q = (center / bandwidth).coerceIn(0.6f, 6.0f)

        sidechainBand.configureBandPass(sampleRate, center, q)

        thresholdLinear = dbToLinear(thresholdDb)
        // Smooth 4 ms attack / 60 ms release + 5 ms gain smoothing eliminates sibilance chatter
        attackCoeff = expTimeCoeff(sampleRate, 4.0f)
        releaseCoeff = expTimeCoeff(sampleRate, 60.0f)
        gainSmoothCoeff = expTimeCoeff(sampleRate, 5.0f)
    }

    fun reset() {
        sidechainBand.reset()
        envLinear = 0f
        smoothGainLinear = 1f
    }

    fun processSample(x: Float): Float {
        if (!enabled || maxReductionDb <= 0.01f) return x
        val sib = sidechainBand.processSample(x)
        val absSib = abs(sib)
        envLinear = if (absSib > envLinear) {
            attackCoeff * envLinear + (1f - attackCoeff) * absSib
        } else {
            releaseCoeff * envLinear + (1f - releaseCoeff) * absSib
        }

        val targetGainLinear = if (envLinear > thresholdLinear && envLinear > 1e-7f) {
            val envDb = linearToDb(envLinear)
            val overDb = envDb - thresholdDb
            val reduction = overDb * (1f - 1f / ratio)
            dbToLinear(-reduction.coerceIn(0f, maxReductionDb))
        } else {
            1f
        }

        smoothGainLinear = gainSmoothCoeff * smoothGainLinear + (1f - gainSmoothCoeff) * targetGainLinear
        return x - sib * (1f - smoothGainLinear)
    }

    fun processInPlace(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        if (!enabled || maxReductionDb <= 0.01f) return
        val end = offset + length
        for (i in offset until end) {
            buffer[i] = processSample(buffer[i])
        }
    }
}

internal fun dbToLinear(db: Float): Float = 10.0.pow(db.toDouble() / 20.0).toFloat()

internal fun linearToDb(linear: Float): Float =
    (20.0 * kotlin.math.log10(max(linear.toDouble(), 1e-12))).toFloat()

internal fun expTimeCoeff(sampleRate: Float, timeMs: Float): Float {
    if (timeMs <= 0f) return 0f
    return kotlin.math.exp(-1.0 / (sampleRate.toDouble() * timeMs.toDouble() * 0.001)).toFloat()
}
