package com.stillvoice.app.model

enum class RecorderStatus {
    IDLE,
    RECORDING,
    PAUSED,
    SAVING,
    ERROR
}

data class RecorderState(
    val status: RecorderStatus = RecorderStatus.IDLE,
    val elapsedMs: Long = 0L,
    val rmsDbfs: Float = -96f,
    val peakDbfs: Float = -96f,
    val isClipping: Boolean = false,
    val liveWaveform: List<Float> = emptyList(),
    val markers: List<Marker> = emptyList(),
    val micGainDb: Float = 0f,
    val sampleRateHz: Int = 48_000,
    val channels: Int = 1,
    val liveMonitorEnabled: Boolean = false,
    val autoDenoiseEnabled: Boolean = false,
    val liveDenoiseEnabled: Boolean = false,
    val liveDenoiseActiveEngine: String = "",
    val liveDenoiseBypassed: Boolean = false,
    val lastSavedRecordingId: String? = null,
    val errorMessage: String? = null
)

enum class PlaybackStatus {
    IDLE,
    PLAYING,
    PAUSED,
    COMPLETED,
    ERROR
}

data class PlaybackState(
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    val recordingId: String? = null,
    val activePreset: EnhancePreset = EnhancePreset.ORIGINAL,
    val activeVariantId: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val skipSilenceEnabled: Boolean = false,
    val isPreviewingRange: Boolean = false,
    val previewStartMs: Long = 0L,
    val previewEndMs: Long = 0L,
    val errorMessage: String? = null
)

enum class EnhanceStage {
    IDLE,
    PREPARING,
    DENOISING,
    MASTERING,
    UPLOADING,
    PROCESSING_CLOUD,
    DOWNLOADING,
    SAVING,
    COMPLETED,
    CANCELLED,
    FAILED
}

data class EnhanceProgress(
    val stage: EnhanceStage = EnhanceStage.IDLE,
    val fraction: Float = 0f,
    val message: String = "",
    val activeEngineName: String = "",
    val recordingId: String? = null,
    val targetPreset: EnhancePreset? = null,
    val resultVariant: ProcessedVariant? = null,
    val errorMessage: String? = null
) {
    val isRunning: Boolean
        get() = stage in setOf(
            EnhanceStage.PREPARING,
            EnhanceStage.DENOISING,
            EnhanceStage.MASTERING,
            EnhanceStage.UPLOADING,
            EnhanceStage.PROCESSING_CLOUD,
            EnhanceStage.DOWNLOADING,
            EnhanceStage.SAVING
        )
}

enum class ModelDownloadState {
    NOT_DOWNLOADED,
    DOWNLOADING,
    VERIFYING,
    READY,
    ERROR,
    EXTERNAL_PLUGIN_INFO
}

data class ModelInfo(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val version: String,
    val license: String,
    val sampleRateHz: Int,
    val expectedSizeBytes: Long,
    val sha256: String? = null,
    val downloadUrl: String? = null,
    val localPath: String? = null,
    val state: ModelDownloadState = ModelDownloadState.NOT_DOWNLOADED,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val errorMessage: String? = null,
    val isOptionalPlugin: Boolean = false,
    val isDeveloperPlugin: Boolean = false
)

data class CloudHealthResult(
    val ok: Boolean,
    val message: String,
    val latencyMs: Long = 0L,
    val engineInfo: String = ""
)

data class CloudEnhanceMetadata(
    val engineName: String,
    val durationMs: Long = 0L,
    val lufsIntegrated: Float? = null
)

data class ExportResult(
    val success: Boolean,
    val savedUris: List<String> = emptyList(),
    val displayPaths: List<String> = emptyList(),
    val errorMessage: String? = null,
    val permissionRevoked: Boolean = false
)
