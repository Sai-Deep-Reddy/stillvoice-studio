package com.stillvoice.app.model

import kotlinx.coroutines.flow.StateFlow
import java.io.File

data class DspProcessResult(
    val samples: FloatArray,
    val lufsIntegrated: Float? = null,
    val engineName: String,
    val noiseReductionDb: Float? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DspProcessResult) return false
        return samples.contentEquals(other.samples) &&
            lufsIntegrated == other.lufsIntegrated &&
            engineName == other.engineName &&
            noiseReductionDb == other.noiseReductionDb
    }

    override fun hashCode(): Int {
        var result = samples.contentHashCode()
        result = 31 * result + (lufsIntegrated?.hashCode() ?: 0)
        result = 31 * result + engineName.hashCode()
        result = 31 * result + (noiseReductionDb?.hashCode() ?: 0)
        return result
    }
}

/**
 * Contract for real-time and offline audio DSP / noise reduction engines.
 * [processFrame] MUST be allocation-free and safe for real-time AudioTrack monitoring.
 */
interface AudioDspContract {
    val engineName: String

    /** Clears internal filter/STFT state between streams or recordings. */
    fun reset()

    /** Processes [count] mono float samples in [-1f, 1f] in place. */
    fun processFrame(
        samples: FloatArray,
        count: Int,
        sampleRateHz: Int,
        preset: EnhancePreset,
        wetDryMix: Float = 1.0f
    )

    /** Processes an entire mono buffer offline and returns processed samples + measured LUFS. */
    fun processBuffer(
        input: FloatArray,
        sampleRateHz: Int,
        preset: EnhancePreset,
        wetDryMix: Float = 1.0f
    ): DspProcessResult
}

/**
 * Contract for end-to-end enhancement orchestration across local DSP, on-device AI, and cloud.
 */
interface EnhanceEngineContract {
    val progress: StateFlow<EnhanceProgress>

    suspend fun enhanceRecording(
        recording: Recording,
        preset: EnhancePreset,
        wetDryMix: Float = 1.0f,
        cloudConfig: CloudConfig? = null,
        onProgress: ((EnhanceProgress) -> Unit)? = null
    ): Result<ProcessedVariant>

    suspend fun enhanceFile(
        inputWavPath: String,
        outputWavPath: String,
        recordingId: String,
        preset: EnhancePreset,
        wetDryMix: Float = 1.0f,
        cloudConfig: CloudConfig? = null,
        onProgress: ((EnhanceProgress) -> Unit)? = null
    ): Result<ProcessedVariant>

    suspend fun enhanceWithOptions(
        recording: Recording,
        options: EnhanceOptions,
        cloudConfig: CloudConfig? = null,
        onProgress: ((EnhanceProgress) -> Unit)? = null
    ): Result<ProcessedVariant> = enhanceRecording(
        recording = recording,
        preset = options.toPreset(),
        wetDryMix = options.wetDryMix,
        cloudConfig = cloudConfig,
        onProgress = onProgress
    )

    fun cancelCurrent()

    fun resetProgress()
}

/**
 * Contract for downloading, verifying, listing, and deleting optional on-device AI models.
 */
interface ModelManagerContract {
    val models: StateFlow<List<ModelInfo>>

    suspend fun downloadModel(modelId: String): Result<ModelInfo>

    suspend fun deleteModel(modelId: String): Result<Unit>

    fun getReadyModelPath(modelId: String? = null): String?

    fun isRuntimeAvailable(): Boolean = false

    fun refreshModels()
}

/**
 * Contract for optional remote GPU "Studio Cloud" enhancement endpoints.
 */
interface CloudClientContract {
    suspend fun checkHealth(config: CloudConfig): CloudHealthResult

    suspend fun enhanceAudio(
        inputFile: File,
        outputFile: File,
        config: CloudConfig,
        onProgress: ((fraction: Float, message: String) -> Unit)? = null
    ): Result<CloudEnhanceMetadata>

    fun cancel()
}

/**
 * Stateful streaming denoiser session used on a dedicated worker thread during live recording.
 * Implementations are guaranteed to be invoked single-threaded by the live denoise worker.
 */
interface LiveDenoiserSession {
    val engineName: String

    fun processChunk(input: FloatArray, count: Int, sampleRateHz: Int): FloatArray

    /** Flushes any buffered tail samples when live recording stops. */
    fun flush(): FloatArray = FloatArray(0)

    fun reset()

    fun release()
}
