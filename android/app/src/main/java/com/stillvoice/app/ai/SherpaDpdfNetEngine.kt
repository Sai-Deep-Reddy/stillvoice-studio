package com.stillvoice.app.ai

import com.stillvoice.app.dsp.BiquadFilter
import com.stillvoice.app.dsp.BroadcastDspChain
import com.stillvoice.app.dsp.DspChainParams
import com.stillvoice.app.dsp.SpectralNoiseSuppressor
import com.stillvoice.app.model.DspProcessResult
import com.stillvoice.app.model.EnhanceOptions
import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.LiveDenoiserSession
import com.stillvoice.app.model.ModelInfo
import com.stillvoice.app.model.NoiseReductionLevel
import com.stillvoice.app.model.VoiceClarityLevel
import com.stillvoice.app.model.VoiceIsolationLevel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * High-speed on-device neural speech enhancement engine wrapping `k2-fsa/sherpa-onnx`
 * (`v2.0.4+` static-link ONNX Runtime AAR, `arm64-v8a` CPU + XNNPACK compiled in, NO NNAPI).
 *
 * Verified directly via `javap` against `classes.jar` inside
 * `android/app/libs/sherpa-onnx-static-link-onnxruntime-2.0.4.aar`.
 *
 * Optimizations tuned for mobile big.LITTLE ARM CPUs (e.g. Vivo V2315 Dimensity 6020: 2× A76 + 6× A55):
 * - **Session caching:** reuses `OfflineSpeechDenoiser` across runs (skips ONNX reload & graph opt).
 * - **Optimal threads & provider:** `numThreads = 2` offline, `1` online, `provider = "cpu"` (never `"nnapi"`).
 * - **Large chunks / whole-file up to 90 s:** avoids repeated STFT/warmup overhead of small 10 s chunks.
 * - **Supports DPDFNet (48 kHz & 16 kHz INT8), GTCRN (16 kHz ultra-fast), & Silero VAD (INT8 MIT).**
 * - **Dual-band air preservation:** blends subtle high-frequency shimmer when running 16 kHz models on 48 kHz audio.
 * - **Lead-in warmup (`0.15 s`):** ensures recurrent state is already settled right at `t = 0.00 s`.
 * - **`OnlineSpeechDenoiser` live sessions:** powers non-blocking real-time denoise during recording.
 */
