package com.stillvoice.app.dsp

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/**
 * Smooth downward expander / gentle noise gate (zero allocation).
 * Attenuates background noise floor between phrases by [rangeDb] (-6 to -12 dB)
 * with a slow release (180 ms default) to avoid abrupt dead-silence pumping.
 */
class DownwardExpander(
    private var sampleRate: Float = 48_000f,
    private var thresholdDb: Float = -42f,
    private var ratio: Float = 2.5f,
    private var rangeDb: Float = -10f,
    private var attackMs: Float = 8f,
    private var releaseMs: Float = 180f,
    private var enabled: Boolean = true
) {
    private var env: Float = 0f
    private var gainLinear: Float = 1f
    private var attackCoeff: Float = 0f
    private var releaseCoeff: Float = 0f
    private var gainAttackCoeff: Float = 0f
    private var gainReleaseCoeff: Float = 0f
    private var minGainLinear: Float = 1f

    init {
        configure(sampleRate, thresholdDb, ratio, rangeDb, attackMs, releaseMs, enabled)
    }

    fun configure(
        sampleRate: Float,
        thresholdDb: Float = -42f,
        ratio: Float = 2.5f,
        rangeDb: Float = -10f,
        attackMs: Float = 8f,
        releaseMs: Float = 180f,
        enabled: Boolean = true
    ) {
        this.sampleRate = sampleRate
        this.thresholdDb = thresholdDb
        this.ratio = ratio.coerceAtLeast(1f)
        this.rangeDb = rangeDb.coerceIn(-36f, 0f)
        this.attackMs = attackMs.coerceAtLeast(0.5f)
        this.releaseMs = releaseMs.coerceAtLeast(10f)
        this.enabled = enabled

        attackCoeff = expTimeCoeff(sampleRate, this.attackMs)
        releaseCoeff = expTimeCoeff(sampleRate, this.releaseMs)
        gainAttackCoeff = expTimeCoeff(sampleRate, 4f)
        gainReleaseCoeff = expTimeCoeff(sampleRate, this.releaseMs)
        minGainLinear = dbToLinear(this.rangeDb)
    }

    fun reset() {
        env = 0f
        gainLinear = 1f
    }

    fun processSample(x: Float): Float {
        if (!enabled || rangeDb >= -0.05f) return x
        val absX = abs(x)
        env = if (absX > env) {
            attackCoeff * env + (1f - attackCoeff) * absX
        } else {
            releaseCoeff * env + (1f - releaseCoeff) * absX
        }

        val envDb = linearToDb(env)
        val targetGain = if (envDb < thresholdDb) {
            val below = thresholdDb - envDb
            val reductionDb = -below * (ratio - 1f)
            dbToLinear(reductionDb.coerceAtLeast(rangeDb)).coerceIn(minGainLinear, 1f)
        } else {
            1f
        }

        gainLinear = if (targetGain > gainLinear) {
            gainAttackCoeff * gainLinear + (1f - gainAttackCoeff) * targetGain
        } else {
            gainReleaseCoeff * gainLinear + (1f - gainReleaseCoeff) * targetGain
        }

        return x * gainLinear
    }

    fun processInPlace(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        if (!enabled || rangeDb >= -0.05f) return
        val end = offset + length
        for (i in offset until end) {
            buffer[i] = processSample(buffer[i])
        }
    }
}

/**
 * Ultra-smooth RMS broadcast vocal compressor with two-stage envelope & linear gain smoothing.
 *
 * Tracks mean-square (`x * x`) power over multiple pitch cycles + smooth linear gain follower
 * so voiced vowels (`100–250 Hz`) never experience intra-cycle `2*F0` gain ripple ("minute vibrations").
 * Zero allocations per sample.
 */
