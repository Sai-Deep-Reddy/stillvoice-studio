package com.stillvoice.app.dsp

import com.stillvoice.app.ai.ModelManager
import com.stillvoice.app.ai.SherpaDpdfNetEngine
import com.stillvoice.app.model.EnhanceOptions
import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.NoiseReductionLevel
import com.stillvoice.app.model.VoiceClarityLevel
import com.stillvoice.app.model.VoiceIsolationLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class BroadcastDspChainTest {

    private val sampleRate = 48_000

    @Test
    fun fftRoundTripErrorIsBelow1eMinus4() {
        val rng = Random(42)
        for (size in intArrayOf(256, 512, 1024, 2048)) {
            val fft = FftRadix2(size)
            val original = FloatArray(size) { (rng.nextFloat() * 2f - 1f) * 0.9f }
            val re = original.copyOf()
            val im = FloatArray(size)

            fft.forward(re, im)
            fft.inverse(re, im)

            var maxErr = 0f
            for (i in 0 until size) {
                maxErr = max(maxErr, abs(re[i] - original[i]))
                maxErr = max(maxErr, abs(im[i]))
            }
            assertTrue(
                "FFT size=$size round-trip max error $maxErr exceeded 1e-4",
                maxErr < 1e-4f
            )
        }
    }

    @Test
    fun hpfAttenuates30HzRumbleByMoreThan12Db() {
        val n = sampleRate // 1 second @ 48 kHz
        val input = FloatArray(n) { i ->
            (0.5 * sin(2.0 * PI * 30.0 * i / sampleRate)).toFloat()
        }
        val hpf = HighPassFilter(sampleRate.toFloat(), cutoffHz = 80f, fourthOrder = true)
        val output = input.copyOf()
        hpf.processInPlace(output)

        // Measure steady-state RMS over the second half to exclude filter startup transient
        val inRms = rms(input, n / 2, n)
        val outRms = rms(output, n / 2, n)
        val attenuationDb = 20.0 * log10(inRms / max(outRms, 1e-12))

        assertTrue(
            "Expected >12 dB attenuation at 30 Hz, got ${"%.2f".format(attenuationDb)} dB",
            attenuationDb > 12.0
        )

        // Also confirm 1 kHz speech fundamental/formant passes virtually untouched (<0.5 dB loss)
        val speechTone = FloatArray(n) { i ->
            (0.5 * sin(2.0 * PI * 1000.0 * i / sampleRate)).toFloat()
        }
        hpf.reset()
        val speechOut = speechTone.copyOf()
        hpf.processInPlace(speechOut)
        val passDiffDb = abs(20.0 * log10(rms(speechOut, n / 2, n) / rms(speechTone, n / 2, n)))
        assertTrue("1 kHz passband changed by ${"%.3f".format(passDiffDb)} dB", passDiffDb < 0.5)
    }

    @Test
    fun spectralDenoiserImprovesSnrOnNoisySpeechSignal() {
        val rng = Random(12345)
        val totalSamples = sampleRate * 3 // 3 seconds @ 48 kHz
        val cleanSpeech = FloatArray(totalSamples)
        val noise = FloatArray(totalSamples)

        // Speech-like signal: active voiced harmonic bursts (0.6s..1.4s and 1.8s..2.6s)
        // with quiet noise-only gaps so noise floor is realistically represented.
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate
            val inBurst1 = t in 0.6..1.4
            val inBurst2 = t in 1.8..2.6
            if (inBurst1 || inBurst2) {
                val localT = if (inBurst1) t - 0.6 else t - 1.8
                val env = sin(PI * (localT / 0.8)).coerceIn(0.0, 1.0)
                val f0 = 155.0 + 18.0 * sin(2.0 * PI * 3.0 * localT)
                val harmonic =
                    0.45 * sin(2.0 * PI * f0 * t) +
                        0.30 * sin(2.0 * PI * (f0 * 2.0) * t) +
                        0.18 * sin(2.0 * PI * (f0 * 4.0) * t) +
                        0.12 * sin(2.0 * PI * (f0 * 7.0) * t)
                cleanSpeech[i] = (0.35 * env * harmonic).toFloat()
            }
            // Stationary fan hum (120 Hz) + broadband white hiss
            val hum = 0.025 * sin(2.0 * PI * 120.0 * t)
            val hiss = 0.028 * (rng.nextFloat() * 2.0 - 1.0)
            noise[i] = (hum + hiss).toFloat()
        }

        val noisy = FloatArray(totalSamples) { cleanSpeech[it] + noise[it] }

        // Test STRONG preset noise suppressor directly for pure SNR measurement
        val denoiser = SpectralNoiseSuppressor(
            sampleRate = sampleRate.toFloat(),
            overSubtraction = 2.0f,
            gainFloorDb = -24.0f,
            enabled = true
        )
        denoiser.analyzeAndPrime(noisy, totalSamples)
        val latency = denoiser.latencySamples
        val denoised = FloatArray(totalSamples)
        var outIdx = 0
        for (i in 0 until totalSamples) {
            val s = denoiser.processSample(noisy[i])
            if (i >= latency) denoised[outIdx++] = s
        }
        denoiser.flushTail(denoised, outIdx, totalSamples - outIdx)

        // Compare noise-only region (0.1s..0.5s) and active speech region (0.8s..1.2s)
        val noiseStart = (sampleRate * 0.1).toInt()
        val noiseEnd = (sampleRate * 0.5).toInt()
        val speechStart = (sampleRate * 0.8).toInt()
        val speechEnd = (sampleRate * 1.2).toInt()

        val inputSnrDb = 20.0 * log10(
            rms(noisy, speechStart, speechEnd) / max(rms(noisy, noiseStart, noiseEnd), 1e-9)
        )
        val outputSnrDb = 20.0 * log10(
            rms(denoised, speechStart, speechEnd) / max(rms(denoised, noiseStart, noiseEnd), 1e-9)
        )
        val snrImprovementDb = outputSnrDb - inputSnrDb

        assertTrue(
            "Expected meaningful SNR improvement (>6 dB), got ${"%.2f".format(snrImprovementDb)} dB " +
                "(in=${"%.2f".format(inputSnrDb)}, out=${"%.2f".format(outputSnrDb)})",
            snrImprovementDb > 6.0
        )
    }

    @Test
    fun lufsNormalizerHitsMinus16TargetWithinHalfLu() {
        val n = sampleRate * 4 // 4 seconds for steady BS.1770 gating blocks
        val quiet = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            // Speech-like dual-tone at low level (~ -30 LUFS)
            (0.025 * (0.7 * sin(2.0 * PI * 440.0 * t) + 0.3 * sin(2.0 * PI * 1100.0 * t))).toFloat()
        }
        val normalizer = LufsNormalizer(sampleRate.toFloat(), targetLufs = -16.0f)
        val beforeLufs = normalizer.measureIntegratedLufs(quiet)
        assertTrue("Quiet test signal should be below -24 LUFS, got $beforeLufs", beforeLufs < -24f)

        normalizer.normalizeInPlace(quiet)
        val afterLufs = normalizer.measureIntegratedLufs(quiet)
        val errorLu = abs(afterLufs - (-16.0f))
        assertTrue(
            "Expected normalized LUFS within ±0.5 LU of -16.0, got $afterLufs (err=$errorLu)",
            errorLu <= 0.5f
        )

        // Also test full BroadcastDspChain on a realistic signal
        val chain = BroadcastDspChain(sampleRate)
        val speech = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            (0.08 * (0.6 * sin(2.0 * PI * 220.0 * t) + 0.4 * sin(2.0 * PI * 880.0 * t))).toFloat()
        }
        val result = chain.processBuffer(speech, sampleRate, EnhancePreset.PODCAST, wetDryMix = 1.0f)
        assertNotNull("Expected non-null measured LUFS", result.lufsIntegrated)
        val chainErr = abs(result.lufsIntegrated!! - (-16.0f))
        assertTrue(
            "BroadcastDspChain Podcast LUFS=${result.lufsIntegrated} deviated by $chainErr LU from -16.0",
            chainErr <= 0.5f
        )
    }

    @Test
    fun truePeakLimiterEnforcesMinus1DbtpCeiling() {
        val n = sampleRate * 2
        val hotSignal = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            // Intentionally hot signal (+6 dBFS peaks) including high-frequency content
            // that produces inter-sample peaks between discrete samples!
            val burst = if (i % 8000 in 0..200) 2.2 else 1.5
            (burst * sin(2.0 * PI * 997.0 * t + 0.37) +
                0.7 * sin(2.0 * PI * 11_700.0 * t + 0.21)).toFloat()
        }

        val limiter = TruePeakLimiter(sampleRate.toFloat(), ceilingDbtp = -1.0f)
        val output = hotSignal.copyOf()
        limiter.processInPlace(output)

        val ceilingLinear = dbToLinear(-1.0f) + 1e-4f
        var maxSamplePeak = 0f
        for (s in output) {
            assertFalse("Limiter produced NaN/Inf", s.isNaN() || s.isInfinite())
            maxSamplePeak = max(maxSamplePeak, abs(s))
        }
        assertTrue(
            "Sample peak $maxSamplePeak exceeded -1.0 dBTP ceiling ($ceilingLinear)",
            maxSamplePeak <= ceilingLinear
        )

        // Verify via BroadcastDspChain end-to-end as well
        val chain = BroadcastDspChain(sampleRate)
        val res = chain.processBuffer(hotSignal, sampleRate, EnhancePreset.STRONG, wetDryMix = 1.0f)
        val resMax = res.samples.maxOf { abs(it) }
        assertTrue(
            "BroadcastDspChain output peak $resMax exceeded -1.0 dBTP ceiling ($ceilingLinear)",
            resMax <= ceilingLinear
        )
    }

    @Test
    fun wetDryMixingIsExactAndLengthPreserved() {
        val n = sampleRate
        val input = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            (0.2 * sin(2.0 * PI * 400.0 * t) + 0.05 * sin(2.0 * PI * 30.0 * t)).toFloat()
        }
        val chain = BroadcastDspChain(sampleRate)

        val dryResult = chain.processBuffer(input, sampleRate, EnhancePreset.PODCAST, wetDryMix = 0.0f)
        val wetResult = chain.processBuffer(input, sampleRate, EnhancePreset.PODCAST, wetDryMix = 1.0f)
        val midResult = chain.processBuffer(input, sampleRate, EnhancePreset.PODCAST, wetDryMix = 0.5f)

        assertEquals(n, dryResult.samples.size)
        assertEquals(n, wetResult.samples.size)
        assertEquals(n, midResult.samples.size)

        var maxDryErr = 0f
        var maxMidErr = 0f
        for (i in 0 until n) {
            maxDryErr = max(maxDryErr, abs(dryResult.samples[i] - input[i]))
            val expectedMid = (input[i] * 0.5f + wetResult.samples[i] * 0.5f)
            maxMidErr = max(maxMidErr, abs(midResult.samples[i] - expectedMid))
        }
        assertTrue("wetDry=0.0 should match dry input exactly, maxErr=$maxDryErr", maxDryErr < 1e-5f)
        assertTrue("wetDry=0.5 should match linear blend, maxErr=$maxMidErr", maxMidErr < 1e-4f)
    }

    @Test
    fun streamingProcessFrameIsStableAndFinite() {
        val chain = BroadcastDspChain(sampleRate)
        val frameSize = 480 // 10 ms @ 48 kHz
        val frame = FloatArray(frameSize)
        val rng = Random(7)

        repeat(50) { block ->
            for (i in 0 until frameSize) {
                val t = (block * frameSize + i).toDouble() / sampleRate
                frame[i] = (0.18 * sin(2.0 * PI * 260.0 * t) + 0.02 * (rng.nextFloat() * 2f - 1f)).toFloat()
            }
            chain.processFrame(frame, frameSize, sampleRate, EnhancePreset.PODCAST, wetDryMix = 0.85f)
            for (s in frame) {
                assertFalse("Streaming frame produced NaN/Inf", s.isNaN() || s.isInfinite())
                assertTrue("Streaming frame sample out of ceiling: $s", abs(s) <= 1.0f)
            }
        }
    }

    @Test
    fun sherpaEngineFallsBackCleanlyWhenAarOrModelMissing() {
        val chain = BroadcastDspChain(sampleRate)
        val engine = SherpaDpdfNetEngine(modelManager = null, dspChain = chain)
        val n = sampleRate
        val input = FloatArray(n) { i ->
            (0.1 * sin(2.0 * PI * 350.0 * i / sampleRate)).toFloat()
        }
        val res = engine.enhanceBuffer(input, sampleRate, EnhancePreset.NATURAL, wetDryMix = 1.0f)
        assertEquals(n, res.samples.size)
        assertEquals(BroadcastDspChain.ENGINE_NAME, res.engineName)
        assertTrue(ModelManager.CATALOG.size >= 3)
        assertTrue(
            ModelManager.CATALOG.any { it.id == ModelManager.MODEL_DPDFNET2_48K && it.expectedSizeBytes == 10_596_848L }
        )
        assertTrue(
            ModelManager.CATALOG.any { it.id == ModelManager.MODEL_DPDFNET8_48K && it.expectedSizeBytes == 14_857_107L }
        )
    }

    @Test
    fun deEsserReducesLoudSibilanceBurst() {
        val n = sampleRate / 2
        val sibilance = FloatArray(n) { i ->
            (0.45 * sin(2.0 * PI * 6_200.0 * i / sampleRate)).toFloat()
        }
        val deEsser = SplitBandDeEsser(
            sampleRate = sampleRate.toFloat(),
            lowHz = 5_000f,
            highHz = 7_500f,
            thresholdDb = -24f,
            maxReductionDb = 8f,
            ratio = 4f
        )
        val out = sibilance.copyOf()
        deEsser.processInPlace(out)
        val reductionDb = 20.0 * log10(rms(sibilance, n / 4, n) / max(rms(out, n / 4, n), 1e-12))
        assertTrue("Expected de-esser to attenuate 6.2 kHz burst (>3 dB), got $reductionDb dB", reductionDb > 3.0)
    }

    @Test
    fun startupFrameAtTimeZeroIsAlreadySuppressed() {
        val rng = Random(99)
        val totalSamples = sampleRate * 2 // 0..0.5s noise, 0.5..1.5s speech+noise, 1.5..2.0s noise
        val noisy = FloatArray(totalSamples) { i ->
            val t = i.toDouble() / sampleRate
            val noise = 0.03 * sin(2.0 * PI * 110.0 * t) + 0.03 * (rng.nextFloat() * 2.0 - 1.0)
            val speech = if (t in 0.5..1.5) {
                0.30 * sin(2.0 * PI * 220.0 * t) + 0.15 * sin(2.0 * PI * 660.0 * t)
            } else 0.0
            (speech + noise).toFloat()
        }

        val chain = BroadcastDspChain(sampleRate)
        val res = chain.processBufferWithParams(
            input = noisy,
            sampleRateHz = sampleRate,
            params = DspChainParams.forOptions(NoiseReductionLevel.STRONG, VoiceClarityLevel.OFF),
            wetDryMix = 1.0f
        )

        // Check the VERY FIRST 150 ms (t = 0.00..0.15 s) — must ALREADY be suppressed (>8 dB),
        // with NO 200 ms fade-in delay letting background noise leak at the start!
        val headEnd = (sampleRate * 0.15).toInt()
        val headDropDb = 20.0 * log10(rms(noisy, 0, headEnd) / max(rms(res.samples, 0, headEnd), 1e-9))
        assertTrue(
            "Expected startup t=0..0.15s noise already reduced by >8 dB, got ${"%.2f".format(headDropDb)} dB",
            headDropDb > 8.0
        )
        assertNotNull("Expected non-null noiseReductionDb metric", res.noiseReductionDb)
        assertTrue(
            "Expected reported noiseReductionDb > 6 dB, got ${res.noiseReductionDb}",
            res.noiseReductionDb!! > 6.0f
        )
    }

    @Test
    fun podcastAndWarmStudioAreCrackleFreeOnHotSpeech() {
        val rng = Random(2026)
        val n = sampleRate * 2
        val hotSpeech = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            // Dynamic speech-like envelope with smooth raised-cosine hot plosives (no synthetic 1-sample step)
            val cyclePos = i % 12_000
            val pulse = if (cyclePos in 0..800) {
                0.32 + 0.53 * sin(PI * cyclePos / 800.0)
            } else {
                0.32
            }
            val voiced = 0.55 * sin(2.0 * PI * 185.0 * t) +
                0.30 * sin(2.0 * PI * 555.0 * t) +
                0.15 * sin(2.0 * PI * 1400.0 * t)
            (pulse * voiced + 0.004 * (rng.nextFloat() * 2f - 1f)).toFloat()
        }

        val chain = BroadcastDspChain(sampleRate)
        val ceilingLinear = dbToLinear(-1.0f) + 1e-4f

        for (params in listOf(
            DspChainParams.forPreset(EnhancePreset.PODCAST),
            DspChainParams.forOptions(NoiseReductionLevel.NATURAL, VoiceClarityLevel.WARM_STUDIO),
            DspChainParams.forOptions(NoiseReductionLevel.OFF, VoiceClarityLevel.CLEAR)
        )) {
            val res = chain.processBufferWithParams(hotSpeech, sampleRate, params, wetDryMix = 1.0f)
            var maxPeak = 0f
            var maxStep = 0f
            var secondDiffEnergy = 0.0
            for (i in 0 until n) {
                val s = res.samples[i]
                assertFalse("Output contained NaN/Inf", s.isNaN() || s.isInfinite())
                maxPeak = max(maxPeak, abs(s))
                if (i > 0) {
                    maxStep = max(maxStep, abs(s - res.samples[i - 1]))
                }
                if (i >= 2) {
                    val d2 = (s - 2f * res.samples[i - 1] + res.samples[i - 2]).toDouble()
                    secondDiffEnergy += d2 * d2
                }
            }
            val secondDiffRms = sqrt(secondDiffEnergy / (n - 2))
            assertTrue("Peak $maxPeak exceeded -1.0 dBTP ceiling ($ceilingLinear)", maxPeak <= ceilingLinear)
            // Smooth speech (<2 kHz dominated) must have small derivative & tiny 2nd-diff energy at 48 kHz;
            // single-sample limiter steps or hard clipping create huge spikes.
            assertTrue("Harsh sample-to-sample transient crackle detected: maxStep=$maxStep", maxStep < 0.24f)
            assertTrue("High-frequency crackle/distortion detected: d2Rms=$secondDiffRms", secondDiffRms < 0.02)
        }
    }

    @Test
    fun separateNoiseReductionAndVoiceClarityModes() {
        val rng = Random(314)
        val n = sampleRate * 2
        val noisy = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val noise = 0.025 * (rng.nextFloat() * 2.0 - 1.0)
            val speech = if (t in 0.5..1.5) 0.14 * sin(2.0 * PI * 320.0 * t) else 0.0
            (speech + noise).toFloat()
        }

        val chain = BroadcastDspChain(sampleRate)
        val engine = SherpaDpdfNetEngine(modelManager = null, dspChain = chain)

        // Verify default EnhanceOptions pre-selects the full 3-stage winning pairing (Clean + Quiet + Clear)
        val defaultOpts = EnhanceOptions()
        assertEquals(NoiseReductionLevel.NATURAL, defaultOpts.noiseReduction)
        assertEquals(VoiceIsolationLevel.QUIET, defaultOpts.isolation)
        assertEquals(VoiceClarityLevel.CLEAR, defaultOpts.voiceClarity)

        // 1. Pure Noise Reduction (Clarity OFF, Isolation OFF): suppresses noise, does NOT apply LUFS boost
        val nrOnly = engine.enhanceBufferWithOptions(
            input = noisy,
            sampleRateHz = sampleRate,
            options = EnhanceOptions(
                noiseReduction = NoiseReductionLevel.STRONG,
                isolation = VoiceIsolationLevel.OFF,
                voiceClarity = VoiceClarityLevel.OFF,
                wetDryMix = 1.0f,
                preferredModelId = ModelManager.DENOISER_BUILTIN_DSP
            )
        )
        val noiseOnlyInRms = rms(noisy, 0, (sampleRate * 0.4).toInt())
        val noiseOnlyOutRms = rms(nrOnly.samples, 0, (sampleRate * 0.4).toInt())
        val speechInRms = rms(noisy, (sampleRate * 0.7).toInt(), (sampleRate * 1.3).toInt())
        val speechOutRms = rms(nrOnly.samples, (sampleRate * 0.7).toInt(), (sampleRate * 1.3).toInt())
        assertTrue("Pure NR should attenuate noise floor", noiseOnlyOutRms < noiseOnlyInRms * 0.4)
        // Without Clarity/LUFS boost, speech level stays close to original (within ~3 dB)
        val speechGainDb = abs(20.0 * log10(speechOutRms / max(speechInRms, 1e-9)))
        assertTrue("Pure NR should NOT boost speech loudness, diff=${"%.2f".format(speechGainDb)} dB", speechGainDb < 3.0)

        // 2. Pure Voice Clarity (NR OFF, Isolation OFF): applies clarity + LUFS mastering, reports null noiseReductionDb
        val clarityOnly = engine.enhanceBufferWithOptions(
            input = noisy,
            sampleRateHz = sampleRate,
            options = EnhanceOptions(
                noiseReduction = NoiseReductionLevel.OFF,
                isolation = VoiceIsolationLevel.OFF,
                voiceClarity = VoiceClarityLevel.CLEAR,
                wetDryMix = 1.0f,
                preferredModelId = ModelManager.DENOISER_BUILTIN_DSP
            )
        )
        assertTrue("Voice Clarity only label should reflect Voice Clarity", clarityOnly.engineName.contains("Voice Clarity"))
        assertEquals(null, clarityOnly.noiseReductionDb)
        assertNotNull(clarityOnly.lufsIntegrated)
    }

    @Test
    fun voiceIsolationQuietAndSilentBoothFloorsWork() {
        val rng = Random(777)
        val total = sampleRate * 3 // 0..0.8s noise gap, 0.8..1.8s speech, 1.8..3.0s noise gap
        val signal = FloatArray(total) { i ->
            val t = i.toDouble() / sampleRate
            val noise = 0.018 * (rng.nextFloat() * 2.0 - 1.0)
            val speech = if (t in 0.8..1.8) 0.28 * sin(2.0 * PI * 240.0 * t) else 0.0
            (speech + noise).toFloat()
        }

        val gate = VoiceIsolationGate()

        // QUIET mode (-48 dB floor)
        val quietOut = signal.copyOf()
        gate.processInPlace(quietOut, sampleRate, floorDb = VoiceIsolationLevel.QUIET.floorDb)
        val quietDropDb = gate.measureGapAttenuationDb(
            signal, quietOut, (sampleRate * 2.3).toInt(), (sampleRate * 2.9).toInt()
        )
        assertTrue("Expected QUIET gap drop >24 dB, got $quietDropDb dB", quietDropDb > 24f)

        // SILENT_BOOTH mode (-54 dB smooth floor, zero digital holes)
        val silentOut = signal.copyOf()
        gate.processInPlace(silentOut, sampleRate, floorDb = VoiceIsolationLevel.SILENT_BOOTH.floorDb)
        val silentDropDb = gate.measureGapAttenuationDb(
            signal, silentOut, (sampleRate * 2.3).toInt(), (sampleRate * 2.9).toInt()
        )
        assertTrue("Expected SILENT_BOOTH gap drop >45 dB, got $silentDropDb dB", silentDropDb > 45f)

        // Active speech middle region (1.0..1.6s) MUST remain exact 1.0x unity gain!
        val spStart = (sampleRate * 1.0).toInt()
        val spEnd = (sampleRate * 1.6).toInt()
        var maxSpeechDiff = 0f
        for (i in spStart until spEnd) {
            maxSpeechDiff = max(maxSpeechDiff, abs(silentOut[i] - signal[i]))
        }
        assertTrue("Voice isolation altered active speech timbre! maxDiff=$maxSpeechDiff", maxSpeechDiff < 1e-5f)
    }

    @Test
    fun voiceIsolationPreservesPlosiveOnsetWithoutClicks() {
        val total = sampleRate * 2
        val signal = FloatArray(total) { i ->
            val t = i.toDouble() / sampleRate
            val noise = if (i % 2 == 0) 0.008 else -0.008
            // Sharp plosive onset at t = 0.60 s
            val speech = if (t in 0.60..1.10) 0.35 * sin(2.0 * PI * 300.0 * t) else 0.0
            (speech + noise).toFloat()
        }
        val gate = VoiceIsolationGate(preRollMs = 50f, holdMs = 220f, attackMs = 8f, releaseMs = 160f)
        val out = signal.copyOf()
        gate.processInPlace(out, sampleRate, floorDb = VoiceIsolationLevel.SILENT_BOOTH.floorDb)

        // Verify the very first 20 ms of the plosive onset (0.60..0.62 s) is preserved at ~1.0x gain!
        val onsetStart = (sampleRate * 0.60).toInt()
        val onsetEnd = (sampleRate * 0.62).toInt()
        val onsetInRms = rms(signal, onsetStart, onsetEnd)
        val onsetOutRms = rms(out, onsetStart, onsetEnd)
        assertTrue(
            "Plosive onset clipped! in=$onsetInRms out=$onsetOutRms",
            onsetOutRms > onsetInRms * 0.95
        )
    }

    @Test
    fun threeStageVoiceOverPipelineKeepsGapsSilentAfterLufsBoost() {
        val rng = Random(555)
        val total = sampleRate * 3 // Quiet speech (-28 LUFS) with noise gaps
        val signal = FloatArray(total) { i ->
            val t = i.toDouble() / sampleRate
            val noise = 0.006 * (rng.nextFloat() * 2.0 - 1.0)
            val speech = if (t in 0.7..1.7) 0.045 * sin(2.0 * PI * 280.0 * t) else 0.0
            (speech + noise).toFloat()
        }

        val engine = SherpaDpdfNetEngine(modelManager = null, dspChain = BroadcastDspChain(sampleRate))
        val res = engine.enhanceBufferWithOptions(
            input = signal,
            sampleRateHz = sampleRate,
            options = EnhanceOptions(
                noiseReduction = NoiseReductionLevel.NATURAL,
                isolation = VoiceIsolationLevel.SILENT_BOOTH,
                voiceClarity = VoiceClarityLevel.CLEAR,
                wetDryMix = 1.0f,
                preferredModelId = ModelManager.DENOISER_BUILTIN_DSP
            )
        )

        // Gap after hold/release tail (2.4..2.9 s) must stay very quiet (<-50 dBFS) even after -16 LUFS boost!
        val gapRms = rms(res.samples, (sampleRate * 2.4).toInt(), (sampleRate * 2.9).toInt())
        val gapDbfs = 20.0 * log10(max(gapRms, 1e-12))
        assertTrue(
            "Expected quiet gap (<-50 dBFS) after 3-stage VO + LUFS boost, got ${"%.1f".format(gapDbfs)} dBFS",
            gapDbfs < -50.0
        )
        // Speech region should be noticeably boosted toward -16 LUFS
        val speechInRms = rms(signal, (sampleRate * 0.9).toInt(), (sampleRate * 1.5).toInt())
        val speechOutRms = rms(res.samples, (sampleRate * 0.9).toInt(), (sampleRate * 1.5).toInt())
        assertTrue("Expected Clarity stage to lift quiet speech", speechOutRms > speechInRms * 1.5)
        // Check catalog now includes Silero VAD, fast INT8, GTCRN, HD 48k, VoxLock, DeepFilterNet3
        assertTrue(ModelManager.CATALOG.any { it.id == ModelManager.MODEL_SILERO_VAD_INT8 })
        assertTrue(ModelManager.CATALOG.any { it.id == ModelManager.MODEL_DPDFNET2_48K })
        assertTrue(ModelManager.CATALOG.any { it.id == ModelManager.MODEL_DPDFNET8_48K })
        assertTrue(ModelManager.CATALOG.any { it.id == ModelManager.MODEL_GTCRN_SIMPLE })
        assertTrue(ModelManager.CATALOG.filter { !it.isDeveloperPlugin }.size >= 4)
    }

    @Test
    fun rawHighFreqHissIsAttenuatedByDspFallback() {
        val rng = Random(4242)
        val n = sampleRate * 2
        val highHissNoisy = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val hfHiss = 0.03 * sin(2.0 * PI * 9_500.0 * t) + 0.02 * (rng.nextFloat() * 2.0 - 1.0)
            val speech = if (t in 0.5..1.5) 0.20 * sin(2.0 * PI * 300.0 * t) else 0.0
            (speech + hfHiss).toFloat()
        }

        val chain = BroadcastDspChain(sampleRate)
        val sherpa = SherpaDpdfNetEngine(modelManager = null, dspChain = chain)

        val res = sherpa.enhanceBufferWithOptions(
            input = highHissNoisy,
            sampleRateHz = sampleRate,
            options = EnhanceOptions(
                noiseReduction = NoiseReductionLevel.STRONG,
                isolation = VoiceIsolationLevel.QUIET,
                voiceClarity = VoiceClarityLevel.CLEAR,
                wetDryMix = 1.0f,
                preferredModelId = ModelManager.MODEL_DPDFNET2_48K
            )
        )
        assertEquals(n, res.samples.size)
        val gapInRms = rms(highHissNoisy, 0, (sampleRate * 0.35).toInt())
        val gapOutRms = rms(res.samples, 0, (sampleRate * 0.35).toInt())
        val dropDb = 20.0 * log10(gapInRms / max(gapOutRms, 1e-12))
        assertTrue("Expected >18 dB reduction of HF hiss in quiet gap, got $dropDb dB", dropDb > 18.0)

        assertTrue(DspChainParams.forOptions(NoiseReductionLevel.NATURAL, VoiceClarityLevel.CLEAR).presenceDb <= 1.1f)
        assertTrue(DspChainParams.forOptions(NoiseReductionLevel.NATURAL, VoiceClarityLevel.WARM_STUDIO).presenceDb <= 1.5f)
    }

    @Test
    fun voiceIsolationNeverErasesContinuousAudioWhenVadFails() {
        // Reproduces exact bug on Recording Dec 27 · 21:02 (39.6s continuous -19 dBFS audio):
        // Silero VAD falsely returns near-zero probabilities for >90% of frames under SILENT_BOOTH (-90 dB).
        val n = sampleRate * 4
        val continuous = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            (0.14 * sin(2.0 * PI * 320.0 * t) + 0.08 * sin(2.0 * PI * 860.0 * t)).toFloat()
        }
        val numVadFrames = n / ((sampleRate * 32) / 1000) + 1
        val failingVadProbs = FloatArray(numVadFrames) { idx ->
            if (idx % 14 == 0) 0.72f else 0.02f // Only ~7% active — mimicking the real bug!
        }

        val gate = VoiceIsolationGate()
        val out = continuous.copyOf()
        val activeFrac = gate.processInPlace(
            samples = out,
            sampleRateHz = sampleRate,
            floorDb = VoiceIsolationLevel.SILENT_BOOTH.floorDb,
            speechProbs = failingVadProbs,
            vadHopMs = 32f
        )

        val inRms = rms(continuous, 0, n)
        val outRms = rms(out, 0, n)
        val lossDb = 20.0 * log10(inRms / max(outRms, 1e-12))
        assertTrue("Continuous audio must stay open when VAD fails, got activeFrac=$activeFrac", activeFrac > 0.90f)
        assertTrue("Continuous audio lost $lossDb dB due to erroneous gating!", lossDb < 0.5)
    }

    @Test
    fun voiceIsolationRescuesLoudSpeechBurstWhileGatingQuietGaps() {
        // Speech with real quiet gaps, where VAD falsely drops to 0.0 during the 2nd speech burst.
        val rng = Random(888)
        val n = sampleRate * 4
        val signal = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val noise = 0.004 * (rng.nextFloat() * 2.0 - 1.0)
            val speech = when {
                t in 0.5..1.3 -> 0.20 * sin(2.0 * PI * 240.0 * t)
                t in 2.2..3.0 -> 0.18 * sin(2.0 * PI * 300.0 * t)
                else -> 0.0
            }
            (speech + noise).toFloat()
        }
        val hopSamples = (sampleRate * 32) / 1000
        val numVadFrames = (n + hopSamples - 1) / hopSamples
        val vadProbs = FloatArray(numVadFrames) { f ->
            val t = (f * hopSamples).toDouble() / sampleRate
            // Only label 1st burst as speech; mistakenly return 0.0 on the 2nd burst!
            if (t in 0.5..1.3) 0.85f else 0.02f
        }

        val gate = VoiceIsolationGate()
        val out = signal.copyOf()
        gate.processInPlace(
            samples = out,
            sampleRateHz = sampleRate,
            floorDb = VoiceIsolationLevel.SILENT_BOOTH.floorDb,
            speechProbs = vadProbs,
            vadHopMs = 32f
        )

        // 2nd speech burst (2.4..2.8 s) MUST be rescued at unity gain!
        val b2In = rms(signal, (sampleRate * 2.4).toInt(), (sampleRate * 2.8).toInt())
        val b2Out = rms(out, (sampleRate * 2.4).toInt(), (sampleRate * 2.8).toInt())
        assertTrue("2nd speech burst was erased! in=$b2In out=$b2Out", b2Out > b2In * 0.95)

        // Quiet noise gap (3.6..3.95 s) after 300 ms hold + 200 ms release tail matches new -54 dB studio floor!
        val gapDropDb = gate.measureGapAttenuationDb(
            signal, out, (sampleRate * 3.6).toInt(), (sampleRate * 3.95).toInt()
        )
        assertTrue("Quiet gap was not silenced! drop=$gapDropDb dB", gapDropDb >= 50f)
        // Verify DeepFilterNet3 Fft960 round-trip & ERB filterbank band count
        val widths = com.stillvoice.app.ai.DeepFilterNet3Engine.computeErbWidths()
        assertEquals(32, widths.size)
        assertEquals(481, widths.sum())
        val fft960 = com.stillvoice.app.ai.DeepFilterNet3Engine.Fft960()
        val rng960 = Random(960)
        val tdIn = FloatArray(960) { (rng960.nextFloat() * 2f - 1f) * 0.8f }
        fft960.forwardReal(tdIn)
        fft960.inverseReal(fft960.outRe.copyOf(), fft960.outIm.copyOf())
        var maxErr960 = 0f
        for (i in 0 until 960) {
            maxErr960 = max(maxErr960, abs(fft960.outTd[i] - tdIn[i]))
        }
        assertTrue("Fft960 round-trip max error $maxErr960 exceeded 1e-4", maxErr960 < 1e-4f)
    }

    @Test
    fun realAudioNoNoiseLeakAfter2sAndDenseSpeechSilencingWorks() {
        // 1. Verify DPDFNet-2 16k + 48k + TEN VAD catalog entries
        assertTrue(
            ModelManager.CATALOG.any {
                it.id == ModelManager.MODEL_TEN_VAD_INT8 && it.expectedSizeBytes == 129_534L
            }
        )
        assertTrue(
            ModelManager.CATALOG.any {
                it.id == ModelManager.MODEL_DPDFNET2_16K && it.expectedSizeBytes == 10_249_356L
            }
        )
        assertTrue(
            ModelManager.CATALOG.any {
                it.id == ModelManager.MODEL_DPDFNET2_48K && it.expectedSizeBytes == 10_596_848L
            }
        )

        // 2. Test 10-second streaming + offline denoising to guarantee zero noise leak after 2 seconds!
        val rng = Random(2029)
        val total = sampleRate * 10 // 10 seconds @ 48 kHz
        val noisy = FloatArray(total) { i ->
            val t = i.toDouble() / sampleRate
            val stationaryNoise = 0.022 * sin(2.0 * PI * 125.0 * t) + 0.025 * (rng.nextFloat() * 2.0 - 1.0)
            // Speech active 88% of the time (only short pauses at 0..0.4s, 4.6..5.0s, 9.5..10.0s)
            val inPause = (t < 0.4) || (t in 4.6..5.0) || (t > 9.5)
            val speech = if (!inPause) {
                0.24 * sin(2.0 * PI * 210.0 * t) + 0.14 * sin(2.0 * PI * 630.0 * t)
            } else 0.0
            (speech + stationaryNoise).toFloat()
        }

        val engine = SherpaDpdfNetEngine(modelManager = null, dspChain = BroadcastDspChain(sampleRate))
        val res = engine.enhanceBufferWithOptions(
            input = noisy,
            sampleRateHz = sampleRate,
            options = EnhanceOptions(
                noiseReduction = NoiseReductionLevel.STRONG,
                isolation = VoiceIsolationLevel.QUIET,
                voiceClarity = VoiceClarityLevel.OFF,
                wetDryMix = 1.0f,
                preferredModelId = ModelManager.DENOISER_BUILTIN_DSP
            )
        )

        // Compare noise suppression in early gap (0.05..0.30s) vs late gap (9.65..9.95s after 9.5s of speech!)
        val earlyDropDb = 20.0 * log10(
            rms(noisy, (sampleRate * 0.05).toInt(), (sampleRate * 0.30).toInt()) /
                max(rms(res.samples, (sampleRate * 0.05).toInt(), (sampleRate * 0.30).toInt()), 1e-9)
        )
        val lateDropDb = 20.0 * log10(
            rms(noisy, (sampleRate * 9.65).toInt(), (sampleRate * 9.95).toInt()) /
                max(rms(res.samples, (sampleRate * 9.65).toInt(), (sampleRate * 9.95).toInt()), 1e-9)
        )
        assertTrue("Early gap noise drop too low: $earlyDropDb dB", earlyDropDb > 20.0)
        assertTrue("Late gap (t=9.65..9.95s) leaked background noise! drop=$lateDropDb dB", lateDropDb > 20.0)

        // Verify speech at t=6.0..8.0s is preserved (<1.5 dB change)
        val spIn = rms(noisy, sampleRate * 6, sampleRate * 8)
        val spOut = rms(res.samples, sampleRate * 6, sampleRate * 8)
        val spDiffDb = abs(20.0 * log10(spOut / max(spIn, 1e-9)))
        assertTrue("Speech level changed by $spDiffDb dB at t=6..8s", spDiffDb < 1.5)

        // 3. If real test-audio/df_noisy_48k.wav & df_clean_48k.wav are present, benchmark real speech+noise!
        val noisyFile = java.io.File("../test-audio/df_noisy_48k.wav")
        val cleanFile = java.io.File("../test-audio/df_clean_48k.wav")
        if (noisyFile.exists() && cleanFile.exists()) {
            val realNoisy = loadPcm16Mono(noisyFile)
            val realClean = loadPcm16Mono(cleanFile)
            val realRes = engine.enhanceBufferWithOptions(
                input = realNoisy,
                sampleRateHz = sampleRate,
                options = EnhanceOptions(
                    noiseReduction = NoiseReductionLevel.NATURAL,
                    isolation = VoiceIsolationLevel.QUIET,
                    voiceClarity = VoiceClarityLevel.OFF,
                    wetDryMix = 1.0f,
                    preferredModelId = ModelManager.DENOISER_BUILTIN_DSP
                )
            )
            assertEquals(realNoisy.size, realRes.samples.size)
            assertNotNull("Expected real noiseReductionDb metric on df_noisy_48k.wav", realRes.noiseReductionDb)
            assertTrue(
                "Expected >8 dB noise reduction on df_noisy_48k.wav, got ${realRes.noiseReductionDb} dB",
                realRes.noiseReductionDb!! > 8.0f
            )
            // Ensure active speech frames (where realClean RMS > -28 dBFS) are never erased
            val win = 2400 // 50 ms @ 48k
            val frames = realClean.size / win
            var speechFrames = 0
            var droppedFrames = 0
            for (f in 0 until frames) {
                val cRms = rms(realClean, f * win, (f + 1) * win)
                if (cRms > 0.04) { // > -28 dBFS clean speech
                    speechFrames++
                    val oRms = rms(realRes.samples, f * win, (f + 1) * win)
                    if (oRms < cRms * 0.25) droppedFrames++
                }
            }
            assertTrue("Expected active speech frames in df_clean_48k.wav", speechFrames > 20)
            assertEquals("Zero active speech frames should be dropped >12 dB on df_noisy_48k.wav", 0, droppedFrames)
        }
    }

    @Test
    fun clarityClearAndWarmPreserveNaturalVoiceWithoutPhaseNotchOrFlutter() {
        val n = sampleRate * 2 // 2 seconds @ 48 kHz
        // Rich multi-harmonic voice signal (150 Hz fundamental + formants up to 6.2 kHz sibilance)
        val voice = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val sib = if (t in 0.8..1.2) 0.08 * sin(2.0 * PI * 6_200.0 * t) else 0.0
            (0.18 * sin(2.0 * PI * 150.0 * t) +
                0.12 * sin(2.0 * PI * 300.0 * t) +
                0.09 * sin(2.0 * PI * 600.0 * t) +
                0.06 * sin(2.0 * PI * 1_800.0 * t) +
                0.04 * sin(2.0 * PI * 4_500.0 * t) +
                sib).toFloat()
        }

        // 1. Verify SplitBandDeEsser is 100% phase-transparent below threshold (zero 4.5 kHz notch!)
        val deEsser = SplitBandDeEsser(
            sampleRate = sampleRate.toFloat(),
            lowHz = 5_000f,
            highHz = 7_500f,
            thresholdDb = -10f,
            maxReductionDb = 6f
        )
        val nonSibVoice = FloatArray(sampleRate / 2) { i ->
            val t = i.toDouble() / sampleRate
            (0.15 * sin(2.0 * PI * 4_500.0 * t) + 0.15 * sin(2.0 * PI * 220.0 * t)).toFloat()
        }
        val deEssedOut = nonSibVoice.copyOf()
        deEsser.processInPlace(deEssedOut)
        var maxBypassErr = 0f
        for (i in nonSibVoice.indices) {
            maxBypassErr = max(maxBypassErr, abs(deEssedOut[i] - nonSibVoice[i]))
        }
        assertTrue("De-esser altered non-sibilant voice phase/timbre! maxErr=$maxBypassErr", maxBypassErr < 1e-6f)

        // 2. Verify CLEAR & WARM_STUDIO preserve natural spectral balance (>0.985 magnitude correlation)
        // and introduce zero intermodulation flutter on steady vowels!
        val chain = BroadcastDspChain(sampleRate)
        val fft = FftRadix2(1024)
        for (clarity in listOf(VoiceClarityLevel.CLEAR, VoiceClarityLevel.WARM_STUDIO)) {
            val params = DspChainParams.forOptions(NoiseReductionLevel.OFF, clarity).copy(
                lufsNormalizeEnabled = false
            )
            val res = chain.processBufferWithParams(voice, sampleRate, params, wetDryMix = 1.0f)

            // Compare FFT magnitude spectrum in steady-state voiced region (0.3s)
            val offset = (sampleRate * 0.3).toInt()
            val reX = FloatArray(1024) { voice[offset + it] * fft.hannWindow[it] }
            val imX = FloatArray(1024)
            val reY = FloatArray(1024) { res.samples[offset + it] * fft.hannWindow[it] }
            val imY = FloatArray(1024)
            fft.forward(reX, imX)
            fft.forward(reY, imY)

            var dot = 0.0
            var eX = 0.0
            var eY = 0.0
            for (k in 1..512) {
                val mx = sqrt((reX[k] * reX[k] + imX[k] * imX[k]).toDouble())
                val my = sqrt((reY[k] * reY[k] + imY[k] * imY[k]).toDouble())
                dot += mx * my
                eX += mx * mx
                eY += my * my
            }
            val magCorr = dot / max(sqrt(eX * eY), 1e-12)
            assertTrue(
                "Clarity $clarity altered spectral voice balance! magCorr=$magCorr (expected >0.985)",
                magCorr > 0.985
            )

            // Check pitch-period envelope stability (zero 2*F0 flutter/vibrations over 0.3..0.7s)
            val periodSamples = sampleRate / 150 // 320 samples = 1 pitch cycle at 150 Hz
            val numPeriods = 40
            val periodRms = DoubleArray(numPeriods) { p ->
                val start = (sampleRate * 0.3).toInt() + p * periodSamples
                rms(res.samples, start, start + periodSamples)
            }
            val minPeriod = periodRms.minOrNull() ?: 0.0
            val maxPeriod = periodRms.maxOrNull() ?: 1.0
            val flutterDb = 20.0 * log10(max(maxPeriod, 1e-12) / max(minPeriod, 1e-12))
            assertTrue("Clarity $clarity caused vocal flutter! flutterDb=$flutterDb dB", flutterDb < 0.15)
        }
    }

    @Test
    fun voiceIsolationPreservesSoftWordsMinus16DbBelowPeakSpeech() {
        val rng = Random(1234)
        val n = sampleRate * 4
        // 1st word is loud (0.25 amp), 2nd word is soft (-16 dB = 0.04 amp), noise floor is 0.002 (-54 dBFS)
        val signal = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val noise = 0.002 * (rng.nextFloat() * 2.0 - 1.0)
            val speech = when {
                t in 0.4..1.2 -> 0.25 * sin(2.0 * PI * 220.0 * t)
                t in 2.0..2.8 -> 0.04 * sin(2.0 * PI * 260.0 * t) // -16 dB soft word!
                else -> 0.0
            }
            (speech + noise).toFloat()
        }
        val hopSamples = (sampleRate * 32) / 1000
        val numVadFrames = (n + hopSamples - 1) / hopSamples
        // Simulate Silero VAD detecting the loud word (0.9) but dropping to 0.02 on the soft word!
        val vadProbs = FloatArray(numVadFrames) { f ->
            val t = (f * hopSamples).toDouble() / sampleRate
            if (t in 0.4..1.2) 0.90f else 0.02f
        }

        val gate = VoiceIsolationGate()
        val out = signal.copyOf()
        gate.processInPlace(
            samples = out,
            sampleRateHz = sampleRate,
            floorDb = VoiceIsolationLevel.SILENT_BOOTH.floorDb,
            speechProbs = vadProbs,
            vadHopMs = 32f
        )

        // Soft word at 2.1..2.7s MUST be preserved at ~1.0x unity gain!
        val softIn = rms(signal, (sampleRate * 2.1).toInt(), (sampleRate * 2.7).toInt())
        val softOut = rms(out, (sampleRate * 2.1).toInt(), (sampleRate * 2.7).toInt())
        assertTrue(
            "Soft word (-16 dB below peak) was cut by VoiceIsolationGate! in=$softIn out=$softOut",
            softOut > softIn * 0.95
        )

        // Noise gap after hold+release (3.5..3.95s) must still be silenced by >= 45 dB!
        val gapDropDb = gate.measureGapAttenuationDb(
            signal, out, (sampleRate * 3.5).toInt(), (sampleRate * 3.95).toInt()
        )
        assertTrue("Noise gap was not silenced! drop=$gapDropDb dB", gapDropDb >= 45f)
    }

    @Test
    fun harmonicHighAirRestorationAddsZeroEnergyInPausesAndCleanAirOnVoicedSpeech() {
        val n = sampleRate * 2
        // Band-limited 16 kHz upsampled speech: pause 0..0.5s, voiced 4.5 kHz presence 0.5..1.5s, pause 1.5..2.0s
        val bandLimited = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            if (t in 0.5..1.5) {
                (0.22 * sin(2.0 * PI * 220.0 * t) + 0.14 * sin(2.0 * PI * 4_500.0 * t)).toFloat()
            } else {
                0.002f * sin(2.0 * PI * 4_500.0 * t).toFloat() // Tiny -54 dBFS residual pause floor
            }
        }
        val engine = SherpaDpdfNetEngine(modelManager = null, dspChain = BroadcastDspChain(sampleRate))

        // 1. VoiceClarityLevel.OFF -> strict no-op (0.0f added energy)
        val offCopy = bandLimited.copyOf()
        engine.synthesizeCleanHighAirInPlace(offCopy, sampleRate, VoiceClarityLevel.OFF)
        var maxOffDiff = 0f
        for (i in offCopy.indices) {
            maxOffDiff = max(maxOffDiff, abs(offCopy[i] - bandLimited[i]))
        }
        assertEquals("VoiceClarityLevel.OFF must be a strict no-op in synthesizeCleanHighAirInPlace", 0f, maxOffDiff, 1e-7f)

        // 2. VoiceClarityLevel.CLEAR -> zero energy in pauses, clean 2nd-harmonic air on voiced speech
        val working = bandLimited.copyOf()
        engine.synthesizeCleanHighAirInPlace(working, sampleRate, VoiceClarityLevel.CLEAR)

        // Pause regions (0..0.4s and 1.7..2.0s) must have ZERO added high-air energy!
        var maxPauseDiff = 0f
        for (i in 0 until (sampleRate * 0.4).toInt()) {
            maxPauseDiff = max(maxPauseDiff, abs(working[i] - bandLimited[i]))
        }
        assertTrue("Harmonic air exciter leaked energy during pause! diff=$maxPauseDiff", maxPauseDiff < 1e-6f)

        // Active voiced speech region (0.7..1.3s) should gain clean 9.0 kHz 2nd-harmonic air
        val sStart = (sampleRate * 0.7).toInt()
        val sEnd = (sampleRate * 1.3).toInt()
        val addedAir = FloatArray(sEnd - sStart) { idx ->
            working[sStart + idx] - bandLimited[sStart + idx]
        }
        val addedAirRms = rms(addedAir, 0, addedAir.size)
        assertTrue(
            "Expected synthesized >8.2 kHz harmonic air on voiced speech, got rms=$addedAirRms",
            addedAirRms > 0.002
        )

        // 3. Unvoiced sibilant burst (4.8–6.2 kHz without low-band voiced energy) must be vetoed!
        val unvoicedSibilant = FloatArray(sampleRate / 2) { i ->
            val t = i.toDouble() / sampleRate
            (0.20 * sin(2.0 * PI * 5_200.0 * t)).toFloat()
        }
        val sibOut = unvoicedSibilant.copyOf()
        engine.synthesizeCleanHighAirInPlace(sibOut, sampleRate, VoiceClarityLevel.CLEAR)
        var maxSibDiff = 0f
        for (i in unvoicedSibilant.indices) {
            maxSibDiff = max(maxSibDiff, abs(sibOut[i] - unvoicedSibilant[i]))
        }
        assertEquals("Unvoiced sibilant burst must be vetoed by low-voiced ratio guard", 0f, maxSibDiff, 1e-6f)

        // 4. Verify smooth gate envelope on voiced -> unvoiced transition (no step click + clean decay!)
        val transLen = sampleRate // 1.0 s
        val transition = FloatArray(transLen) { i ->
            val t = i.toDouble() / sampleRate
            // Smooth 5 ms fade out of voiced fundamental while 4.8 kHz high-band stays constant at 0.08
            val voicedFade = (1.0 - ((t - 0.495) / 0.005).coerceIn(0.0, 1.0))
            (0.22 * voicedFade * sin(2.0 * PI * 220.0 * t) +
                0.08 * sin(2.0 * PI * 4_800.0 * t)).toFloat()
        }
        val transOut = transition.copyOf()
        engine.synthesizeCleanHighAirInPlace(transOut, sampleRate, VoiceClarityLevel.CLEAR)
        var steadyMaxAirStep = 0f
        var prevSteadyAir = transOut[(sampleRate * 0.40).toInt() - 1] - transition[(sampleRate * 0.40).toInt() - 1]
        for (i in (sampleRate * 0.40).toInt() until (sampleRate * 0.48).toInt()) {
            val curAir = transOut[i] - transition[i]
            steadyMaxAirStep = max(steadyMaxAirStep, abs(curAir - prevSteadyAir))
            prevSteadyAir = curAir
        }
        val crossStart = (sampleRate * 0.490).toInt()
        val crossEnd = (sampleRate * 0.560).toInt()
        var maxAirDeltaStep = 0f
        var prevAir = transOut[crossStart - 1] - transition[crossStart - 1]
        for (i in crossStart until crossEnd) {
            val curAir = transOut[i] - transition[i]
            maxAirDeltaStep = max(maxAirDeltaStep, abs(curAir - prevAir))
            prevAir = curAir
        }
        assertTrue(
            "Expected smooth Harmonic Air transition without step clicks (<= ${steadyMaxAirStep * 1.15f}), got $maxAirDeltaStep",
            maxAirDeltaStep <= steadyMaxAirStep * 1.15f
        )
        // Confirm air smoothly decays once unvoiced dominates (0.75..0.95 s)
        val tailDiff = rms(
            FloatArray((sampleRate * 0.2).toInt()) { k ->
                val idx = (sampleRate * 0.75).toInt() + k
                transOut[idx] - transition[idx]
            },
            0,
            (sampleRate * 0.2).toInt()
        )
        assertTrue("Expected Harmonic Air to decay smoothly during unvoiced sibilant tail (<0.001), got $tailDiff", tailDiff < 0.001)
    }

    @Test
    fun onDeviceDereverbAttenuatesLateReverbTailWhilePreserving35msDirectSpeech() {
        val n = sampleRate * 2 // 2 seconds @ 48 kHz
        // Direct voiced syllable 0.20..0.70s (amplitude ~0.35), followed by a 0.70..1.10s late room reverb tail
        // starting at ~0.09 and decaying exponentially with T60 ~= 320 ms.
        val signal = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val carrier = sin(2.0 * PI * 320.0 * t) + 0.6 * sin(2.0 * PI * 880.0 * t)
            when {
                t in 0.20..0.70 -> (0.24 * carrier).toFloat()
                t in 0.70..1.10 -> {
                    val dt = t - 0.70
                    val decay = kotlin.math.exp(-6.9078 * dt / 0.320)
                    (0.065 * decay * carrier).toFloat()
                }
                else -> 0f
            }
        }

        val chain = BroadcastDspChain(sampleRate)
        val params = DspChainParams.forOptions(
            noiseReduction = NoiseReductionLevel.OFF,
            voiceClarity = VoiceClarityLevel.OFF,
            dereverb = true
        )
        val res = chain.processBufferWithParams(signal, sampleRate, params, wetDryMix = 1.0f)

        // (a) First 35 ms of direct speech (0.200..0.235 s) must be preserved at ~1.0f unity gain!
        val directStart = (sampleRate * 0.200).toInt()
        val direct35msEnd = (sampleRate * 0.235).toInt()
        val directInRms = rms(signal, directStart, direct35msEnd)
        val directOutRms = rms(res.samples, directStart, direct35msEnd)
        val directDiffDb = abs(20.0 * log10(directOutRms / max(directInRms, 1e-12)))
        assertTrue(
            "First 35 ms direct speech envelope must be preserved (diff=$directDiffDb dB)",
            directDiffDb < 0.25
        )

        // (b) Late reverberant tail (50–250 ms after speech offset: 0.75..0.95 s) must be attenuated by >= 4.5 dB!
        val tailStart = (sampleRate * 0.75).toInt()
        val tailEnd = (sampleRate * 0.95).toInt()
        val tailInRms = rms(signal, tailStart, tailEnd)
        val tailOutRms = rms(res.samples, tailStart, tailEnd)
        val tailAttenDb = 20.0 * log10(tailInRms / max(tailOutRms, 1e-12))
        assertTrue(
            "Expected >= 4.5 dB late reverberant tail attenuation (50-250 ms), got ${"%.2f".format(tailAttenDb)} dB",
            tailAttenDb >= 4.5
        )
    }

    @Test
    fun allModelsAndStagesStressTestFromFanToHeavyNoise() {
        val rng = Random(2030)
        val n = sampleRate * 3 // 3 seconds @ 48 kHz
        // Multi-harmonic speech with pauses (0..0.4s, 1.3..1.7s, 2.5..3.0s), loud word (0.4..1.3s), and soft word (1.7..2.5s)
        val cleanSpeech = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val carrier = 0.55 * sin(2.0 * PI * 190.0 * t) +
                0.30 * sin(2.0 * PI * 380.0 * t) +
                0.18 * sin(2.0 * PI * 760.0 * t) +
                0.10 * sin(2.0 * PI * 1_900.0 * t) +
                0.06 * sin(2.0 * PI * 4_500.0 * t)
            when {
                t in 0.40..1.30 -> (0.26 * carrier).toFloat()
                t in 1.70..2.50 -> (0.14 * carrier).toFloat() // Conversational 2nd phrase (-5.4 dB below peak)
                else -> 0f
            }
        }

        // Condition A: Normal Fan / AC Hum (+15 dB SNR)
        val clipAFan = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val fan = 0.015 * sin(2.0 * PI * 85.0 * t) +
                0.010 * sin(2.0 * PI * 120.0 * t) +
                0.014 * (rng.nextFloat() * 2.0 - 1.0)
            (cleanSpeech[i] + fan).toFloat()
        }

        // Condition B: Moderate Office / Street Ambience (+5 dB SNR)
        val clipBModerate = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val street = 0.032 * sin(2.0 * PI * 85.0 * t) +
                0.025 * sin(2.0 * PI * 1_150.0 * t) +
                0.038 * (rng.nextFloat() * 2.0 - 1.0)
            (cleanSpeech[i] + street).toFloat()
        }

        // Condition C: Heavy Background Noise (-2 dB SNR)
        val clipCHeavy = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val babble = 0.055 * sin(2.0 * PI * 85.0 * t) +
                0.048 * sin(2.0 * PI * 1_150.0 * t) +
                0.042 * sin(2.0 * PI * 2_850.0 * t) +
                0.065 * (rng.nextFloat() * 2.0 - 1.0)
            (cleanSpeech[i] + babble).toFloat()
        }

        // Condition D: Reverberant Boxy Bedroom + Fan (+8 dB SNR, T60 = 0.40 s)
        val clipDReverb = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val carrier = 0.55 * sin(2.0 * PI * 190.0 * t) + 0.35 * sin(2.0 * PI * 640.0 * t)
            val tail1 = if (t in 1.30..1.68) 0.075 * kotlin.math.exp(-6.9078 * (t - 1.30) / 0.40) * carrier else 0.0
            val tail2 = if (t in 2.50..2.92) 0.045 * kotlin.math.exp(-6.9078 * (t - 2.50) / 0.40) * carrier else 0.0
            val fan = 0.012 * (rng.nextFloat() * 2.0 - 1.0)
            (cleanSpeech[i] + tail1 + tail2 + fan).toFloat()
        }

        val chain = BroadcastDspChain(sampleRate)
        val sherpa = SherpaDpdfNetEngine(modelManager = null, dspChain = chain)
        val df3 = com.stillvoice.app.ai.DeepFilterNet3Engine(
            modelsDir = null,
            modelManager = null,
            dspChain = chain,
            sherpaEngine = sherpa
        )

        // 1. Stress test all model IDs & Stage 1/2/3 combinations across Clips A, B, C, D
        val modelIds = listOf(
            ModelManager.MODEL_DPDFNET2_48K,
            ModelManager.MODEL_DPDFNET2_16K,
            com.stillvoice.app.ai.DeepFilterNet3Engine.MODEL_ID,
            ModelManager.MODEL_DPDFNET_BASELINE_INT8,
            ModelManager.MODEL_GTCRN_SIMPLE,
            ModelManager.MODEL_DPDFNET8_48K,
            ModelManager.DENOISER_BUILTIN_DSP
        )

        for ((clipName, clip) in listOf(
            "ClipA_Fan_15dB" to clipAFan,
            "ClipB_Moderate_5dB" to clipBModerate,
            "ClipC_Heavy_Minus2dB" to clipCHeavy
        )) {
            for (modelId in modelIds) {
                val opts = EnhanceOptions(
                    noiseReduction = NoiseReductionLevel.STRONG,
                    isolation = VoiceIsolationLevel.QUIET,
                    voiceClarity = VoiceClarityLevel.CLEAR,
                    dereverb = false,
                    wetDryMix = 1.0f,
                    preferredModelId = modelId,
                    isolationBackend = "ten_vad"
                )
                val res = if (modelId == com.stillvoice.app.ai.DeepFilterNet3Engine.MODEL_ID) {
                    df3.enhanceBufferWithOptions(clip, sampleRate, opts)
                } else {
                    sherpa.enhanceBufferWithOptions(clip, sampleRate, opts)
                }
                assertEquals(n, res.samples.size)
                assertNotNull("Expected noiseReductionDb on $clipName ($modelId)", res.noiseReductionDb)
                assertTrue(
                    "Expected positive noise reduction (>8 dB) on $clipName ($modelId), got ${res.noiseReductionDb} dB",
                    res.noiseReductionDb!! > 8.0f
                )

                // Verify 0.0% voice erasure across both loud (0.5..1.2s) and soft (1.8..2.4s) speech frames
                val win = 2400 // 50 ms @ 48 kHz
                var speechFrames = 0
                var erasedFrames = 0
                for (f in 0 until (n / win)) {
                    val cleanRms = rms(cleanSpeech, f * win, (f + 1) * win)
                    if (cleanRms > 0.025) {
                        speechFrames++
                        val outRms = rms(res.samples, f * win, (f + 1) * win)
                        if (outRms < cleanRms * 0.35) erasedFrames++
                    }
                }
                assertTrue("Expected active speech frames in $clipName", speechFrames >= 24)
                assertEquals("0.0% voice erasure required on $clipName ($modelId)", 0, erasedFrames)
            }
        }

        // 2. Verify Strong > Clean noise suppression on Heavy Background Noise (-2 dB SNR)
        // both for Built-in DSP and for Post-AI Residual Noise Polish (skipDenoiserBecauseAiRan = true)
        val simulatedAiResidual = FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            // Simulated primary AI output on -2 dB heavy noise: clean speech + residual -32 dBFS inter-syllable noise
            val residualNoise = 0.018 * (rng.nextFloat() * 2.0 - 1.0) + 0.010 * sin(2.0 * PI * 340.0 * t)
            (cleanSpeech[i] + residualNoise).toFloat()
        }
        val cleanAiRes = chain.processBufferWithParams(
            input = simulatedAiResidual,
            sampleRateHz = sampleRate,
            params = DspChainParams.forOptions(NoiseReductionLevel.NATURAL, VoiceClarityLevel.OFF),
            wetDryMix = 1.0f,
            skipDenoiserBecauseAiRan = true,
            referenceDryInput = clipCHeavy
        )
        val strongAiRes = chain.processBufferWithParams(
            input = simulatedAiResidual,
            sampleRateHz = sampleRate,
            params = DspChainParams.forOptions(NoiseReductionLevel.STRONG, VoiceClarityLevel.OFF),
            wetDryMix = 1.0f,
            skipDenoiserBecauseAiRan = true,
            referenceDryInput = clipCHeavy
        )
        val cleanGapRms = rms(cleanAiRes.samples, 0, (sampleRate * 0.35).toInt())
        val strongGapRms = rms(strongAiRes.samples, 0, (sampleRate * 0.35).toInt())
        val polishExtraDropDb = 20.0 * log10(cleanGapRms / max(strongGapRms, 1e-12))
        assertTrue(
            "Expected Strong Post-AI Residual Polish to suppress heavy residual noise >= 4.5 dB more than Clean, got $polishExtraDropDb dB",
            polishExtraDropDb >= 4.5
        )
        // Verify Strong Post-AI Residual Polish keeps 0.0% voice erasure on active speech
        val spCleanRms = rms(cleanAiRes.samples, (sampleRate * 0.5).toInt(), (sampleRate * 1.2).toInt())
        val spStrongRms = rms(strongAiRes.samples, (sampleRate * 0.5).toInt(), (sampleRate * 1.2).toInt())
        val spPolishLossDb = abs(20.0 * log10(spStrongRms / max(spCleanRms, 1e-12)))
        assertTrue("Post-AI Residual Polish must preserve active speech (<0.6 dB diff), got $spPolishLossDb dB", spPolishLossDb < 0.6)

        // 3. Verify Dereverb ON > Dereverb OFF on Condition D (Reverberant Boxy Bedroom T60 = 0.40s)
        val noDereverbRes = chain.processBufferWithParams(
            input = clipDReverb,
            sampleRateHz = sampleRate,
            params = DspChainParams.forOptions(NoiseReductionLevel.NATURAL, VoiceClarityLevel.CLEAR, dereverb = false),
            wetDryMix = 1.0f
        )
        val withDereverbRes = chain.processBufferWithParams(
            input = clipDReverb,
            sampleRateHz = sampleRate,
            params = DspChainParams.forOptions(NoiseReductionLevel.NATURAL, VoiceClarityLevel.CLEAR, dereverb = true),
            wetDryMix = 1.0f
        )
        val revTailNoDerev = rms(noDereverbRes.samples, (sampleRate * 1.36).toInt(), (sampleRate * 1.62).toInt())
        val revTailWithDerev = rms(withDereverbRes.samples, (sampleRate * 1.36).toInt(), (sampleRate * 1.62).toInt())
        val derevGainDb = 20.0 * log10(revTailNoDerev / max(revTailWithDerev, 1e-12))
        assertTrue(
            "Expected Dereverb ON to attenuate reverberant bedroom tail by >= 3.5 dB over Dereverb OFF, got $derevGainDb dB",
            derevGainDb >= 3.5
        )
    }

    private fun loadPcm16Mono(file: java.io.File): FloatArray {
        val bytes = file.readBytes()
        val dataOffset = 44
        val count = (bytes.size - dataOffset).coerceAtLeast(0) / 2
        val out = FloatArray(count)
        var b = dataOffset
        for (i in 0 until count) {
            val lo = bytes[b].toInt() and 0xFF
            val hi = bytes[b + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort().toFloat() / 32_768f
            b += 2
        }
        return out
    }

    private fun rms(samples: FloatArray, start: Int, end: Int): Double {
        var sumSq = 0.0
        val count = (end - start).coerceAtLeast(1)
        for (i in start until end) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / count.toDouble())
    }
}
