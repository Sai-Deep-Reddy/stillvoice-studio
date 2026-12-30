package com.stillvoice.app.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Adaptive 48 kHz STFT Spectral Noise Suppressor (pure Kotlin, zero per-frame allocations).
 *
 * Algorithm:
 * - Overlap-add STFT (`fftSize = 1024`, `hopSize = 256`, 75% overlap, sqrt-Hann COLA window)
 * - Asymmetric minimum-statistics noise floor tracker with soft speech-presence probability
 *   (tracks stationary hum, fan, hiss, AC, and slowly drifting ambience without swallowing vowels)
 * - Ephraim-Malah decision-directed a priori SNR estimator blended with generalized Wiener gain
 * - Tunable [overSubtraction] and spectral [gainFloorDb] (`Natural` vs `Strong`)
 * - 3-bin frequency smoothing + asymmetric temporal smoothing to eliminate musical noise / gurgling
 */
class SpectralNoiseSuppressor(
    private var sampleRate: Float = 48_000f,
    val fftSize: Int = DEFAULT_FFT_SIZE,
    val hopSize: Int = DEFAULT_HOP_SIZE,
    private var overSubtraction: Float = 1.30f,
    gainFloorDb: Float = -18.0f,
    private var enabled: Boolean = true
) {
    private val numBins: Int = fftSize / 2 + 1
    private val fft = FftRadix2(fftSize)
    private val window: FloatArray = fft.sqrtHannWindow
    private val olaNorm: Float

    // Ring buffers for streaming zero-alloc overlap-add
    private val inputBuffer = FloatArray(fftSize)
    private val outputBuffer = FloatArray(fftSize)
    private var hopPos: Int = 0
    private var frameCount: Long = 0L

    // Scratch arrays (allocated once)
    private val real = FloatArray(fftSize)
    private val imag = FloatArray(fftSize)
    private val power = FloatArray(numBins)
    private val smoothPower = FloatArray(numBins)
    private val noisePsd = FloatArray(numBins)
    private val primedNoisePsd = FloatArray(numBins)
    private val minPsd = FloatArray(numBins)
    private val prevSpeechPsd = FloatArray(numBins)
    private val rawGain = FloatArray(numBins)
    private val smoothGain = FloatArray(numBins)
    private val prevGain = FloatArray(numBins)
    private val freqSmoothTemp = FloatArray(numBins)
    private val frameEnergyScratch = FloatArray(fftSize)

    // Sub-window minimum statistics tracker (tracks min power across ~1.54 s rolling span)
    private val numSubWindows = 8
    private val subWinLenFrames = 36 // ~192 ms per sub-window @ 48k/256 hop -> ~1.54 s span
    private val subWinMin = Array(numSubWindows) { FloatArray(numBins) { 1e-6f } }
    private val currentSubMin = FloatArray(numBins) { 1e-6f }
    private var subWinFrameCounter: Int = 0
    private var subWinIdx: Int = 0
    private var noisePrimed: Boolean = false
    private var gainsInitialized: Boolean = false

    // Tunable parameters
    private var gainFloorLinear: Float = dbToLinear(gainFloorDb)
    private var ddAlpha: Float = 0.96f          // Decision-directed smoothing
    private var gainAttackCoeff: Float = 0.25f  // Fast rise when speech starts
    private var gainReleaseCoeff: Float = 0.72f // Smooth decay to avoid warbling
    private var noiseUpAlpha: Float = 0.03f     // Gentle drift upward during quiet pauses
    private var noiseDownAlpha: Float = 0.05f   // Smooth tracking downward when noise drops
    private var biasCompensation: Float = 1.95f // Minimum-statistics bias compensation (Martin 2001)

    // Pre-computed bin weights to gently preserve low vocal fundamental & reduce hiss bias
    private val binWeight = FloatArray(numBins) { 1f }

    /** Algorithmic latency introduced by the STFT window overlap (in samples). */
    val latencySamples: Int
        get() = fftSize

    init {
        // Compute exact COLA normalization factor for sqrt-Hann window at hopSize
        var sumSq = 0.0
        var i = 0
        while (i < fftSize) {
            val w = window[i].toDouble()
            sumSq += w * w
            i += hopSize
        }
        olaNorm = if (sumSq > 1e-6) (1.0 / sumSq).toFloat() else 0.5f
        configure(sampleRate, overSubtraction, gainFloorDb, enabled)
        reset()
    }

    fun configure(
        sampleRate: Float,
        overSubtraction: Float = 1.30f,
        gainFloorDb: Float = -18.0f,
        enabled: Boolean = true
    ) {
        this.sampleRate = sampleRate
        this.overSubtraction = overSubtraction.coerceIn(0.6f, 3.5f)
        this.gainFloorLinear = dbToLinear(gainFloorDb.coerceIn(-40f, -3f))
        this.enabled = enabled

        // Slightly gentler over-subtraction in core speech formants (150-3500 Hz)
        // and slightly firmer above 4.5 kHz to control hiss cleanly
        val binHz = sampleRate / fftSize.toFloat()
        for (k in 0 until numBins) {
            val f = k * binHz
            binWeight[k] = when {
                f < 120f -> 1.15f
                f < 3200f -> 0.92f
                f < 5500f -> 1.05f
                else -> 1.15f
            }
        }
    }

    fun reset() {
        inputBuffer.fill(0f)
        outputBuffer.fill(0f)
        power.fill(0f)
        smoothPower.fill(0f)
        noisePsd.fill(1e-7f)
        primedNoisePsd.fill(1e-7f)
        minPsd.fill(1e-7f)
        prevSpeechPsd.fill(0f)
        rawGain.fill(1f)
        smoothGain.fill(1f)
        prevGain.fill(1f)
        currentSubMin.fill(1e6f)
        for (w in 0 until numSubWindows) {
            subWinMin[w].fill(1e6f)
        }
        subWinFrameCounter = 0
        subWinIdx = 0
        hopPos = 0
        frameCount = 0L
        noisePrimed = false
        gainsInitialized = false
    }

    /**
     * Offline helper: scans [samples] to initialize the noise PSD from the quietest
     * ~12% of non-zero frames (percentile floor estimation). Avoids poor frame-0 guesses
     * when a recording begins immediately with speech or a loud transient.
     */
    fun analyzeAndPrime(samples: FloatArray, length: Int = samples.size) {
        if (length < fftSize) return
        val totalFrames = (length - fftSize) / hopSize + 1
        val step = max(1, totalFrames / 160) // Sample up to ~160 frames evenly
        val maxSampled = min(totalFrames, (totalFrames + step - 1) / step)
        if (maxSampled < 4) return

        // Compute frame energies to pick quietest frames
        val energies = FloatArray(maxSampled)
        val frameOffsets = IntArray(maxSampled)
        var count = 0
        var f = 0
        while (f < totalFrames && count < maxSampled) {
            val start = f * hopSize
            var e = 0.0
            var i = 0
            while (i < fftSize) {
                val s = samples[start + i]
                e += (s * s).toDouble()
                i += 2
            }
            energies[count] = (e / (fftSize / 2)).toFloat()
            frameOffsets[count] = start
            count++
            f += step
        }

        // Insertion sort indices by ascending energy (small array <= 160)
        val order = IntArray(count) { it }
        for (i in 1 until count) {
            val key = order[i]
            val keyE = energies[key]
            var j = i - 1
            while (j >= 0 && energies[order[j]] > keyE) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = key
        }

        // Skip strictly dead digital zeros when choosing quiet noise frames
        var firstNonZero = 0
        while (firstNonZero < count && energies[order[firstNonZero]] < 1e-10f) {
            firstNonZero++
        }
        val available = count - firstNonZero
        if (available < 2) return

        // Distinguish recordings with genuine quiet/noise gaps from uninterrupted speech/tones.
        // Check the 5th percentile vs 80th percentile so even dense speech (92% speech, 8% pauses)
        // accurately detects the quiet noise floor without averaging speech frames into noisePsd!
        val minActiveEnergy = energies[order[firstNonZero]]
        val quietRef = energies[order[firstNonZero + (available * 0.05f).toInt().coerceIn(0, available - 1)]]
        val loudRef = energies[order[firstNonZero + (available * 0.80f).toInt().coerceIn(0, available - 1)]]
        val hasQuietNoiseGaps = loudRef > 1e-9f && (quietRef / loudRef) < 0.25f

        if (!hasQuietNoiseGaps) {
            // Uninterrupted signal (no pauses): seed a conservative broadband floor well below
            // active signal energy so continuous speech harmonics are never mistaken for noise.
            val totalBinRef = max(1e-7f, loudRef * 0.01f) // ~ -20 dB below active energy
            for (k in 0 until numBins) {
                noisePsd[k] = totalBinRef
                primedNoisePsd[k] = totalBinRef
                smoothPower[k] = totalBinRef
                minPsd[k] = totalBinRef
                currentSubMin[k] = totalBinRef
                prevSpeechPsd[k] = 0f
                prevGain[k] = 1f
                smoothGain[k] = 1f
                for (w in 0 until numSubWindows) {
                    subWinMin[w][k] = totalBinRef
                }
            }
            noisePrimed = true
            gainsInitialized = true
            return
        }

        // Average PSD across the quietest ~8% of frames, strictly rejecting any frame > 2.5x
        // the quietest noise frame so active speech is NEVER averaged into noisePsd!
        val maxCandidate = max(2, min(14, (available * 0.08f).toInt()))
        val energyCeiling = max(minActiveEnergy * 2.5f, quietRef * 1.8f)
        var endIdx = firstNonZero
        while (endIdx < min(count, firstNonZero + maxCandidate)) {
            if (endIdx > firstNonZero + 1 && energies[order[endIdx]] > energyCeiling) {
                break
            }
            endIdx++
        }
        val actualTake = endIdx - firstNonZero
        if (actualTake <= 0) return

        noisePsd.fill(0f)
        for (idx in firstNonZero until endIdx) {
            val start = frameOffsets[order[idx]]
            for (i in 0 until fftSize) {
                real[i] = samples[start + i] * window[i]
                imag[i] = 0f
            }
            fft.forward(real, imag)
            for (k in 0 until numBins) {
                val re = real[k]
                val im = imag[k]
                noisePsd[k] += re * re + im * im
            }
        }
        val invTake = 1f / actualTake
        for (k in 0 until numBins) {
            val psd = max(1e-7f, noisePsd[k] * invTake * 1.05f)
            noisePsd[k] = psd
            primedNoisePsd[k] = psd
            smoothPower[k] = psd
            minPsd[k] = psd
            currentSubMin[k] = psd
            prevSpeechPsd[k] = 0f
            // Initialize gains to floor so t = 0.00 s starts dead clean (zero 200 ms fade-in!)
            prevGain[k] = gainFloorLinear
            smoothGain[k] = gainFloorLinear
            for (w in 0 until numSubWindows) {
                subWinMin[w][k] = psd
            }
        }
        noisePrimed = true
        gainsInitialized = false

        // Pre-fill STFT ring buffer with reflected head samples so the very first emitted
        // frame at t = 0.00 s is already fully analyzed & suppressed (zero startup transient!).
        if (length >= hopSize * 2) {
            val warmupLen = min(fftSize, length)
            for (i in 0 until warmupLen) {
                val mirrorIdx = (warmupLen - 1 - i).coerceIn(0, length - 1)
                inputBuffer[fftSize - warmupLen + i] = samples[mirrorIdx]
            }
            // Compute initial gain directly from the first real window, bypassing slow release
            for (i in 0 until fftSize) {
                val srcIdx = min(i, length - 1)
                real[i] = samples[srcIdx] * window[i]
                imag[i] = 0f
            }
            fft.forward(real, imag)
            for (k in 0 until numBins) {
                power[k] = real[k] * real[k] + imag[k] * imag[k]
            }
            computeGains()
            freqSmoothTemp[0] = 0.75f * rawGain[0] + 0.25f * rawGain[1]
            for (k in 1 until numBins - 1) {
                freqSmoothTemp[k] = 0.22f * rawGain[k - 1] + 0.56f * rawGain[k] + 0.22f * rawGain[k + 1]
            }
            freqSmoothTemp[numBins - 1] = 0.25f * rawGain[numBins - 2] + 0.75f * rawGain[numBins - 1]
            for (k in 0 until numBins) {
                val initG = max(gainFloorLinear, min(1f, freqSmoothTemp[k]))
                prevGain[k] = initG
                smoothGain[k] = initG
            }
            gainsInitialized = true
        }
    }

    /** Process a single streaming sample with zero heap allocations. */
    fun processSample(x: Float): Float {
        if (!enabled) return x

        val out = outputBuffer[hopPos]
        outputBuffer[hopPos] = 0f
        inputBuffer[fftSize - hopSize + hopPos] = x
        hopPos++

        if (hopPos >= hopSize) {
            processHop()
            // Shift input & output ring buffers left by hopSize
            System.arraycopy(inputBuffer, hopSize, inputBuffer, 0, fftSize - hopSize)
            System.arraycopy(outputBuffer, hopSize, outputBuffer, 0, fftSize - hopSize)
            outputBuffer.fill(0f, fftSize - hopSize, fftSize)
            hopPos = 0
        }
        return out
    }

    /** Process a slice of a FloatArray in place (zero allocations). */
    fun processInPlace(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size - offset) {
        if (!enabled) return
        val end = offset + length
        for (i in offset until end) {
            buffer[i] = processSample(buffer[i])
        }
    }

    /** Flush the internal overlap-add tail (up to [latencySamples] samples). */
    fun flushTail(output: FloatArray, offset: Int = 0, count: Int = latencySamples): Int {
        val n = min(count, min(latencySamples, output.size - offset))
        for (i in 0 until n) {
            output[offset + i] = processSample(0f)
        }
        return n
    }

    private fun processHop() {
        // 1. Analysis windowing
        for (i in 0 until fftSize) {
            real[i] = inputBuffer[i] * window[i]
            imag[i] = 0f
        }

        // 2. Forward FFT
        fft.forward(real, imag)

        // 3. Power spectrum
        for (k in 0 until numBins) {
            val re = real[k]
            val im = imag[k]
            power[k] = re * re + im * im
        }

        // 4. Adaptive noise floor estimation (minimum statistics + speech presence probability)
        updateNoiseEstimate()

        // 5. Compute decision-directed SNR + generalized Wiener / spectral-subtraction gain
        computeGains()

        // 6. Speech-preserving frequency smoothing:
        // Smooths low/mid-SNR bins to kill isolated musical-noise spikes, while never allowing
        // quiet inter-harmonic bins to pull down strong speech harmonics (rawGain >= 0.70f)!
        freqSmoothTemp[0] = if (rawGain[0] >= 0.70f) rawGain[0] else 0.75f * rawGain[0] + 0.25f * rawGain[1]
        for (k in 1 until numBins - 1) {
            val g0 = rawGain[k]
            val avg3 = 0.22f * rawGain[k - 1] + 0.56f * g0 + 0.22f * rawGain[k + 1]
            freqSmoothTemp[k] = if (g0 >= 0.70f) max(g0 * 0.96f, avg3) else avg3
        }
        val last = numBins - 1
        freqSmoothTemp[last] = if (rawGain[last] >= 0.70f) {
            rawGain[last]
        } else {
            0.25f * rawGain[last - 1] + 0.75f * rawGain[last]
        }

        // 7. Asymmetric temporal smoothing + floor clamping
        // On the very first active frame when primed, jump directly to target gain (no 200 ms fade-in!)
        if (!gainsInitialized && noisePrimed) {
            for (k in 0 until numBins) {
                val target = max(gainFloorLinear, min(1f, freqSmoothTemp[k]))
                smoothGain[k] = target
                prevGain[k] = target
            }
            gainsInitialized = true
        } else {
            for (k in 0 until numBins) {
                val target = max(gainFloorLinear, min(1f, freqSmoothTemp[k]))
                val prev = prevGain[k]
                val g = if (target > prev) {
                    gainAttackCoeff * prev + (1f - gainAttackCoeff) * target
                } else {
                    gainReleaseCoeff * prev + (1f - gainReleaseCoeff) * target
                }
                smoothGain[k] = g
                prevGain[k] = g
            }
        }

        // 8. Apply gain symmetrically to Hermitian complex spectrum
        real[0] *= smoothGain[0]
        imag[0] *= smoothGain[0]
        for (k in 1 until numBins - 1) {
            val g = smoothGain[k]
            real[k] *= g
            imag[k] *= g
            val mirror = fftSize - k
            real[mirror] *= g
            imag[mirror] *= g
        }
        val nyq = numBins - 1
        real[nyq] *= smoothGain[nyq]
        imag[nyq] *= smoothGain[nyq]

        // 9. Inverse FFT + synthesis window + overlap-add
        fft.inverse(real, imag)
        for (i in 0 until fftSize) {
            outputBuffer[i] += real[i] * window[i] * olaNorm
        }

        frameCount++
    }

    private fun updateNoiseEstimate() {
        val warmupFrames = (fftSize / hopSize).toLong() // Partial zero-padded ring buffer frames

        // When primed offline, ignore the initial partial-zero overlap frames so they
        // never pull smoothPower or the rolling minimum down toward 0.
        if (noisePrimed && frameCount < warmupFrames) {
            return
        }

        // Quick warmup during the first ~10 frames (~53 ms) if offline prime wasn't called
        if (!noisePrimed && frameCount < 10L) {
            val alpha = 1f / (frameCount.toFloat() + 1f)
            for (k in 0 until numBins) {
                val p = max(1e-7f, power[k])
                val updated = if (frameCount == 0L) p else (1f - alpha) * noisePsd[k] + alpha * p
                noisePsd[k] = updated
                smoothPower[k] = updated
                minPsd[k] = updated
                currentSubMin[k] = updated
                for (w in 0 until numSubWindows) {
                    subWinMin[w][k] = updated
                }
            }
            return
        }

        // Smooth instantaneous power spectrum across time (reduces Rayleigh variance on noise)
        for (k in 0 until numBins) {
            val p = power[k]
            smoothPower[k] = 0.82f * smoothPower[k] + 0.18f * p

            // Soft speech-presence probability using local a posteriori SNR
            val nEst = max(1e-7f, noisePsd[k])
            val snrPost = smoothPower[k] / nEst
            // Sigmoid-like mapping: 0 when snrPost <= 1.5, 1 when snrPost >= 3.5
            val pSpeech = ((snrPost - 1.5f) / 2.0f).coerceIn(0f, 1f)

            // Only update rolling sub-window minimum when bin is not dominated by speech
            if (pSpeech < 0.5f && smoothPower[k] < currentSubMin[k]) {
                currentSubMin[k] = smoothPower[k]
            }
            var m = currentSubMin[k]
            for (w in 0 until numSubWindows) {
                if (subWinMin[w][k] < m) m = subWinMin[w][k]
            }
            minPsd[k] = max(1e-7f, m)

            // Asymmetric update gated by (1 - pSpeech) so speech never raises noise floor.
            // When pSpeech >= 0.85, rate is strictly 0.0f (MCRA freeze during speech!).
            val targetNoise = minPsd[k] * biasCompensation
            val rawUpdated = when {
                targetNoise < nEst -> {
                    (1f - noiseDownAlpha) * nEst + noiseDownAlpha * targetNoise
                }
                pSpeech >= 0.85f -> {
                    nEst
                }
                else -> {
                    val rate = noiseUpAlpha * (1f - pSpeech)
                    (1f - rate) * nEst + rate * min(smoothPower[k], targetNoise)
                }
            }
            val bounded = if (noisePrimed) {
                val pRef = primedNoisePsd[k]
                rawUpdated.coerceIn(pRef * 0.65f, pRef * 1.6f)
            } else {
                rawUpdated
            }
            noisePsd[k] = max(1e-7f, bounded)
        }

        // Advance rolling minimum-statistics sub-window
        subWinFrameCounter++
        if (subWinFrameCounter >= subWinLenFrames) {
            subWinFrameCounter = 0
            val dest = subWinMin[subWinIdx]
            System.arraycopy(currentSubMin, 0, dest, 0, numBins)
            currentSubMin.fill(1e6f)
            subWinIdx = (subWinIdx + 1) % numSubWindows
        }
    }

    private fun computeGains() {
        val alpha = ddAlpha
        val oneMinusAlpha = 1f - alpha
        val floor = gainFloorLinear

        for (k in 0 until numBins) {
            val p = max(0f, power[k])
            val n = max(1e-7f, noisePsd[k] * overSubtraction * binWeight[k])

            // A posteriori SNR (gamma)
            val gamma = min(p / n, 100f)
            val excess = max(0f, gamma - 1f)

            // Decision-directed a priori SNR (xi)
            val prevTerm = prevSpeechPsd[k] / n
            val xi = max(1e-4f, alpha * prevTerm + oneMinusAlpha * excess)

            // Blend Ephraim-Malah-inspired Wiener gain with gentle suppression curve
            val wiener = xi / (xi + 1f)
            // Soft spectral exponent keeps breath/consonants natural while reducing stationary hiss
            val shaped = if (wiener > 0.001f) wiener.pow(0.85f) else 0f
            val g = max(floor, min(1f, shaped))
            rawGain[k] = g

            // Store estimated clean speech PSD for next frame's decision-directed update
            prevSpeechPsd[k] = g * g * p
        }
    }

    companion object {
        const val DEFAULT_FFT_SIZE: Int = 1024
        const val DEFAULT_HOP_SIZE: Int = 256
    }
}