class VocalCompressor(
    private var sampleRate: Float = 48_000f,
    private var thresholdDb: Float = -18f,
    private var ratio: Float = 1.8f,
    private var kneeDb: Float = 8.0f,
    private var attackMs: Float = 20f,
    private var releaseMs: Float = 160f,
    private var makeupDb: Float = 0.4f,
    private var enabled: Boolean = true
) {
    private var envPower: Float = 0f
    private var smoothGain: Float = 1f
    private var rmsAttackCoeff: Float = 0f
    private var rmsReleaseCoeff: Float = 0f
    private var gainAttackCoeff: Float = 0f
    private var gainReleaseCoeff: Float = 0f
    private var makeupLinear: Float = 1f

    init {
        configure(sampleRate, thresholdDb, ratio, kneeDb, attackMs, releaseMs, makeupDb, enabled)
    }

    fun configure(
        sampleRate: Float,
        thresholdDb: Float = -18f,
        ratio: Float = 1.8f,
        kneeDb: Float = 8.0f,
        attackMs: Float = 20f,
        releaseMs: Float = 160f,
        makeupDb: Float = 0.4f,
        enabled: Boolean = true
    ) {
        this.sampleRate = sampleRate
        this.thresholdDb = thresholdDb
        this.ratio = ratio.coerceAtLeast(1f)
        this.kneeDb = kneeDb.coerceAtLeast(0f)
        this.attackMs = attackMs.coerceAtLeast(5f)
        this.releaseMs = releaseMs.coerceAtLeast(40f)
        this.makeupDb = makeupDb
        this.enabled = enabled

        rmsAttackCoeff = expTimeCoeff(sampleRate, max(10f, this.attackMs * 0.7f))
        rmsReleaseCoeff = expTimeCoeff(sampleRate, max(150f, this.releaseMs))
        gainAttackCoeff = expTimeCoeff(sampleRate, 6f)
        gainReleaseCoeff = expTimeCoeff(sampleRate, max(140f, this.releaseMs))
        makeupLinear = dbToLinear(makeupDb)
    }

    fun reset() {
        envPower = 0f
        smoothGain = 1f
    }

    fun processSample(x: Float): Float {
        if (!enabled) return x
        val sq = x * x
        envPower = if (sq > envPower) {
            rmsAttackCoeff * envPower + (1f - rmsAttackCoeff) * sq
        } else {
            rmsReleaseCoeff * envPower + (1f - rmsReleaseCoeff) * sq
        }

        val rmsEnv = kotlin.math.sqrt(max(envPower.toDouble(), 1e-16)).toFloat()
        val envDb = linearToDb(rmsEnv)
        val halfKnee = kneeDb * 0.5f
        val slope = 1f / ratio - 1f
        val gainDb = when {
            kneeDb > 0f && envDb > thresholdDb - halfKnee && envDb < thresholdDb + halfKnee -> {
                val delta = envDb - thresholdDb + halfKnee
                slope * delta * delta / (2f * kneeDb)
            }
            envDb >= thresholdDb + halfKnee -> {
                slope * (envDb - thresholdDb)
            }
            else -> 0f
        }

        val targetGain = dbToLinear(gainDb)
        smoothGain = if (targetGain < smoothGain) {
            gainAttackCoeff * smoothGain + (1f - gainAttackCoeff) * targetGain
        } else {
            gainReleaseCoeff * smoothGain + (1f - gainReleaseCoeff) * targetGain
        }

        return x * smoothGain * makeupLinear
    }

    fun processInPlace(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        if (!enabled) return
        val end = offset + length
        for (i in offset until end) {
            buffer[i] = processSample(buffer[i])
        }
    }
}

/**
 * Gentle analog-style tanh soft clipper to add subtle vocal warmth and tame micro-transients.
 * Zero allocations.
 */
class SoftClipper(
    private var driveDb: Float = 1.5f,
    private var enabled: Boolean = true
) {
    private var driveLinear: Float = 1f
    private var invNorm: Float = 1f

    init {
        configure(driveDb, enabled)
    }

    fun configure(driveDb: Float, enabled: Boolean = true) {
        this.driveDb = driveDb.coerceIn(0f, 12f)
        this.enabled = enabled
        driveLinear = dbToLinear(this.driveDb)
        invNorm = if (driveLinear > 1.001f) {
            (1.0 / tanh(driveLinear.toDouble())).toFloat()
        } else {
            1f
        }
    }

    fun processSample(x: Float): Float {
        if (!enabled || driveDb <= 0.05f) return x
        val clamped = x.coerceIn(-1.5f, 1.5f)
        return (tanh((clamped * driveLinear).toDouble()) * invNorm).toFloat()
    }

    fun processInPlace(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        if (!enabled || driveDb <= 0.05f) return
        val end = offset + length
        for (i in offset until end) {
            buffer[i] = processSample(buffer[i])
        }
    }
}