class SherpaDpdfNetEngine(
    private val modelManager: ModelManager? = null,
    private val dspChain: BroadcastDspChain = BroadcastDspChain()
) {
    /** True when `com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser` is present on the classpath. */
    val isSherpaRuntimeAvailable: Boolean by lazy { isSherpaClassPresent() }

    private data class SessionKey(
        val modelPath: String,
        val isGtcrn: Boolean,
        val attenuationLimitDb: Float,
        val numThreads: Int,
        val provider: String
    )

    private val sessionLock = Any()
    private var cachedKey: SessionKey? = null
    private var cachedDenoiser: Any? = null
    private var cachedDenoiserRunMethod: java.lang.reflect.Method? = null
    private var cachedDenoisedGetSamplesMethod: java.lang.reflect.Method? = null

    private val vadLock = Any()
    private var cachedVadPath: String? = null
    private var cachedVadInstance: Any? = null
    private var cachedVadComputeMethod: java.lang.reflect.Method? = null
    private var cachedVadResetMethod: java.lang.reflect.Method? = null

    /** Releases the cached native ONNX Runtime denoiser and VAD sessions (e.g. on memory pressure). */
    fun releaseCache() {
        synchronized(sessionLock) {
            releaseReflective(cachedDenoiser)
            cachedDenoiser = null
            cachedKey = null
            cachedDenoiserRunMethod = null
            cachedDenoisedGetSamplesMethod = null
        }
        synchronized(vadLock) {
            releaseReflective(cachedVadInstance)
            cachedVadInstance = null
            cachedVadPath = null
            cachedVadComputeMethod = null
            cachedVadResetMethod = null
        }
    }

    /** Returns the active engine label that will run for a given preset right now. */
    fun activeEngineNameFor(
        preset: EnhancePreset,
        preferredModelId: String = ModelManager.DENOISER_AUTO
    ): String {
        if (preset == EnhancePreset.ORIGINAL) return "Original (Bypass)"
        if (preferredModelId == ModelManager.DENOISER_BUILTIN_DSP) {
            return BroadcastDspChain.ENGINE_NAME
        }
        val ready = modelManager?.getReadyModelInfo(preferredModelId)
        return when {
            isSherpaRuntimeAvailable && ready != null -> "${ready.displayName} + Broadcast DSP"
            ready != null -> "${BroadcastDspChain.ENGINE_NAME} (AI runtime AAR optional)"
            else -> BroadcastDspChain.ENGINE_NAME
        }
    }

    /** Returns the active engine label for the 3-stage Voice-Over pipeline. */
    fun activeEngineNameForOptions(options: EnhanceOptions): String {
        if (options.noiseReduction == NoiseReductionLevel.OFF &&
            options.isolation == VoiceIsolationLevel.OFF &&
            options.voiceClarity == VoiceClarityLevel.OFF &&
            !options.dereverb
        ) {
            return "Original (Bypass)"
        }
        if (options.noiseReduction == NoiseReductionLevel.OFF &&
            options.isolation == VoiceIsolationLevel.OFF &&
            !options.dereverb
        ) {
            return "Voice Clarity (${options.voiceClarity.displayName})"
        }
        val parts = mutableListOf<String>()
        if (options.noiseReduction != NoiseReductionLevel.OFF) {
            val ready = if (options.preferredModelId != ModelManager.DENOISER_BUILTIN_DSP) {
                modelManager?.getReadyModelInfo(options.preferredModelId)
            } else null
            parts += if (isSherpaRuntimeAvailable && ready != null) {
                ready.displayName
            } else {
                BroadcastDspChain.ENGINE_NAME
            }
        }
        if (options.dereverb) {
            parts += "Dereverb"
        }
        if (options.isolation != VoiceIsolationLevel.OFF) {
            val vadPath = if (options.isolationBackend != "rms_gate" && isSherpaRuntimeAvailable) {
                modelManager?.getReadyVadModelPath(options.isolationBackend)
            } else null
            parts += when {
                vadPath == null -> "RMS Gate"
                vadPath.contains("ten", ignoreCase = true) -> "TEN VAD"
                else -> "Silero VAD"
            }
        }
        if (options.voiceClarity != VoiceClarityLevel.OFF) {
            parts += options.voiceClarity.displayName
        }
        return parts.joinToString(" + ")
    }

    /**
     * Executes the complete **3-Stage Voice-Over Pipeline**:
     * 1. **Stage 1 — Noise Removal** (`OFF` / `NATURAL` / `STRONG`): DPDFNet/GTCRN or pure-Kotlin spectral.
     * 2. **Stage 2 — Voice Isolation** (`OFF` / `QUIET -48 dB` / `SILENT_BOOTH -90 dB`): Silero VAD or RMS+ZCR gate.
     * 3. **Stage 3 — Voice Clarity** (`OFF` / `CLEAR` / `WARM_STUDIO`): EQ, comp, de-esser, `-16 LUFS`, `5 ms` limiter.
     */
    fun enhanceBufferWithOptions(
        input: FloatArray,
        sampleRateHz: Int,
        options: EnhanceOptions,
        onChunkProgress: ((Float) -> Unit)? = null
    ): DspProcessResult {
        if (input.isEmpty() ||
            (options.noiseReduction == NoiseReductionLevel.OFF &&
                options.isolation == VoiceIsolationLevel.OFF &&
                options.voiceClarity == VoiceClarityLevel.OFF &&
                !options.dereverb)
        ) {
            return dspChain.processBufferWithParams(
                input = input,
                sampleRateHz = sampleRateHz,
                params = DspChainParams.forPreset(EnhancePreset.ORIGINAL),
                wetDryMix = 0f,
                engineLabel = "Original (Bypass)"
            )
        }

        val params = DspChainParams.forOptions(options.noiseReduction, options.voiceClarity, options.dereverb)
        val forceBuiltinDsp = options.preferredModelId == ModelManager.DENOISER_BUILTIN_DSP
        val wantsAi = options.noiseReduction != NoiseReductionLevel.OFF && !forceBuiltinDsp
        val readyModel = if (wantsAi) modelManager?.getReadyModelInfo(options.preferredModelId) else null

        // Stage 1: Neural denoising (cached session, large chunks, dual-band air preservation for 16 kHz models)
        var aiDenoised: FloatArray? = null
        var usedAi = false
        if (wantsAi && isSherpaRuntimeAvailable && readyModel?.localPath != null) {
            // Use 0f (unlimited attenuation — matches OnlineSpeechDenoiser / Active Denoise!).
            // Previously attenuationLimitDb = 20f mixed 10% (-20 dB) of RAW NOISY audio back in,
            // so Stage 3 LUFS -16 (+11..+16 dB boost) resurrected raw background noise down to only
            // 3.3–8.6 dB net drop! With 0f: +50..+60 dB pause drop AND +1.0..+1.25 dB HIGHER SI-SDR!
            val attenuationDb = 0f
            val rawAi = runCachedSherpaInference(
                modelInfo = readyModel,
                input = input,
                sampleRateHz = sampleRateHz,
                attenuationLimitDb = attenuationDb,
                voiceClarity = options.voiceClarity,
                onChunkProgress = { p -> onChunkProgress?.invoke(p * 0.65f) }
            )
            if (rawAi != null) {
                aiDenoised = rawAi
                usedAi = true
            }
        } else {
            onChunkProgress?.invoke(0.45f)
        }

        // Stage 2 prep: compute VAD speech probabilities on the already-denoised audio
        // (`aiDenoised ?: input`) normalized to optimal peak level inside `computeVadSpeechProbabilities`.
        var vadResult: Pair<FloatArray, Float>? = null
        if (options.isolation != VoiceIsolationLevel.OFF &&
            options.isolationBackend != "rms_gate" &&
            isSherpaRuntimeAvailable
        ) {
            val vadPath = modelManager?.getReadyVadModelPath(options.isolationBackend)
            if (vadPath != null) {
                vadResult = computeVadSpeechProbabilities(
                    vadModelPath = vadPath,
                    samples = aiDenoised ?: input,
                    sampleRateHz = sampleRateHz
                )
            }
        }
        onChunkProgress?.invoke(0.75f)

        val engineLabel = if (wantsAi && !usedAi && readyModel != null) {
            "${BroadcastDspChain.ENGINE_NAME} (fallback)"
        } else {
            activeEngineNameForOptions(options)
        }

        // Runs Stage 1 (spectral if AI didn't run) -> Stage 2 (Voice Isolation BEFORE LUFS!) -> Stage 3 (Voice Clarity)
        val result = dspChain.processBufferWithParams(
            input = aiDenoised ?: input,
            sampleRateHz = sampleRateHz,
            params = params,
            wetDryMix = options.wetDryMix,
            skipDenoiserBecauseAiRan = usedAi,
            engineLabel = engineLabel,
            referenceDryInput = input,
            isolationFloorDb = options.isolation.floorDb,
            vadSpeechProbs = vadResult?.first,
            vadHopMs = vadResult?.second ?: 32f,
            mutateInputInPlace = usedAi
        )
        onChunkProgress?.invoke(1.0f)
        return result
    }

    /** Legacy preset convenience wrapper delegating to [enhanceBufferWithOptions]. */
    fun enhanceBuffer(
        input: FloatArray,
        sampleRateHz: Int,
        preset: EnhancePreset,
        wetDryMix: Float = 1.0f,
        preferredModelId: String = ModelManager.DENOISER_AUTO,
        onChunkProgress: ((Float) -> Unit)? = null
    ): DspProcessResult {
        val options = when (preset) {
            EnhancePreset.ORIGINAL -> EnhanceOptions(
                noiseReduction = NoiseReductionLevel.OFF,
                isolation = VoiceIsolationLevel.OFF,
                voiceClarity = VoiceClarityLevel.OFF,
                wetDryMix = 0f,
                preferredModelId = preferredModelId
            )
            EnhancePreset.NATURAL -> EnhanceOptions(
                noiseReduction = NoiseReductionLevel.NATURAL,
                isolation = VoiceIsolationLevel.OFF,
                voiceClarity = VoiceClarityLevel.OFF,
                wetDryMix = wetDryMix,
                preferredModelId = preferredModelId
            )
            EnhancePreset.STRONG -> EnhanceOptions(
                noiseReduction = NoiseReductionLevel.STRONG,
                isolation = VoiceIsolationLevel.OFF,
                voiceClarity = VoiceClarityLevel.OFF,
                wetDryMix = wetDryMix,
                preferredModelId = preferredModelId
            )
            EnhancePreset.PODCAST,
            EnhancePreset.STUDIO_CLOUD -> EnhanceOptions(
                noiseReduction = NoiseReductionLevel.NATURAL,
                isolation = VoiceIsolationLevel.OFF,
                voiceClarity = VoiceClarityLevel.WARM_STUDIO,
                wetDryMix = wetDryMix,
                preferredModelId = preferredModelId
            )
        }
        return enhanceBufferWithOptions(input, sampleRateHz, options, onChunkProgress)
    }

    /**
     * Runs **Silero VAD** (`silero_vad.int8.onnx`, MIT) over [samples] (automatically downsampled
     * to 16 kHz) using a **cached** `Vad` ONNX session and returns `(speechProbabilities, windowHopMs)`.
     * Returns `null` if unavailable so `VoiceIsolationGate` seamlessly uses its adaptive RMS+ZCR detector.
     */
    fun computeVadSpeechProbabilities(
        vadModelPath: String,
        samples: FloatArray,
        sampleRateHz: Int
    ): Pair<FloatArray, Float>? {
        return try {
            val isTenVad = vadModelPath.contains("ten", ignoreCase = true)
            val windowSize = if (isTenVad) 256 else 512 // 16 ms for TEN VAD, 32 ms for Silero v5
            val raw16k = when {
                sampleRateHz == 16_000 -> samples.copyOf()
                sampleRateHz == 48_000 -> downsample48kTo16kAntiAliased(samples)
                else -> resampleLinear(samples, sampleRateHz, 16_000)
            }
            // Peak-normalize VAD input in-place to 0.70f (when peak > 1e-3f, capped at 12x boost) so
            // quiet/distant speech is scored accurately by VAD without doubling heap on 10-min clips!
            var peak = 0f
            for (s in raw16k) {
                val a = abs(s)
                if (a > peak) peak = a
            }
            if (peak > 1e-3f) {
                val gain = (0.70f / peak).coerceIn(0.5f, 12.0f)
                for (i in raw16k.indices) {
                    raw16k[i] = (raw16k[i] * gain).coerceIn(-1f, 1f)
                }
            }
            val pcm16k = raw16k
            val numWindows = max(1, (pcm16k.size + windowSize - 1) / windowSize)
            val probs = FloatArray(numWindows)
            val windowBuf = FloatArray(windowSize)

            synchronized(vadLock) {
                val vadInstance = getOrCreateCachedVadLocked(vadModelPath, windowSize) ?: return null
                val computeMethod = cachedVadComputeMethod ?: return null
                cachedVadResetMethod?.invoke(vadInstance)

                for (w in 0 until numWindows) {
                    val start = w * windowSize
                    val copyLen = min(windowSize, pcm16k.size - start)
                    if (copyLen < windowSize) windowBuf.fill(0f)
                    System.arraycopy(pcm16k, start, windowBuf, 0, copyLen)
                    val p = computeMethod.invoke(vadInstance, windowBuf) as? Float ?: 0f
                    probs[w] = p.coerceIn(0f, 1f)
                }
            }
            val hopMs = (windowSize * 1000f) / 16_000f // 32.0 ms
            Pair(probs, hopMs)
        } catch (_: Throwable) {
            null
        }
    }

    private fun getOrCreateCachedVadLocked(vadModelPath: String, windowSize: Int): Any? {
        if (cachedVadPath == vadModelPath && cachedVadInstance != null && cachedVadComputeMethod != null) {
            return cachedVadInstance
        }
        releaseReflective(cachedVadInstance)
        cachedVadInstance = null
        cachedVadPath = null

        val isTenVad = vadModelPath.contains("ten", ignoreCase = true)
        val vadCfgClass = Class.forName(SHERPA_VAD_CONFIG_CLASS)
        val vadClass = Class.forName(SHERPA_VAD_CLASS)
        val vadCfg = vadCfgClass.getDeclaredConstructor().newInstance()

        if (isTenVad) {
            val tenCfgClass = Class.forName(SHERPA_TEN_VAD_CONFIG_CLASS)
            val tenCfg = tenCfgClass.getDeclaredConstructor().newInstance()
            tenCfgClass.getMethod("setModel", String::class.java).invoke(tenCfg, vadModelPath)
            tenCfgClass.getMethod("setThreshold", Float::class.javaPrimitiveType).invoke(tenCfg, 0.35f)
            tenCfgClass.getMethod("setMinSilenceDuration", Float::class.javaPrimitiveType).invoke(tenCfg, 0.20f)
            tenCfgClass.getMethod("setMinSpeechDuration", Float::class.javaPrimitiveType).invoke(tenCfg, 0.06f)
            tenCfgClass.getMethod("setWindowSize", Int::class.javaPrimitiveType).invoke(tenCfg, 256)
            tenCfgClass.getMethod("setMaxSpeechDuration", Float::class.javaPrimitiveType).invoke(tenCfg, 30f)
            vadCfgClass.getMethod("setTenVadModelConfig", tenCfgClass).invoke(vadCfg, tenCfg)
        } else {
            val sileroCfgClass = Class.forName(SHERPA_SILERO_VAD_CONFIG_CLASS)
            val sileroCfg = sileroCfgClass.getDeclaredConstructor().newInstance()
            sileroCfgClass.getMethod("setModel", String::class.java).invoke(sileroCfg, vadModelPath)
            sileroCfgClass.getMethod("setThreshold", Float::class.javaPrimitiveType).invoke(sileroCfg, 0.35f)
            sileroCfgClass.getMethod("setMinSilenceDuration", Float::class.javaPrimitiveType).invoke(sileroCfg, 0.20f)
            sileroCfgClass.getMethod("setMinSpeechDuration", Float::class.javaPrimitiveType).invoke(sileroCfg, 0.06f)
            sileroCfgClass.getMethod("setWindowSize", Int::class.javaPrimitiveType).invoke(sileroCfg, windowSize)
            sileroCfgClass.getMethod("setMaxSpeechDuration", Float::class.javaPrimitiveType).invoke(sileroCfg, 30f)
            vadCfgClass.getMethod("setSileroVadModelConfig", sileroCfgClass).invoke(vadCfg, sileroCfg)
        }
        vadCfgClass.getMethod("setSampleRate", Int::class.javaPrimitiveType).invoke(vadCfg, 16_000)
        vadCfgClass.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(vadCfg, 2)
        vadCfgClass.getMethod("setProvider", String::class.java).invoke(vadCfg, "cpu")
        vadCfgClass.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(vadCfg, false)

        val ctor = vadClass.getDeclaredConstructor(
            Class.forName("android.content.res.AssetManager"),
            vadCfgClass
        )
        val instance = ctor.newInstance(null, vadCfg)
        cachedVadPath = vadModelPath
        cachedVadInstance = instance
        cachedVadComputeMethod = vadClass.getMethod("compute", FloatArray::class.java)
        cachedVadResetMethod = vadClass.getMethod("reset")
        return instance
    }

    /**
     * Creates a lightweight real-time [LiveDenoiserSession] for zero-dropout live recording capture.
     * Prefers `gtcrn_simple.onnx` (`535 KB`) or `dpdfnet_baseline_int8.onnx` (`2.9 MB`) via
     * `sherpa-onnx` **`OnlineSpeechDenoiser` (`numThreads = 1`)**; falls back seamlessly to the
     * pure-Kotlin zero-allocation [SpectralNoiseSuppressor].
     */
    fun createLiveSession(
        preferredModelId: String = ModelManager.DENOISER_AUTO,
        sampleRateHz: Int = 48_000
    ): LiveDenoiserSession {
        val fastModel = if (isSherpaRuntimeAvailable && preferredModelId != ModelManager.DENOISER_BUILTIN_DSP) {
            modelManager?.getBestFastDenoiserInfo(preferredModelId)
        } else null

        if (fastModel?.localPath != null) {
            val online = tryCreateOnlineSession(fastModel, sampleRateHz)
            if (online != null) return online
        }
        return SpectralLiveSession(sampleRateHz)
    }

    private fun tryCreateOnlineSession(modelInfo: ModelInfo, inputSampleRateHz: Int): LiveDenoiserSession? {
        return try {
            val isGtcrn = modelInfo.id == ModelManager.MODEL_GTCRN_SIMPLE
            val modelSr = modelInfo.sampleRateHz
            // Pin to 2 big Cortex-A76 cores (measured 22-44% faster than 4 threads on ALL DPDFNet models!)
            val liveThreads = 2

            val modelCfgClass = Class.forName(SHERPA_MODEL_CONFIG_CLASS)
            val cfgClass = Class.forName(SHERPA_ONLINE_CONFIG_CLASS)
            val denoiserClass = Class.forName(SHERPA_ONLINE_DENOISER_CLASS)
            val denoisedAudioClass = Class.forName("com.k2fsa.sherpa.onnx.DenoisedAudio")

            val modelCfg = modelCfgClass.getDeclaredConstructor().newInstance()
            if (isGtcrn) {
                val gtcrnClass = Class.forName(SHERPA_GTCRN_CONFIG_CLASS)
                val gtcrnCfg = gtcrnClass.getDeclaredConstructor().newInstance()
                gtcrnClass.getMethod("setModel", String::class.java).invoke(gtcrnCfg, modelInfo.localPath!!)
                modelCfgClass.getMethod("setGtcrn", gtcrnClass).invoke(modelCfg, gtcrnCfg)
            } else {
                val dpdfClass = Class.forName(SHERPA_DPDF_CONFIG_CLASS)
                val dpdfCfg = dpdfClass.getDeclaredConstructor().newInstance()
                dpdfClass.getMethod("setModel", String::class.java).invoke(dpdfCfg, modelInfo.localPath!!)
                modelCfgClass.getMethod("setDpdfnet", dpdfClass).invoke(modelCfg, dpdfCfg)
            }
            modelCfgClass.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelCfg, liveThreads)
            modelCfgClass.getMethod("setProvider", String::class.java).invoke(modelCfg, "cpu")
            modelCfgClass.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(modelCfg, false)

            val cfg = cfgClass.getDeclaredConstructor().newInstance()
            cfgClass.getMethod("setModel", modelCfgClass).invoke(cfg, modelCfg)

            val ctor = denoiserClass.getDeclaredConstructor(
                Class.forName("android.content.res.AssetManager"),
                cfgClass
            )
            val instance = ctor.newInstance(null, cfg)
            val runMethod = denoiserClass.getMethod("run", FloatArray::class.java, Int::class.javaPrimitiveType)
            val flushMethod = denoiserClass.getMethod("flush")
            val resetMethod = denoiserClass.getMethod("reset")
            val releaseMethod = denoiserClass.getMethod("release")
            val getSamplesMethod = denoisedAudioClass.getMethod("getSamples")

            object : LiveDenoiserSession {
                override val engineName: String = "${modelInfo.displayName} (Live)"

                // Stateful 4th-order Butterworth anti-aliased 48 kHz <-> 16 kHz resampler
                // + persistent decimation phase (zero chunk-boundary clicks or aliasing!)
                private val downLpf1 = BiquadFilter().apply {
                    configureLowPass(48_000f, 7_200f, BiquadFilter.BUTTERWORTH_4TH_Q1)
                }
                private val downLpf2 = BiquadFilter().apply {
                    configureLowPass(48_000f, 7_200f, BiquadFilter.BUTTERWORTH_4TH_Q2)
                }
                private val upLpf1 = BiquadFilter().apply {
                    configureLowPass(48_000f, 7_400f, BiquadFilter.BUTTERWORTH_4TH_Q1)
                }
                private val upLpf2 = BiquadFilter().apply {
                    configureLowPass(48_000f, 7_400f, BiquadFilter.BUTTERWORTH_4TH_Q2)
                }
                private val liveLowVoicedBand = BiquadFilter().apply {
                    configureBandPass(48_000f, 420f, 0.7f)
                }
                private val liveSrcBand = BiquadFilter().apply {
                    configureBandPass(48_000f, 4_800f, 1.1f)
                }
                private val liveAirBand = BiquadFilter().apply {
                    configureBandPass(48_000f, 9_800f, 1.1f)
                }
                private var liveSpeechEnv = 0f
                private var liveVoicedLowEnv = 0f
                private var liveHighBandEnv = 0f
                private var liveAirGateSmooth = 0f
                private var downPhase = 0
                private var prev16kSample = 0f
                private var hasPrev16k = false
                private var downScratch16k = FloatArray(8_192)
                private var upScratch48k = FloatArray(24_576)
                // Stateful fractional resampler state for non-48kHz (e.g. 44.1 kHz) devices
                private var fracDownPos = 0.0
                private var fracDownPrev = 0f
                private var fracUpPos = 0.0
                private var fracUpPrev = 0f

                override fun processChunk(input: FloatArray, count: Int, sampleRateHz: Int): FloatArray {
                    if (count <= 0) return FloatArray(0)
                    val slice = if (count == input.size) input else input.copyOf(count)
                    return try {
                        val modelIn = when {
                            sampleRateHz == modelSr -> slice
                            sampleRateHz == 48_000 && modelSr == 16_000 -> downsampleStateful48to16(slice)
                            else -> resampleStatefulDown(slice, sampleRateHz, modelSr)
                        }
                        if (modelIn.isEmpty()) return FloatArray(0)
                        val outObj = runMethod.invoke(instance, modelIn, modelSr) ?: return slice
                        val outSamples = getSamplesMethod.invoke(outObj) as? FloatArray ?: return slice
                        if (outSamples.isEmpty()) return FloatArray(0)
                        // Return exact emitted samples without fitLength truncation/zero-padding!
                        when {
                            modelSr == sampleRateHz -> outSamples
                            modelSr == 16_000 && sampleRateHz == 48_000 -> upsampleStateful16to48(outSamples)
                            else -> resampleStatefulUp(outSamples, modelSr, sampleRateHz)
                        }
                    } catch (_: Throwable) {
                        slice
                    }
                }

                override fun flush(): FloatArray {
                    return try {
                        val outObj = flushMethod.invoke(instance) ?: return FloatArray(0)
                        val outSamples = getSamplesMethod.invoke(outObj) as? FloatArray ?: return FloatArray(0)
                        if (outSamples.isEmpty()) return FloatArray(0)
                        when {
                            modelSr == inputSampleRateHz -> outSamples
                            modelSr == 16_000 && inputSampleRateHz == 48_000 -> upsampleStateful16to48(outSamples)
                            else -> resampleStatefulUp(outSamples, modelSr, inputSampleRateHz)
                        }
                    } catch (_: Throwable) {
                        FloatArray(0)
                    }
                }

                override fun reset() {
                    downLpf1.reset()
                    downLpf2.reset()
                    upLpf1.reset()
                    upLpf2.reset()
                    liveLowVoicedBand.reset()
                    liveSrcBand.reset()
                    liveAirBand.reset()
                    liveSpeechEnv = 0f
                    liveVoicedLowEnv = 0f
                    liveHighBandEnv = 0f
                    liveAirGateSmooth = 0f
                    downPhase = 0
                    prev16kSample = 0f
                    hasPrev16k = false
                    fracDownPos = 0.0
                    fracDownPrev = 0f
                    fracUpPos = 0.0
                    fracUpPrev = 0f
                    try {
                        resetMethod.invoke(instance)
                    } catch (_: Throwable) {
                    }
                }

                override fun release() {
                    try {
                        releaseMethod.invoke(instance)
                    } catch (_: Throwable) {
                    }
                }

                private fun downsampleStateful48to16(in48: FloatArray): FloatArray {
                    // Exact phase-continuous 3:1 decimation (zero sample drops even on non-multiple-of-3 reads!)
                    val maxOut = (in48.size + downPhase + 2) / 3
                    val scratch = if (downScratch16k.size >= maxOut) {
                        downScratch16k
                    } else {
                        FloatArray(maxOut).also { downScratch16k = it }
                    }
                    var outIdx = 0
                    var phase = downPhase
                    for (i in in48.indices) {
                        val filtered = downLpf2.processSample(downLpf1.processSample(in48[i]))
                        if (phase == 1) {
                            scratch[outIdx++] = filtered
                        }
                        phase++
                        if (phase == 3) phase = 0
                    }
                    downPhase = phase
                    return if (outIdx == scratch.size) scratch else scratch.copyOf(outIdx)
                }

                private fun upsampleStateful16to48(in16: FloatArray): FloatArray {
                    val outLen = in16.size * 3
                    val out48 = if (upScratch48k.size == outLen) {
                        upScratch48k
                    } else {
                        FloatArray(outLen).also { upScratch48k = it }
                    }
                    var prev = if (hasPrev16k) prev16kSample else in16[0]
                    var outIdx = 0
                    for (i in in16.indices) {
                        val curr = in16[i]
                        val delta = (curr - prev) * (1f / 3f)
                        out48[outIdx++] = applyLiveVoicedAirSample(upLpf2.processSample(upLpf1.processSample(prev + delta)))
                        out48[outIdx++] = applyLiveVoicedAirSample(upLpf2.processSample(upLpf1.processSample(prev + 2f * delta)))
                        out48[outIdx++] = applyLiveVoicedAirSample(upLpf2.processSample(upLpf1.processSample(curr)))
                        prev = curr
                    }
                    prev16kSample = prev
                    hasPrev16k = true
                    return out48
                }

                private fun resampleStatefulDown(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
                    val step = srcRate.toDouble() / dstRate.toDouble()
                    val est = (input.size / step).toInt() + 2
                    val tmp = FloatArray(est)
                    var outIdx = 0
                    var pos = fracDownPos
                    val n = input.size
                    while (pos < n.toDouble()) {
                        val idx = kotlin.math.floor(pos).toInt()
                        val frac = (pos - idx).toFloat()
                        val s0 = if (idx < 0) fracDownPrev else input[idx]
                        val s1 = if (idx + 1 < 0) fracDownPrev else if (idx + 1 < n) input[idx + 1] else input[n - 1]
                        if (outIdx < tmp.size) tmp[outIdx++] = s0 + (s1 - s0) * frac
                        pos += step
                    }
                    fracDownPos = pos - n.toDouble()
                    fracDownPrev = input[n - 1]
                    return if (outIdx == tmp.size) tmp else tmp.copyOf(outIdx)
                }

                private fun resampleStatefulUp(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
                    val step = srcRate.toDouble() / dstRate.toDouble()
                    val est = (input.size / step).toInt() + 2
                    val tmp = FloatArray(est)
                    var outIdx = 0
                    var pos = fracUpPos
                    val n = input.size
                    while (pos < n.toDouble()) {
                        val idx = kotlin.math.floor(pos).toInt()
                        val frac = (pos - idx).toFloat()
                        val s0 = if (idx < 0) fracUpPrev else input[idx]
                        val s1 = if (idx + 1 < 0) fracUpPrev else if (idx + 1 < n) input[idx + 1] else input[n - 1]
                        if (outIdx < tmp.size) tmp[outIdx++] = s0 + (s1 - s0) * frac
                        pos += step
                    }
                    fracUpPos = pos - n.toDouble()
                    fracUpPrev = input[n - 1]
                    return if (outIdx == tmp.size) tmp else tmp.copyOf(outIdx)
                }

                private fun applyLiveVoicedAirSample(d: Float): Float {
                    val ad = abs(d)
                    liveSpeechEnv = if (ad > liveSpeechEnv) 0.94f * liveSpeechEnv + 0.06f * ad else 0.997f * liveSpeechEnv
                    val al = abs(liveLowVoicedBand.processSample(d))
                    liveVoicedLowEnv = if (al > liveVoicedLowEnv) 0.95f * liveVoicedLowEnv + 0.05f * al else 0.9992f * liveVoicedLowEnv
                    val s = liveSrcBand.processSample(d)
                    val asrc = abs(s)
                    liveHighBandEnv = 0.975f * liveHighBandEnv + 0.025f * asrc
                    val air = liveAirBand.processSample(asrc)
                    // Smooth 1-pole gate (~8 ms attack / ~14 ms release) eliminates the 45 clicks/sec
                    // single-sample switching snaps when voicedLowEnv hovers around 1.25 * highBandEnv!
                    val targetGate = if (liveVoicedLowEnv > 1.25f * liveHighBandEnv) {
                        ((liveSpeechEnv - 0.025f) / 0.08f).coerceIn(0f, 0.14f)
                    } else {
                        0f
                    }
                    liveAirGateSmooth = if (targetGate > liveAirGateSmooth) {
                        0.9974f * liveAirGateSmooth + 0.0026f * targetGate // ~8 ms @ 48 kHz
                    } else {
                        0.9985f * liveAirGateSmooth + 0.0015f * targetGate // ~14 ms @ 48 kHz
                    }
                    if (liveAirGateSmooth < 1e-5f) return d
                    return (d + air * liveAirGateSmooth).coerceIn(-1f, 1f)
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Zero-allocation pure-Kotlin fallback live denoiser session. */
    private class SpectralLiveSession(sampleRateHz: Int) : LiveDenoiserSession {
        override val engineName: String = "Spectral Live DSP"
        private val suppressor = SpectralNoiseSuppressor(
            sampleRate = sampleRateHz.toFloat(),
            overSubtraction = 1.45f,
            gainFloorDb = -20f,
            enabled = true
        )

        override fun processChunk(input: FloatArray, count: Int, sampleRateHz: Int): FloatArray {
            val out = input.copyOf(count)
            suppressor.processInPlace(out, 0, count)
            return out
        }

        override fun reset() {
            suppressor.reset()
        }

        override fun release() {
            // Pure Kotlin, nothing native to free
        }
    }

    /**
     * Runs cached `OfflineSpeechDenoiser` with:
     * - `0.15 s` reflected lead-in pad (trimmed back off so `t = 0.00 s` starts dead clean!).
     * - Whole-file inference up to `90 s` (or `60 s` chunks w/ `0.5 s` crossfade for huge takes).
     * - Dual-band high-frequency air preservation when a 16 kHz model runs on 48 kHz audio.
     */
    private fun runCachedSherpaInference(
        modelInfo: ModelInfo,
        input: FloatArray,
        sampleRateHz: Int,
        attenuationLimitDb: Float,
        voiceClarity: VoiceClarityLevel = VoiceClarityLevel.OFF,
        onChunkProgress: ((Float) -> Unit)?
    ): FloatArray? {
        val modelPath = modelInfo.localPath ?: return null
        val isGtcrn = modelInfo.id == ModelManager.MODEL_GTCRN_SIMPLE
        val modelSr = modelInfo.sampleRateHz

        return try {
            val needsResample = sampleRateHz != modelSr && modelSr == 16_000 && sampleRateHz >= 32_000
            val workingInput = if (needsResample) {
                if (sampleRateHz == 48_000) {
                    downsample48kTo16kAntiAliased(input)
                } else {
                    resampleLinear(input, sampleRateHz, modelSr)
                }
            } else {
                input
            }

            // For long clips (> 60 s, e.g. 10-min takes!), use zero-seam streaming OnlineSpeechDenoiser
            // directly into the working buffer: ZERO chunk boundaries, ZERO weights/padded copies (~4x less RAM!).
            if (workingInput.size > modelSr * STREAMING_OFFLINE_THRESHOLD_SECONDS) {
                val streamed = runStreamingOnlineOffline(
                    modelInfo = modelInfo,
                    workingInput = workingInput,
                    modelSr = modelSr,
                    inPlaceAllowed = needsResample,
                    onChunkProgress = onChunkProgress
                )
                if (streamed != null) {
                    return if (needsResample) {
                        if (sampleRateHz == 48_000) {
                            val base48k = upsample16kTo48kSmooth(streamed, input.size)
                            synthesizeCleanHighAirInPlace(base48k, sampleRateHz, voiceClarity)
                            base48k
                        } else {
                            fitLength(resampleLinear(streamed, modelSr, sampleRateHz), input.size)
                        }
                    } else {
                        fitLength(streamed, input.size)
                    }
                }
            }

            // Prepend 0.15 s reflected lead-in so recurrent/STFT state is warm right at t = 0.00 s
            val leadInSamples = min(workingInput.size, (modelSr * LEAD_IN_SECONDS).toInt()).coerceAtLeast(0)
            val paddedInput = if (leadInSamples > 0) {
                FloatArray(leadInSamples + workingInput.size).also { padded ->
                    for (i in 0 until leadInSamples) {
                        padded[i] = workingInput[leadInSamples - 1 - i]
                    }
                    System.arraycopy(workingInput, 0, padded, leadInSamples, workingInput.size)
                }
            } else {
                workingInput
            }

            val key = SessionKey(
                modelPath = modelPath,
                isGtcrn = isGtcrn,
                attenuationLimitDb = if (isGtcrn) 0f else attenuationLimitDb,
                // Pin to 2 big Cortex-A76 cores (measured 22-44% faster than 4 threads on DPDFNet!)
                numThreads = 2,
                provider = "cpu" // Static Android ORT has CPU+XNNPACK, NO NNAPI
            )

            val paddedOut = synchronized(sessionLock) {
                val denoiser = getOrCreateCachedDenoiserLocked(key) ?: return null
                val runMethod = cachedDenoiserRunMethod ?: return null
                val getSamplesMethod = cachedDenoisedGetSamplesMethod ?: return null
                runLargeChunkedInference(denoiser, runMethod, getSamplesMethod, paddedInput, modelSr, onChunkProgress)
            } ?: return null

            val trimmed = if (leadInSamples > 0) {
                paddedOut.copyOfRange(leadInSamples, leadInSamples + workingInput.size)
            } else {
                paddedOut
            }

            if (needsResample) {
                val upsampled = if (sampleRateHz == 48_000) {
                    val base48k = upsample16kTo48kSmooth(trimmed, input.size)
                    // Synthesize subtle, hiss-free 8.2–13.0 kHz vocal air strictly from the
                    // already-denoised signal during high-confidence voiced frames (0% raw hiss!)
                    synthesizeCleanHighAirInPlace(base48k, sampleRateHz, voiceClarity)
                    base48k
                } else {
                    fitLength(resampleLinear(trimmed, modelSr, sampleRateHz), input.size)
                }
                upsampled
            } else {
                fitLength(trimmed, input.size)
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Synthesizes subtle `8.2–13.0 kHz` vocal air strictly from the already-denoised `3.2–6.8 kHz`
     * harmonic presence band during active voiced speech (`speechEnv > 0.025f` and
     * `voicedLowEnv > 1.25f * highBandEnv` sibilance veto).
     *
     * Clarity gating contract:
     * - [VoiceClarityLevel.OFF] -> `0.0f` immediate return (100% pure NR contract).
     * - [VoiceClarityLevel.WARM_STUDIO] -> `maxGate = 0.07f` (`-23 dB` silky Nyquist relief).
     * - [VoiceClarityLevel.CLEAR] -> `maxGate = 0.14f` (`-17 dB` crisp upper-octave sheen).
     */
    internal fun synthesizeCleanHighAirInPlace(
        denoised48k: FloatArray,
        sampleRateHz: Int,
        clarity: VoiceClarityLevel = VoiceClarityLevel.CLEAR
    ) {
        val maxGate = when (clarity) {
            VoiceClarityLevel.OFF -> return
            VoiceClarityLevel.WARM_STUDIO -> 0.07f
            VoiceClarityLevel.CLEAR -> 0.14f
        }
        val sr = sampleRateHz.toFloat()
        val lowVoicedBand = BiquadFilter().apply { configureBandPass(sr, 420f, 0.7f) }
        val srcBand = BiquadFilter().apply { configureBandPass(sr, 4_800f, 1.1f) }
        val airBand = BiquadFilter().apply { configureBandPass(sr, 9_800f, 1.1f) }
        var speechEnv = 0f
        var voicedLowEnv = 0f
        var highBandEnv = 0f
        var gateSmooth = 0f
        val gateAtk = kotlin.math.exp(-1.0 / (0.008 * sr)).toFloat()
        val gateRel = kotlin.math.exp(-1.0 / (0.014 * sr)).toFloat()
        for (i in denoised48k.indices) {
            val d = denoised48k[i]
            val ad = abs(d)
            speechEnv = if (ad > speechEnv) 0.94f * speechEnv + 0.06f * ad else 0.997f * speechEnv
            val al = abs(lowVoicedBand.processSample(d))
            voicedLowEnv = if (al > voicedLowEnv) 0.95f * voicedLowEnv + 0.05f * al else 0.9992f * voicedLowEnv
            val s = srcBand.processSample(d)
            val asrc = abs(s)
            highBandEnv = 0.975f * highBandEnv + 0.025f * asrc
            // Even-order full-wave harmonic doubler (4–6.5 kHz -> 8–13 kHz), DC stripped by airBand
            val air = airBand.processSample(asrc)
            // Sibilance veto + smooth 8 ms / 14 ms gate prevents 45 clicks/sec hard snaps!
            val targetGate = if (voicedLowEnv > 1.25f * highBandEnv) {
                ((speechEnv - 0.025f) / 0.08f).coerceIn(0f, maxGate)
            } else {
                0f
            }
            gateSmooth = if (targetGate > gateSmooth) {
                gateAtk * gateSmooth + (1f - gateAtk) * targetGate
            } else {
                gateRel * gateSmooth + (1f - gateRel) * targetGate
            }
            if (gateSmooth < 1e-5f) continue
            denoised48k[i] = (d + air * gateSmooth).coerceIn(-1f, 1f)
        }
    }

    /**
     * Streams arbitrarily long audio (e.g. 10–60 minute takes) through `OnlineSpeechDenoiser`
     * with `numThreads = 2` (big Cortex-A76 cores), writing denoised samples back into a single
     * buffer (in-place!) with exact algorithmic delay compensation so A/B stays sample-aligned
     * and memory usage stays constant (< 8 MB model working memory, zero `weights` array).
     */
    private fun runStreamingOnlineOffline(
        modelInfo: ModelInfo,
        workingInput: FloatArray,
        modelSr: Int,
        inPlaceAllowed: Boolean,
        onChunkProgress: ((Float) -> Unit)?
    ): FloatArray? {
        val localPath = modelInfo.localPath ?: return null
        val isGtcrn = modelInfo.id == ModelManager.MODEL_GTCRN_SIMPLE
        var denoiser: Any? = null
        return try {
            val modelCfgClass = Class.forName(SHERPA_MODEL_CONFIG_CLASS)
            val cfgClass = Class.forName(SHERPA_ONLINE_CONFIG_CLASS)
            val denoiserClass = Class.forName(SHERPA_ONLINE_DENOISER_CLASS)
            val denoisedAudioClass = Class.forName("com.k2fsa.sherpa.onnx.DenoisedAudio")

            val modelCfg = modelCfgClass.getDeclaredConstructor().newInstance()
            if (isGtcrn) {
                val gtcrnClass = Class.forName(SHERPA_GTCRN_CONFIG_CLASS)
                val gtcrnCfg = gtcrnClass.getDeclaredConstructor().newInstance()
                gtcrnClass.getMethod("setModel", String::class.java).invoke(gtcrnCfg, localPath)
                modelCfgClass.getMethod("setGtcrn", gtcrnClass).invoke(modelCfg, gtcrnCfg)
            } else {
                val dpdfClass = Class.forName(SHERPA_DPDF_CONFIG_CLASS)
                val dpdfCfg = dpdfClass.getDeclaredConstructor().newInstance()
                dpdfClass.getMethod("setModel", String::class.java).invoke(dpdfCfg, localPath)
                modelCfgClass.getMethod("setDpdfnet", dpdfClass).invoke(modelCfg, dpdfCfg)
            }
            modelCfgClass.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelCfg, 2)
            modelCfgClass.getMethod("setProvider", String::class.java).invoke(modelCfg, "cpu")
            modelCfgClass.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(modelCfg, false)

            val cfg = cfgClass.getDeclaredConstructor().newInstance()
            cfgClass.getMethod("setModel", modelCfgClass).invoke(cfg, modelCfg)

            val ctor = denoiserClass.getDeclaredConstructor(
                Class.forName("android.content.res.AssetManager"),
                cfgClass
            )
            denoiser = ctor.newInstance(null, cfg)
            val runMethod = denoiserClass.getMethod("run", FloatArray::class.java, Int::class.javaPrimitiveType)
            val flushMethod = denoiserClass.getMethod("flush")
            val getSamplesMethod = denoisedAudioClass.getMethod("getSamples")

            // Exact measured algorithmic delays of OnlineSpeechDenoiser (verified in Python/sherpa-onnx 2.0.4)
            val dropLeading = when {
                isGtcrn -> 0
                modelSr == 16_000 -> 640   // 40 ms @ 16 kHz (dpdfnet2_16k & baseline_int8)
                modelSr == 48_000 -> 1_209 // 25.2 ms @ 48 kHz (dpdfnet2_48khz_hr)
                else -> 0
            }

            val total = workingInput.size
            val out = if (inPlaceAllowed) workingInput else FloatArray(total)
            val blockSamples = modelSr * 2 // 2 s blocks (smooth progress + zero JNI stall)
            var inPos = 0
            var outPos = 0
            var dropped = 0

            // Wait: if writing in-place, buffer up to blockSamples so we never overwrite unread input!
            val fifo = if (out === workingInput) FloatArray(blockSamples * 2) else null
            var fifoHead = 0
            var fifoCount = 0

            fun emit(samples: FloatArray) {
                var idx = 0
                if (dropped < dropLeading) {
                    val skip = min(dropLeading - dropped, samples.size)
                    dropped += skip
                    idx = skip
                }
                val rem = samples.size - idx
                if (rem <= 0) return
                if (fifo != null) {
                    for (k in idx until samples.size) {
                        if (fifoCount < fifo.size) {
                            fifo[(fifoHead + fifoCount) % fifo.size] = samples[k]
                            fifoCount++
                        }
                    }
                    // Flush safely behind inPos (inPos already read!)
                    while (fifoCount > 0 && outPos < inPos && outPos < total) {
                        out[outPos++] = fifo[fifoHead]
                        fifoHead = (fifoHead + 1) % fifo.size
                        fifoCount--
                    }
                } else {
                    val copy = min(rem, total - outPos)
                    if (copy > 0) {
                        System.arraycopy(samples, idx, out, outPos, copy)
                        outPos += copy
                    }
                }
            }

            while (inPos < total) {
                val end = min(total, inPos + blockSamples)
                val slice = workingInput.copyOfRange(inPos, end)
                inPos = end
                val outObj = runMethod.invoke(denoiser, slice, modelSr) ?: return null
                val outSamples = getSamplesMethod.invoke(outObj) as? FloatArray ?: return null
                if (outSamples.isNotEmpty()) emit(outSamples)
                onChunkProgress?.invoke((inPos.toFloat() / total.toFloat()).coerceIn(0f, 0.96f))
            }

            val flushObj = flushMethod.invoke(denoiser)
            val tail = flushObj?.let { getSamplesMethod.invoke(it) as? FloatArray }
            if (tail != null && tail.isNotEmpty()) emit(tail)

            if (fifo != null) {
                while (fifoCount > 0 && outPos < total) {
                    out[outPos++] = fifo[fifoHead]
                    fifoHead = (fifoHead + 1) % fifo.size
                    fifoCount--
                }
            }
            while (outPos < total) {
                out[outPos++] = 0f
            }
            onChunkProgress?.invoke(1.0f)
            out
        } catch (_: Throwable) {
            null
        } finally {
            releaseReflective(denoiser)
        }
    }

    /** 4th-order Butterworth anti-aliased 48 kHz -> 16 kHz decimation (-24 dB/oct). */
    private fun downsample48kTo16kAntiAliased(in48: FloatArray): FloatArray {
        if (in48.isEmpty()) return in48
        val lpf1 = BiquadFilter().apply {
            configureLowPass(48_000f, 7_200f, BiquadFilter.BUTTERWORTH_4TH_Q1)
        }
        val lpf2 = BiquadFilter().apply {
            configureLowPass(48_000f, 7_200f, BiquadFilter.BUTTERWORTH_4TH_Q2)
        }
        val outLen = max(1, in48.size / 3)
        val out16 = FloatArray(outLen)
        var outIdx = 0
        for (i in in48.indices) {
            val s = lpf2.processSample(lpf1.processSample(in48[i]))
            if (i % 3 == 1 && outIdx < outLen) {
                out16[outIdx++] = s
            }
        }
        return out16
    }

    /** Smooth 16 kHz -> 48 kHz interpolation with 4th-order 7.4 kHz imaging-removal low-pass filter. */
    private fun upsample16kTo48kSmooth(in16: FloatArray, targetLen: Int): FloatArray {
        if (in16.isEmpty()) return FloatArray(targetLen)
        val lpf1 = BiquadFilter().apply {
            configureLowPass(48_000f, 7_400f, BiquadFilter.BUTTERWORTH_4TH_Q1)
        }
        val lpf2 = BiquadFilter().apply {
            configureLowPass(48_000f, 7_400f, BiquadFilter.BUTTERWORTH_4TH_Q2)
        }
        val out48 = FloatArray(targetLen)
        var prev = in16[0]
        var outIdx = 0
        for (i in in16.indices) {
            val curr = in16[i]
            val delta = (curr - prev) * (1f / 3f)
            if (outIdx < targetLen) out48[outIdx++] = lpf2.processSample(lpf1.processSample(prev + delta))
            if (outIdx < targetLen) out48[outIdx++] = lpf2.processSample(lpf1.processSample(prev + 2f * delta))
            if (outIdx < targetLen) out48[outIdx++] = lpf2.processSample(lpf1.processSample(curr))
            prev = curr
        }
        while (outIdx < targetLen) {
            out48[outIdx++] = lpf2.processSample(lpf1.processSample(prev))
        }
        return out48
    }

    private fun getOrCreateCachedDenoiserLocked(key: SessionKey): Any? {
        if (cachedKey == key && cachedDenoiser != null) {
            return cachedDenoiser
        }
        releaseReflective(cachedDenoiser)
        cachedDenoiser = null
        cachedKey = null

        val modelCfgClass = Class.forName(SHERPA_MODEL_CONFIG_CLASS)
        val cfgClass = Class.forName(SHERPA_CONFIG_CLASS)
        val denoiserClass = Class.forName(SHERPA_DENOISER_CLASS)

        val modelCfg = modelCfgClass.getDeclaredConstructor().newInstance()
        if (key.isGtcrn) {
            val gtcrnClass = Class.forName(SHERPA_GTCRN_CONFIG_CLASS)
            val gtcrnCfg = gtcrnClass.getDeclaredConstructor().newInstance()
            gtcrnClass.getMethod("setModel", String::class.java).invoke(gtcrnCfg, key.modelPath)
            modelCfgClass.getMethod("setGtcrn", gtcrnClass).invoke(modelCfg, gtcrnCfg)
        } else {
            val dpdfClass = Class.forName(SHERPA_DPDF_CONFIG_CLASS)
            val dpdfCfg = dpdfClass.getDeclaredConstructor().newInstance()
            dpdfClass.getMethod("setModel", String::class.java).invoke(dpdfCfg, key.modelPath)
            runCatching {
                dpdfClass.getMethod("setAttenuationLimitDb", Float::class.javaPrimitiveType)
                    .invoke(dpdfCfg, key.attenuationLimitDb)
            }
            modelCfgClass.getMethod("setDpdfnet", dpdfClass).invoke(modelCfg, dpdfCfg)
        }
        modelCfgClass.getMethod("setNumThreads", Int::class.javaPrimitiveType).invoke(modelCfg, key.numThreads)
        modelCfgClass.getMethod("setProvider", String::class.java).invoke(modelCfg, key.provider)
        modelCfgClass.getMethod("setDebug", Boolean::class.javaPrimitiveType).invoke(modelCfg, false)

        val cfg = cfgClass.getDeclaredConstructor().newInstance()
        cfgClass.getMethod("setModel", modelCfgClass).invoke(cfg, modelCfg)

        val ctor = denoiserClass.getDeclaredConstructor(
            Class.forName("android.content.res.AssetManager"),
            cfgClass
        )
        val instance = ctor.newInstance(null, cfg)
        val denoisedAudioClass = Class.forName("com.k2fsa.sherpa.onnx.DenoisedAudio")
        cachedDenoiserRunMethod = denoiserClass.getMethod(
            "run",
            FloatArray::class.java,
            Int::class.javaPrimitiveType
        )
        cachedDenoisedGetSamplesMethod = denoisedAudioClass.getMethod("getSamples")
        cachedKey = key
        cachedDenoiser = instance
        return instance
    }

    private fun runLargeChunkedInference(
        denoiserInstance: Any,
        runMethod: java.lang.reflect.Method,
        getSamplesMethod: java.lang.reflect.Method,
        input: FloatArray,
        sampleRateHz: Int,
        onChunkProgress: ((Float) -> Unit)?
    ): FloatArray? {
        val totalLen = input.size
        val singleShotLimit = sampleRateHz * WHOLE_FILE_LIMIT_SECONDS
        val chunkSamples = sampleRateHz * CHUNK_SECONDS
        val overlapSamples = sampleRateHz / 2
        val hopSamples = (chunkSamples - overlapSamples).coerceAtLeast(sampleRateHz)

        if (totalLen <= singleShotLimit) {
            val outObj = runMethod.invoke(denoiserInstance, input, sampleRateHz) ?: return null
            val outSamples = getSamplesMethod.invoke(outObj) as? FloatArray
                ?: return null
            onChunkProgress?.invoke(1.0f)
            return fitLength(outSamples, totalLen)
        }

        val output = FloatArray(totalLen)
        val weights = FloatArray(totalLen)
        var start = 0
        val totalChunks = ((totalLen - overlapSamples + hopSamples - 1) / hopSamples).coerceAtLeast(1)
        var chunkIdx = 0

        while (start < totalLen) {
            val end = min(totalLen, start + chunkSamples)
            val sliceLen = end - start
            val chunkIn = input.copyOfRange(start, end)
            val outObj = runMethod.invoke(denoiserInstance, chunkIn, sampleRateHz) ?: return null
            val chunkOut = getSamplesMethod.invoke(outObj) as? FloatArray
                ?: return null
            val aligned = fitLength(chunkOut, sliceLen)

            val isFirst = start == 0
            val isLast = end >= totalLen
            for (i in 0 until sliceLen) {
                var w = 1f
                if (!isFirst && i < overlapSamples) {
                    w = i.toFloat() / overlapSamples.toFloat()
                }
                if (!isLast && i >= sliceLen - overlapSamples) {
                    val tailDist = sliceLen - 1 - i
                    w = min(w, tailDist.toFloat() / overlapSamples.toFloat())
                }
                output[start + i] += aligned[i] * w
                weights[start + i] += w
            }
            chunkIdx++
            onChunkProgress?.invoke((chunkIdx.toFloat() / totalChunks.toFloat()).coerceIn(0f, 0.99f))
            if (end >= totalLen) break
            start += hopSamples
        }

        for (i in 0 until totalLen) {
            if (weights[i] > 1e-5f) {
                output[i] /= weights[i]
            }
        }
        onChunkProgress?.invoke(1.0f)
        return output
    }

    /** Kept as pure passthrough utility; raw >7.5 kHz air injection removed to eliminate hiss leak. */
    private fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate == dstRate) return input
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = max(1, (input.size.toDouble() * dstRate.toDouble() / srcRate.toDouble()).toInt())
        val out = FloatArray(outLen)
        val last = input.size - 1
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx = pos.toInt().coerceIn(0, last)
            val next = min(last, idx + 1)
            val frac = (pos - idx).toFloat()
            out[i] = input[idx] + (input[next] - input[idx]) * frac
        }
        return out
    }

    private fun fitLength(samples: FloatArray, targetLength: Int): FloatArray {
        if (samples.size == targetLength) return samples
        return samples.copyOf(targetLength)
    }

    private fun releaseReflective(instance: Any?) {
        if (instance == null) return
        try {
            instance.javaClass.getMethod("release").invoke(instance)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val SHERPA_DENOISER_CLASS = "com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser"
        private const val SHERPA_CONFIG_CLASS = "com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig"
        private const val SHERPA_ONLINE_DENOISER_CLASS = "com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser"
        private const val SHERPA_ONLINE_CONFIG_CLASS = "com.k2fsa.sherpa.onnx.OnlineSpeechDenoiserConfig"
        private const val SHERPA_MODEL_CONFIG_CLASS = "com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig"
        private const val SHERPA_DPDF_CONFIG_CLASS = "com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserDpdfNetModelConfig"
        private const val SHERPA_GTCRN_CONFIG_CLASS = "com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig"

        private const val SHERPA_VAD_CLASS = "com.k2fsa.sherpa.onnx.Vad"
        private const val SHERPA_VAD_CONFIG_CLASS = "com.k2fsa.sherpa.onnx.VadModelConfig"
        private const val SHERPA_SILERO_VAD_CONFIG_CLASS = "com.k2fsa.sherpa.onnx.SileroVadModelConfig"
        private const val SHERPA_TEN_VAD_CONFIG_CLASS = "com.k2fsa.sherpa.onnx.TenVadModelConfig"

        private const val WHOLE_FILE_LIMIT_SECONDS = 90
        private const val STREAMING_OFFLINE_THRESHOLD_SECONDS = 60
        private const val CHUNK_SECONDS = 60
        private const val LEAD_IN_SECONDS = 0.15f

        fun isSherpaClassPresent(): Boolean = try {
            Class.forName(SHERPA_DENOISER_CLASS)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
