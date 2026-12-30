package com.stillvoice.app.processing

import com.stillvoice.app.ai.DeepFilterNet3Engine
import com.stillvoice.app.ai.ModelManager
import com.stillvoice.app.ai.SherpaDpdfNetEngine
import com.stillvoice.app.cloud.StudioCloudClient
import com.stillvoice.app.dsp.BroadcastDspChain
import com.stillvoice.app.model.AudioFormat
import com.stillvoice.app.model.CloudClientContract
import com.stillvoice.app.model.CloudConfig
import com.stillvoice.app.model.CloudProvider
import com.stillvoice.app.model.EnhanceEngineContract
import com.stillvoice.app.model.EnhanceOptions
import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.EnhanceProgress
import com.stillvoice.app.model.EnhanceStage
import com.stillvoice.app.model.NoiseReductionLevel
import com.stillvoice.app.model.ProcessedVariant
import com.stillvoice.app.model.Recording
import com.stillvoice.app.model.VoiceClarityLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Orchestrates non-destructive enhancement presets (`Original`, `Natural`, `Strong`,
 * `Podcast`, `Studio Cloud`) on `Dispatchers.IO`.
 *
 * Guarantees:
 * - Never overwrites or mutates the master WAV file.
 * - Writes output to a temp `.part` file and atomically renames to `outputWavPath`.
 * - Updates waveform peak array and reports granular [EnhanceProgress] via [StateFlow].
 * - Supports cancellation across local DSP, AI inference, and cloud upload/download.
 */