/**
 * Smooth broadcast brickwall true-peak limiter with 4x cubic Hermite inter-sample peak
 * detection, lookahead delay ring buffer, and O(1) amortized monotonic-deque gain ramp.
 *
 * Eliminates the harsh crackling caused by single-sample gain steps by ramping gain smoothly
 * downward across the entire [lookaheadMs] window BEFORE a transient exits the delay buffer.
 * Guarantees output stays strictly <= [ceilingDbtp] (default -1.0 dBTP). Zero allocations.
 */
class TruePeakLimiter(
    private var sampleRate: Float = 48_000f,
    private var ceilingDbtp: Float = -1.0f,
    lookaheadMs: Float = 5.0f,
    releaseMs: Float = 80.0f
) {
    private var ceilingLinear: Float = dbToLinear(ceilingDbtp - SAFETY_MARGIN_DB)
    private var hardCeilingLinear: Float = dbToLinear(ceilingDbtp - 0.03f)
    private var lookaheadSamples: Int = max(32, (sampleRate * lookaheadMs * 0.001f).toInt())
    private var delayBuffer: FloatArray = FloatArray(lookaheadSamples)
    private var writeIdx: Int = 0
    private var sampleIndex: Long = 0L

    // O(1) amortized monotonic deque storing (sampleIndex, requiredGain) over [lookaheadSamples]
    private var dequeCapacity: Int = lookaheadSamples + 4
    private var dequeIndices: LongArray = LongArray(dequeCapacity)
    private var dequeGains: FloatArray = FloatArray(dequeCapacity)
    private var dequeHead: Int = 0
    private var dequeTail: Int = 0
    private var dequeSize: Int = 0

    // Two-stage smooth gain follower: lookahead attack + smooth release
    private var gainStage1: Float = 1f
    private var gainStage2: Float = 1f
    private var attackCoeff: Float = 0f
    private var releaseCoeff: Float = 0f

    // 4-point history for 4x cubic Hermite inter-sample peak estimation
    private var h0 = 0f
    private var h1 = 0f
    private var h2 = 0f
    private var h3 = 0f

    val latencySamples: Int
        get() = lookaheadSamples

    init {
        configure(sampleRate, ceilingDbtp, lookaheadMs, releaseMs)
    }

    fun configure(
        sampleRate: Float,
        ceilingDbtp: Float = -1.0f,
        lookaheadMs: Float = 5.0f,
        releaseMs: Float = 80.0f
    ) {
        val newLookahead = max(32, (sampleRate * lookaheadMs * 0.001f).toInt())
        if (newLookahead != delayBuffer.size) {
            lookaheadSamples = newLookahead
            delayBuffer = FloatArray(lookaheadSamples)
            dequeCapacity = lookaheadSamples + 4
            dequeIndices = LongArray(dequeCapacity)
            dequeGains = FloatArray(dequeCapacity)
            reset()
        }
        this.sampleRate = sampleRate
        this.ceilingDbtp = ceilingDbtp
        // 0.15 dB target headroom below ceiling keeps smooth ramp away from hard clamp
        this.ceilingLinear = dbToLinear(ceilingDbtp - SAFETY_MARGIN_DB)
        this.hardCeilingLinear = dbToLinear(ceilingDbtp - 0.03f)
        // Reach ~99.6% of target attenuation smoothly over the full lookahead window
        this.attackCoeff = kotlin.math.exp(-5.5 / lookaheadSamples.toDouble()).toFloat()
        this.releaseCoeff = expTimeCoeff(sampleRate, releaseMs.coerceAtLeast(10f))
    }

    fun reset() {
        delayBuffer.fill(0f)
        writeIdx = 0
        sampleIndex = 0L
        dequeHead = 0
        dequeTail = 0
        dequeSize = 0
        gainStage1 = 1f
        gainStage2 = 1f
        h0 = 0f
        h1 = 0f
        h2 = 0f
        h3 = 0f
    }

    fun processSample(x: Float): Float {
        // 1. Shift 4-point history for 4x cubic Hermite inter-sample peak estimation
        h0 = h1
        h1 = h2
        h2 = h3
        h3 = x

        val truePeak = estimateTruePeak4x(h0, h1, h2, h3)
        val requiredGain = if (truePeak > ceilingLinear && truePeak > 1e-9f) {
            (ceilingLinear / truePeak).coerceIn(0.01f, 1f)
        } else {
            1f
        }

        // 2. Push requiredGain into monotonic increasing deque and evict expired samples
        val expireBefore = sampleIndex - lookaheadSamples.toLong()
        while (dequeSize > 0 && dequeIndices[dequeHead] <= expireBefore) {
            dequeHead = (dequeHead + 1) % dequeCapacity
            dequeSize--
        }
        while (dequeSize > 0) {
            val backIdx = (dequeTail - 1 + dequeCapacity) % dequeCapacity
            if (dequeGains[backIdx] >= requiredGain) {
                dequeTail = backIdx
                dequeSize--
            } else {
                break
            }
        }
        dequeIndices[dequeTail] = sampleIndex
        dequeGains[dequeTail] = requiredGain
        dequeTail = (dequeTail + 1) % dequeCapacity
        dequeSize++
        sampleIndex++

        val windowMinGain = if (dequeSize > 0) dequeGains[dequeHead] else 1f

        // 3. Smooth two-stage gain envelope (zero 1-sample step discontinuities!)
        gainStage1 = if (windowMinGain < gainStage1) {
            attackCoeff * gainStage1 + (1f - attackCoeff) * windowMinGain
        } else {
            releaseCoeff * gainStage1 + (1f - releaseCoeff) * windowMinGain
        }
        // Second smoothing pole removes corners on fast gain reversals
        val smoothCoeff = if (gainStage1 < gainStage2) attackCoeff else releaseCoeff
        gainStage2 = smoothCoeff * gainStage2 + (1f - smoothCoeff) * gainStage1

        // 4. Read delayed sample and apply silky-smooth lookahead gain
        val delayed = delayBuffer[writeIdx]
        delayBuffer[writeIdx] = x
        writeIdx++
        if (writeIdx >= lookaheadSamples) writeIdx = 0

        val out = delayed * gainStage2
        // Safety guard strictly <= ceilingDbtp (only engages for microscopic residual overs)
        return out.coerceIn(-hardCeilingLinear, hardCeilingLinear)
    }

    fun processInPlace(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        val end = offset + length
        for (i in offset until end) {
            buffer[i] = processSample(buffer[i])
        }
    }

    /** Flush lookahead buffer tail into [output] (up to [latencySamples] samples). */
    fun flushTail(output: FloatArray, offset: Int = 0, count: Int = lookaheadSamples): Int {
        val n = min(count, min(lookaheadSamples, output.size - offset))
        for (i in 0 until n) {
            output[offset + i] = processSample(0f)
        }
        return n
    }

    private fun estimateTruePeak4x(p0: Float, p1: Float, p2: Float, p3: Float): Float {
        var peak = max(abs(p1), abs(p2))
        val a = -0.5f * p0 + 1.5f * p1 - 1.5f * p2 + 0.5f * p3
        val b = p0 - 2.5f * p1 + 2.0f * p2 - 0.5f * p3
        val c = -0.5f * p0 + 0.5f * p2
        val d = p1

        val s1 = abs(((a * 0.25f + b) * 0.25f + c) * 0.25f + d)
        if (s1 > peak) peak = s1
        val s2 = abs(((a * 0.5f + b) * 0.5f + c) * 0.5f + d)
        if (s2 > peak) peak = s2
        val s3 = abs(((a * 0.75f + b) * 0.75f + c) * 0.75f + d)
        if (s3 > peak) peak = s3

        return max(peak, abs(p3))
    }

    companion object {
        private const val SAFETY_MARGIN_DB = 0.15f
    }
}