class EnhanceOrchestrator(
    private val dspChain: BroadcastDspChain,
    private val sherpaEngine: SherpaDpdfNetEngine,
    private val cloudClient: CloudClientContract,
    private val processedDir: File? = null,
    private val modelManager: ModelManager? = null,
    private val deepFilterNet3Engine: DeepFilterNet3Engine? = null
) : EnhanceEngineContract {

    private val _progress = MutableStateFlow(EnhanceProgress())
    override val progress: StateFlow<EnhanceProgress> = _progress.asStateFlow()

    private val cancelRequested = AtomicBoolean(false)

    override fun cancelCurrent() {
        cancelRequested.set(true)
        cloudClient.cancel()
        val current = _progress.value
        if (current.isRunning) {
            _progress.value = current.copy(
                stage = EnhanceStage.CANCELLED,
                message = "Cancelled"
            )
        }
    }

    override fun resetProgress() {
        cancelRequested.set(false)
        _progress.value = EnhanceProgress()
    }

    override suspend fun enhanceWithOptions(
        recording: Recording,
        options: EnhanceOptions,
        cloudConfig: CloudConfig?,
        onProgress: ((EnhanceProgress) -> Unit)?
    ): Result<ProcessedVariant> = enhanceWithOptionsFromPath(
        recording = recording,
        inputWavPath = recording.originalFilePath,
        options = options,
        cloudConfig = cloudConfig,
        onProgress = onProgress
    )

    suspend fun enhanceWithOptionsFromPath(
        recording: Recording,
        inputWavPath: String,
        options: EnhanceOptions,
        cloudConfig: CloudConfig? = null,
        onProgress: ((EnhanceProgress) -> Unit)? = null
    ): Result<ProcessedVariant> {
        val baseDir = processedDir ?: File(recording.originalFilePath).parentFile?.let {
            File(it.parentFile ?: it, "processed")
        } ?: File(recording.originalFilePath).parentFile!!
        if (!baseDir.exists()) baseDir.mkdirs()

        val preset = options.toPreset()
        val outFile = File(
            baseDir,
            "${recording.id}_${preset.id}_${System.currentTimeMillis()}.wav"
        )
        return enhanceFileWithOptions(
            inputWavPath = inputWavPath,
            outputWavPath = outFile.absolutePath,
            recordingId = recording.id,
            options = options,
            cloudConfig = cloudConfig,
            onProgress = onProgress
        )
    }

    override suspend fun enhanceRecording(
        recording: Recording,
        preset: EnhancePreset,
        wetDryMix: Float,
        cloudConfig: CloudConfig?,
        onProgress: ((EnhanceProgress) -> Unit)?
    ): Result<ProcessedVariant> {
        val baseDir = processedDir ?: File(recording.originalFilePath).parentFile?.let {
            File(it.parentFile ?: it, "processed")
        } ?: File(recording.originalFilePath).parentFile!!
        if (!baseDir.exists()) baseDir.mkdirs()

        val outFile = File(
            baseDir,
            "${recording.id}_${preset.id}_${System.currentTimeMillis()}.wav"
        )
        return enhanceFile(
            inputWavPath = recording.originalFilePath,
            outputWavPath = outFile.absolutePath,
            recordingId = recording.id,
            preset = preset,
            wetDryMix = wetDryMix,
            cloudConfig = cloudConfig,
            onProgress = onProgress
        )
    }

    override suspend fun enhanceFile(
        inputWavPath: String,
        outputWavPath: String,
        recordingId: String,
        preset: EnhancePreset,
        wetDryMix: Float,
        cloudConfig: CloudConfig?,
        onProgress: ((EnhanceProgress) -> Unit)?
    ): Result<ProcessedVariant> {
        val options = when (preset) {
            EnhancePreset.ORIGINAL -> EnhanceOptions(
                noiseReduction = NoiseReductionLevel.OFF,
                isolation = com.stillvoice.app.model.VoiceIsolationLevel.OFF,
                voiceClarity = VoiceClarityLevel.OFF,
                wetDryMix = 0f
            )
            EnhancePreset.NATURAL -> EnhanceOptions(
                noiseReduction = NoiseReductionLevel.NATURAL,
                voiceClarity = VoiceClarityLevel.OFF,
                wetDryMix = wetDryMix
            )
            EnhancePreset.STRONG -> EnhanceOptions(
                noiseReduction = NoiseReductionLevel.STRONG,
                voiceClarity = VoiceClarityLevel.OFF,
                wetDryMix = wetDryMix
            )
            EnhancePreset.PODCAST -> EnhanceOptions(
                noiseReduction = NoiseReductionLevel.NATURAL,
                voiceClarity = VoiceClarityLevel.WARM_STUDIO,
                wetDryMix = wetDryMix
            )
            EnhancePreset.STUDIO_CLOUD -> EnhanceOptions(
                noiseReduction = NoiseReductionLevel.NATURAL,
                voiceClarity = VoiceClarityLevel.WARM_STUDIO,
                wetDryMix = wetDryMix,
                useCloud = true
            )
        }
        return enhanceFileWithOptions(
            inputWavPath = inputWavPath,
            outputWavPath = outputWavPath,
            recordingId = recordingId,
            options = options,
            cloudConfig = cloudConfig,
            onProgress = onProgress
        )
    }

    suspend fun enhanceFileWithOptions(
        inputWavPath: String,
        outputWavPath: String,
        recordingId: String,
        options: EnhanceOptions,
        cloudConfig: CloudConfig? = null,
        onProgress: ((EnhanceProgress) -> Unit)? = null
    ): Result<ProcessedVariant> = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        cancelRequested.set(false)
        val preset = options.toPreset()
        val wetDryMix = options.wetDryMix.coerceIn(0f, 1f)
        val inputFile = File(inputWavPath)
        val outputFile = File(outputWavPath)
        val tempFile = File(outputFile.parentFile ?: inputFile.parentFile, "${outputFile.name}.part")

        fun emit(state: EnhanceProgress) {
            _progress.value = state
            onProgress?.invoke(state)
        }

        try {
            if (!inputFile.exists() || inputFile.length() <= 44L) {
                throw IllegalArgumentException("Master recording file not found or invalid.")
            }
            if (inputFile.canonicalPath == outputFile.canonicalPath) {
                throw IllegalArgumentException("Refusing to overwrite master recording file.")
            }
            outputFile.parentFile?.mkdirs()

            emit(
                EnhanceProgress(
                    stage = EnhanceStage.PREPARING,
                    fraction = 0.05f,
                    message = "Reading master audio…",
                    activeEngineName = if (options.useCloud) "Studio Cloud" else sherpaEngine.activeEngineNameForOptions(options),
                    recordingId = recordingId,
                    targetPreset = preset
                )
            )

            // Handle Original bypass cleanly as a non-destructive copy
            if (!options.useCloud &&
                options.noiseReduction == NoiseReductionLevel.OFF &&
                options.isolation == com.stillvoice.app.model.VoiceIsolationLevel.OFF &&
                options.voiceClarity == VoiceClarityLevel.OFF &&
                !options.dereverb
            ) {
                inputFile.copyTo(tempFile, overwrite = true)
                atomicMove(tempFile, outputFile)
                val info = readWavHeader(outputFile)
                val peaks = extractPeaksFromWav(outputFile, PEAK_BARS)
                val variant = ProcessedVariant(
                    id = UUID.randomUUID().toString(),
                    recordingId = recordingId,
                    preset = EnhancePreset.ORIGINAL,
                    filePath = outputFile.absolutePath,
                    format = AudioFormat.WAV,
                    sampleRateHz = info.sampleRateHz,
                    channels = info.channels,
                    durationMs = info.durationMs,
                    fileSizeBytes = outputFile.length(),
                    engineName = "Original (Master Copy)",
                    wetDryMix = 0f,
                    noiseReductionDb = null,
                    peaks = peaks
                )
                emit(
                    EnhanceProgress(
                        stage = EnhanceStage.COMPLETED,
                        fraction = 1f,
                        message = "Ready",
                        activeEngineName = variant.engineName,
                        recordingId = recordingId,
                        targetPreset = EnhancePreset.ORIGINAL,
                        resultVariant = variant
                    )
                )
                return@withContext Result.success(variant)
            }

            // Studio Cloud remote enhancement path (with automatic local fallback when FREE_HF_SPACE is busy/offline)
            if (options.useCloud) {
                val baseCfg = cloudConfig
                    ?: throw IllegalStateException("Cloud Studio is not configured.")
                if (!baseCfg.privacyConsentGranted) {
                    throw SecurityException("Enable privacy consent in Settings before uploading audio to Studio Cloud.")
                }
                val isFreeHfSpace = options.cloudProvider == CloudProvider.FREE_HF_SPACE ||
                    baseCfg.provider == CloudProvider.FREE_HF_SPACE
                val cfg = if (isFreeHfSpace && baseCfg.provider != CloudProvider.FREE_HF_SPACE) {
                    baseCfg.copy(provider = CloudProvider.FREE_HF_SPACE)
                } else {
                    baseCfg
                }

                val denoiseOnly = options.voiceClarity == VoiceClarityLevel.OFF
                val broadcastDsp = options.voiceClarity != VoiceClarityLevel.OFF
                val cloudMode = when {
                    isFreeHfSpace -> "free_hf_space"
                    options.cloudProvider == CloudProvider.AI_COUSTICS -> "aicoustics"
                    else -> options.cloudModelMode.ifBlank { cfg.cloudModelMode.ifBlank { "resemble" } }
                }
                val cloudLabel = when {
                    isFreeHfSpace -> "Free Cloud (HF Space)"
                    cloudMode == "aicoustics" -> "ai-coustics (${cfg.aiCousticsModel})"
                    else -> "Modal (${cloudMode.replaceFirstChar { it.uppercase() }})"
                }
                val cloudResult = if (cloudClient is StudioCloudClient) {
                    cloudClient.enhanceAudioWithOptions(
                        inputFile = inputFile,
                        outputFile = tempFile,
                        config = cfg,
                        mode = cloudMode,
                        wetDry = wetDryMix,
                        denoiseOnly = denoiseOnly,
                        dereverb = options.dereverb,
                        broadcastDsp = broadcastDsp,
                        outputFormat = "wav",
                        aicModel = cfg.aiCousticsModel.ifBlank { "quail-voice-focus" }
                    ) { frac, msg ->
                        val stage = when {
                            frac < 0.45f -> EnhanceStage.UPLOADING
                            frac < 0.72f -> EnhanceStage.PROCESSING_CLOUD
                            else -> EnhanceStage.DOWNLOADING
                        }
                        emit(
                            EnhanceProgress(
                                stage = stage,
                                fraction = frac,
                                message = msg,
                                activeEngineName = cloudLabel,
                                recordingId = recordingId,
                                targetPreset = preset
                            )
                        )
                    }
                } else {
                    cloudClient.enhanceAudio(inputFile, tempFile, cfg) { frac, msg ->
                        val stage = when {
                            frac < 0.45f -> EnhanceStage.UPLOADING
                            frac < 0.72f -> EnhanceStage.PROCESSING_CLOUD
                            else -> EnhanceStage.DOWNLOADING
                        }
                        emit(
                            EnhanceProgress(
                                stage = stage,
                                fraction = frac,
                                message = msg,
                                activeEngineName = cloudLabel,
                                recordingId = recordingId,
                                targetPreset = preset
                            )
                        )
                    }
                }

                if (cloudResult.isSuccess) {
                    val meta = cloudResult.getOrThrow()
                    if (cancelRequested.get()) throw InterruptedException("Cancelled")
                    atomicMove(tempFile, outputFile)

                    val outInfo = readWavHeader(outputFile)
                    val dryHeader = readWavHeader(inputFile)
                    val drySamples = readWavAsMonoFloat(inputFile, dryHeader)
                    var wetSamples = readWavAsMonoFloat(outputFile, outInfo)
                    var finalLufs = meta.lufsIntegrated
                    var finalEngineName = meta.engineName

                    // Hybrid Cloud Denoise + Local Stage 2/3 Mastering for FREE_HF_SPACE:
                    // Public HF Space runs raw Stage 1 DeepFilterNet2, so pass through local Stage 2
                    // (VoiceIsolationGate w/ VAD) & Stage 3 (Dereverb + Clarity + LUFS -16 + wetDryMix).
                    val needsLocalStage2Or3 = isFreeHfSpace && (
                        options.isolation != com.stillvoice.app.model.VoiceIsolationLevel.OFF ||
                            options.voiceClarity != VoiceClarityLevel.OFF ||
                            options.dereverb ||
                            wetDryMix < 0.999f
                        )
                    if (needsLocalStage2Or3 && wetSamples.isNotEmpty()) {
                        val refDry = if (drySamples.size == wetSamples.size) {
                            drySamples
                        } else {
                            FloatArray(wetSamples.size) { idx ->
                                drySamples[idx.coerceIn(0, (drySamples.size - 1).coerceAtLeast(0))]
                            }
                        }
                        var vadResult: Pair<FloatArray, Float>? = null
                        if (options.isolation != com.stillvoice.app.model.VoiceIsolationLevel.OFF &&
                            options.isolationBackend != "rms_gate" &&
                            sherpaEngine.isSherpaRuntimeAvailable
                        ) {
                            val vadPath = modelManager?.getReadyVadModelPath(options.isolationBackend)
                            if (vadPath != null) {
                                vadResult = sherpaEngine.computeVadSpeechProbabilities(
                                    vadModelPath = vadPath,
                                    samples = wetSamples,
                                    sampleRateHz = outInfo.sampleRateHz
                                )
                            }
                        }
                        val postParams = com.stillvoice.app.dsp.DspChainParams.forOptions(
                            noiseReduction = options.noiseReduction,
                            voiceClarity = options.voiceClarity,
                            dereverb = options.dereverb
                        )
                        val postRes = dspChain.processBufferWithParams(
                            input = wetSamples,
                            sampleRateHz = outInfo.sampleRateHz,
                            params = postParams,
                            wetDryMix = wetDryMix,
                            skipDenoiserBecauseAiRan = true,
                            engineLabel = meta.engineName,
                            referenceDryInput = refDry,
                            isolationFloorDb = options.isolation.floorDb,
                            vadSpeechProbs = vadResult?.first,
                            vadHopMs = vadResult?.second ?: 32f
                        )
                        wetSamples = postRes.samples
                        finalLufs = postRes.lufsIntegrated ?: finalLufs
                        val extras = mutableListOf<String>()
                        if (options.dereverb) extras += "Dereverb"
                        if (options.isolation != com.stillvoice.app.model.VoiceIsolationLevel.OFF) {
                            extras += options.isolation.displayName
                        }
                        if (options.voiceClarity != VoiceClarityLevel.OFF) {
                            extras += options.voiceClarity.displayName
                        }
                        if (extras.isNotEmpty()) {
                            finalEngineName = "${meta.engineName} + ${extras.joinToString(" + ")}"
                        }
                        writeMonoFloatToWavPcm16(tempFile, wetSamples, outInfo.sampleRateHz)
                        atomicMove(tempFile, outputFile)
                    }

                    val noiseDrop = BroadcastDspChain.measureNoiseFloorDropDb(drySamples, wetSamples, outInfo.sampleRateHz)
                    val peaks = computePeaks(wetSamples, PEAK_BARS)
                    val variant = ProcessedVariant(
                        id = UUID.randomUUID().toString(),
                        recordingId = recordingId,
                        preset = EnhancePreset.STUDIO_CLOUD,
                        filePath = outputFile.absolutePath,
                        format = AudioFormat.WAV,
                        sampleRateHz = outInfo.sampleRateHz,
                        channels = outInfo.channels,
                        durationMs = if (meta.durationMs > 0L) meta.durationMs else outInfo.durationMs,
                        fileSizeBytes = outputFile.length(),
                        engineName = finalEngineName,
                        wetDryMix = wetDryMix,
                        lufsIntegrated = finalLufs,
                        noiseReductionDb = noiseDrop,
                        processingTimeMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                        peaks = peaks
                    )
                    emit(
                        EnhanceProgress(
                            stage = EnhanceStage.COMPLETED,
                            fraction = 1f,
                            message = "Enhanced with ${variant.engineName}",
                            activeEngineName = variant.engineName,
                            recordingId = recordingId,
                            targetPreset = EnhancePreset.STUDIO_CLOUD,
                            resultVariant = variant
                        )
                    )
                    return@withContext Result.success(variant)
                } else if (!isFreeHfSpace || cancelRequested.get()) {
                    throw cloudResult.exceptionOrNull() ?: IllegalStateException("Cloud enhancement failed.")
                } else {
                    if (tempFile.exists()) tempFile.delete()
                    emit(
                        EnhanceProgress(
                            stage = EnhanceStage.DENOISING,
                            fraction = 0.12f,
                            message = "Free Cloud busy — falling back to on-device AI…",
                            activeEngineName = sherpaEngine.activeEngineNameForOptions(options),
                            recordingId = recordingId,
                            targetPreset = preset
                        )
                    )
                }
            }

            // Local on-device enhancement routing:
            // - deepfilternet3_onnx (or auto/fast/hd_48k when only DF3 is downloaded) -> DeepFilterNet3Engine
            // - auto / hd_48k / fast / dpdfnet2_48khz_hr / dpdfnet2_16k / dpdfnet8_48khz_hr / gtcrn_simple / int8 -> SherpaDpdfNetEngine
            // - builtin_dsp -> BroadcastDspChain
            val header = readWavHeader(inputFile)
            val hasSherpaReady = modelManager?.getReadyModelPath(options.preferredModelId) != null
            val useDf3 = options.noiseReduction != NoiseReductionLevel.OFF &&
                deepFilterNet3Engine != null &&
                deepFilterNet3Engine.areModelFilesReady() &&
                (options.preferredModelId == DeepFilterNet3Engine.MODEL_ID ||
                    (options.preferredModelId == ModelManager.DENOISER_AUTO && header.durationMs > 90_000L) ||
                    (options.preferredModelId in setOf(
                        ModelManager.DENOISER_AUTO,
                        ModelManager.DENOISER_FAST,
                        ModelManager.DENOISER_HD_48K
                    ) && !hasSherpaReady))
            val activeEngine = if (useDf3) {
                "DeepFilterNet3 48kHz"
            } else {
                sherpaEngine.activeEngineNameForOptions(options)
            }

            emit(
                EnhanceProgress(
                    stage = EnhanceStage.DENOISING,
                    fraction = 0.15f,
                    message = "Processing with $activeEngine…",
                    activeEngineName = activeEngine,
                    recordingId = recordingId,
                    targetPreset = preset
                )
            )
            coroutineContext.ensureActive()
            if (cancelRequested.get()) throw InterruptedException("Cancelled")

            val monoSamples = readWavAsMonoFloat(inputFile, header)
            val progressCb: (Float) -> Unit = { frac ->
                val scaled = 0.15f + frac * 0.65f
                val stage = if (frac < 0.65f) EnhanceStage.DENOISING else EnhanceStage.MASTERING
                val msg = when {
                    frac < 0.65f -> "1/3 Noise Removal…"
                    frac < 0.78f -> "2/3 Voice Isolation…"
                    else -> "3/3 Voice Clarity (-16 LUFS)…"
                }
                emit(
                    EnhanceProgress(
                        stage = stage,
                        fraction = scaled,
                        message = msg,
                        activeEngineName = activeEngine,
                        recordingId = recordingId,
                        targetPreset = preset
                    )
                )
            }
            val result = if (useDf3) {
                deepFilterNet3Engine!!.enhanceBufferWithOptions(
                    input = monoSamples,
                    sampleRateHz = header.sampleRateHz,
                    options = options,
                    onChunkProgress = progressCb
                )
            } else {
                sherpaEngine.enhanceBufferWithOptions(
                    input = monoSamples,
                    sampleRateHz = header.sampleRateHz,
                    options = options,
                    onChunkProgress = progressCb
                )
            }

            coroutineContext.ensureActive()
            if (cancelRequested.get()) throw InterruptedException("Cancelled")

            emit(
                EnhanceProgress(
                    stage = EnhanceStage.SAVING,
                    fraction = 0.88f,
                    message = "Saving clean copy…",
                    activeEngineName = result.engineName,
                    recordingId = recordingId,
                    targetPreset = preset
                )
            )

            writeMonoFloatToWavPcm16(tempFile, result.samples, header.sampleRateHz)
            atomicMove(tempFile, outputFile)

            val peaks = computePeaks(result.samples, PEAK_BARS)
            val durationMs = (result.samples.size.toLong() * 1000L) / header.sampleRateHz.coerceAtLeast(1)

            val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val variant = ProcessedVariant(
                id = UUID.randomUUID().toString(),
                recordingId = recordingId,
                preset = preset,
                filePath = outputFile.absolutePath,
                format = AudioFormat.WAV,
                sampleRateHz = header.sampleRateHz,
                channels = 1,
                durationMs = durationMs,
                fileSizeBytes = outputFile.length(),
                engineName = result.engineName,
                wetDryMix = wetDryMix,
                lufsIntegrated = result.lufsIntegrated,
                noiseReductionDb = result.noiseReductionDb,
                processingTimeMs = elapsedMs,
                peaks = peaks
            )

            emit(
                EnhanceProgress(
                    stage = EnhanceStage.COMPLETED,
                    fraction = 1f,
                    message = "Done · ${result.engineName}",
                    activeEngineName = result.engineName,
                    recordingId = recordingId,
                    targetPreset = preset,
                    resultVariant = variant
                )
            )
            Result.success(variant)
        } catch (e: Exception) {
            if (tempFile.exists()) tempFile.delete()
            val isCancelled = e is InterruptedException || cancelRequested.get()
            emit(
                EnhanceProgress(
                    stage = if (isCancelled) EnhanceStage.CANCELLED else EnhanceStage.FAILED,
                    fraction = 0f,
                    message = if (isCancelled) "Cancelled" else (e.message ?: "Enhancement failed"),
                    recordingId = recordingId,
                    targetPreset = preset,
                    errorMessage = if (isCancelled) null else (e.message ?: "Enhancement failed")
                )
            )
            Result.failure(e)
        }
    }

    private fun atomicMove(tempFile: File, targetFile: File) {
        if (targetFile.exists()) targetFile.delete()
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
    }

    private data class WavHeaderInfo(
        val sampleRateHz: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val dataOffset: Long,
        val dataSizeBytes: Long,
        val durationMs: Long
    )

    private fun readWavHeader(file: File): WavHeaderInfo {
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            if (len < 44L) throw IllegalArgumentException("WAV file too small: ${file.name}")

            val riffHeader = ByteArray(12)
            raf.readFully(riffHeader)
            val riff = String(riffHeader, 0, 4, Charsets.US_ASCII)
            val wave = String(riffHeader, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") {
                throw IllegalArgumentException("Unsupported audio container (expected RIFF/WAVE)")
            }

            var sampleRate = 48_000
            var channels = 1
            var bitsPerSample = 16
            var dataOffset = 44L
            var dataSize = (len - 44L).coerceAtLeast(0L)

            var pos = 12L
            val chunkHeader = ByteArray(8)
            while (pos + 8L <= len) {
                raf.seek(pos)
                raf.readFully(chunkHeader)
                val id = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(chunkHeader, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                val payloadPos = pos + 8L

                if (id == "fmt " && size >= 16L) {
                    val fmtBuf = ByteArray(16)
                    raf.seek(payloadPos)
                    raf.readFully(fmtBuf)
                    val bb = ByteBuffer.wrap(fmtBuf).order(ByteOrder.LITTLE_ENDIAN)
                    bb.short // audioFormat
                    channels = (bb.short.toInt() and 0xFFFF).coerceAtLeast(1)
                    sampleRate = bb.int.coerceIn(8_000, 192_000)
                    bb.int // byteRate
                    bb.short // blockAlign
                    bitsPerSample = (bb.short.toInt() and 0xFFFF).coerceAtLeast(8)
                } else if (id == "data") {
                    dataOffset = payloadPos
                    dataSize = min(size, len - payloadPos)
                    break
                }

                // Chunks are word-aligned (even byte boundary)
                pos = payloadPos + size + (size and 1L)
            }

            val bytesPerFrame = channels * (bitsPerSample / 8).coerceAtLeast(1)
            val frames = if (bytesPerFrame > 0) dataSize / bytesPerFrame else 0L
            val durationMs = if (sampleRate > 0) (frames * 1000L) / sampleRate else 0L

            return WavHeaderInfo(
                sampleRateHz = sampleRate,
                channels = channels,
                bitsPerSample = bitsPerSample,
                dataOffset = dataOffset,
                dataSizeBytes = dataSize,
                durationMs = durationMs
            )
        }
    }

    private fun readWavAsMonoFloat(file: File, header: WavHeaderInfo): FloatArray {
        val bytesPerSample = (header.bitsPerSample / 8).coerceAtLeast(1)
        val bytesPerFrame = header.channels * bytesPerSample
        val totalFrames = (header.dataSizeBytes / bytesPerFrame).toInt().coerceAtLeast(0)
        val out = FloatArray(totalFrames)
        val invChannels = 1f / header.channels.toFloat()

        BufferedInputStream(FileInputStream(file), 128 * 1024).use { bis ->
            var skipped = 0L
            while (skipped < header.dataOffset) {
                val s = bis.skip(header.dataOffset - skipped)
                if (s <= 0L) break
                skipped += s
            }
            val dis = DataInputStream(bis)
            val chunkBytes = ByteArray(65_536)
            var frameIdx = 0
            while (frameIdx < totalFrames) {
                val framesRemaining = totalFrames - frameIdx
                val framesToRead = min(framesRemaining, chunkBytes.size / bytesPerFrame)
                val bytesToRead = framesToRead * bytesPerFrame
                dis.readFully(chunkBytes, 0, bytesToRead)

                var b = 0
                for (f in 0 until framesToRead) {
                    var sum = 0f
                    for (c in 0 until header.channels) {
                        val s = if (header.bitsPerSample == 16) {
                            val lo = chunkBytes[b].toInt() and 0xFF
                            val hi = chunkBytes[b + 1].toInt()
                            ((hi shl 8) or lo).toShort().toFloat() / 32_768f
                        } else if (header.bitsPerSample == 24) {
                            val b0 = chunkBytes[b].toInt() and 0xFF
                            val b1 = chunkBytes[b + 1].toInt() and 0xFF
                            val b2 = chunkBytes[b + 2].toInt()
                            ((b2 shl 16) or (b1 shl 8) or b0).toFloat() / 8_388_608f
                        } else {
                            ((chunkBytes[b].toInt() and 0xFF) - 128).toFloat() / 128f
                        }
                        sum += s
                        b += bytesPerSample
                    }
                    out[frameIdx++] = (sum * invChannels).coerceIn(-1f, 1f)
                }
            }
        }
        return out
    }

    private fun writeMonoFloatToWavPcm16(file: File, samples: FloatArray, sampleRateHz: Int) {
        val dataSize = samples.size * 2
        val totalSize = 36 + dataSize
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // mono
            putInt(sampleRateHz)
            putInt(sampleRateHz * 2) // byte rate
            putShort(2) // block align
            putShort(16) // bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        FileOutputStream(file).use { fos ->
            BufferedOutputStream(fos, 128 * 1024).use { bos ->
                bos.write(header)
                val byteBuf = ByteArray(65_536)
                var idx = 0
                while (idx < samples.size) {
                    val count = min(samples.size - idx, byteBuf.size / 2)
                    var b = 0
                    for (i in 0 until count) {
                        val v = (samples[idx + i].coerceIn(-1f, 1f) * 32_767f).toInt().toShort()
                        byteBuf[b++] = (v.toInt() and 0xFF).toByte()
                        byteBuf[b++] = ((v.toInt() shr 8) and 0xFF).toByte()
                    }
                    bos.write(byteBuf, 0, count * 2)
                    idx += count
                }
                bos.flush()
                fos.fd.sync()
            }
        }
    }

    private fun extractPeaksFromWav(file: File, bars: Int): FloatArray = try {
        val header = readWavHeader(file)
        val mono = readWavAsMonoFloat(file, header)
        computePeaks(mono, bars)
    } catch (_: Throwable) {
        FloatArray(bars)
    }

    private fun computePeaks(samples: FloatArray, bars: Int): FloatArray {
        if (samples.isEmpty() || bars <= 0) return FloatArray(bars)
        val peaks = FloatArray(bars)
        val total = samples.size
        for (i in 0 until bars) {
            val start = (i.toLong() * total / bars).toInt()
            val end = max(start + 1, ((i + 1).toLong() * total / bars).toInt().coerceAtMost(total))
            var maxVal = 0f
            for (j in start until end) {
                val a = abs(samples[j])
                if (a > maxVal) maxVal = a
            }
            peaks[i] = maxVal.coerceIn(0f, 1f)
        }
        return peaks
    }

    companion object {
        private const val PEAK_BARS = 160
    }
}
