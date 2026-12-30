package com.stillvoice.app.model

/**
 * Supported export / storage audio formats.
 * Internal master recordings are always lossless PCM16 WAV (48 kHz preferred).
 */
enum class AudioFormat(
    val extension: String,
    val mimeType: String,
    val displayName: String
) {
    WAV("wav", "audio/wav", "WAV (Lossless)"),
    M4A("m4a", "audio/mp4", "M4A (AAC)")
}

enum class RecordingSource(val displayName: String) {
    RECORDED("Recorded"),
    IMPORTED("Imported")
}

/**
 * Non-destructive enhancement presets. Original master file is never overwritten.
 */
enum class EnhancePreset(
    val id: String,
    val displayName: String,
    val description: String,
    val isCloud: Boolean = false
) {
    ORIGINAL(
        id = "original",
        displayName = "Original",
        description = "Unprocessed master recording"
    ),
    NATURAL(
        id = "natural",
        displayName = "Natural",
        description = "Gentle noise reduction preserving room warmth"
    ),
    STRONG(
        id = "strong",
        displayName = "Strong",
        description = "Aggressive suppression for fans, hum, and street noise"
    ),
    PODCAST(
        id = "podcast",
        displayName = "Podcast",
        description = "Broadcast EQ, compression, de-esser & -16 LUFS mastering"
    ),
    STUDIO_CLOUD(
        id = "studio_cloud",
        displayName = "Studio Cloud",
        description = "Cloud studio polish for echo & tough rooms",
        isCloud = true
    );

    companion object {
        fun fromId(id: String?): EnhancePreset =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: NATURAL
    }
}

enum class NoiseReductionLevel(
    val id: String,
    val displayName: String,
    val description: String
) {
    OFF("off", "Off", "No denoising — keep original room sound"),
    NATURAL("natural", "Natural", "Gentle removal for hiss, AC, and light hum"),
    STRONG("strong", "Strong", "Deep cleanup for fans, traffic, and noisy rooms")
}

enum class VoiceClarityLevel(
    val id: String,
    val displayName: String,
    val description: String
) {
    OFF("off", "Off", "Pure original voice tone"),
    CLEAR("clear", "Clear", "Crisp vocal EQ, gentle dynamics & -16 LUFS"),
    WARM_STUDIO("warm_studio", "Warm", "Rich broadcast warmth, de-esser & -16 LUFS")
}

enum class VoiceIsolationLevel(
    val id: String,
    val displayName: String,
    val description: String,
    val floorDb: Float
) {
    OFF("off", "Off", "Keep natural room tone between words", 0f),
    QUIET("quiet", "Quiet", "Gentle studio floor between phrases (-30 dB)", -30f),
    SILENT_BOOTH("silent_booth", "Silent", "Quiet empty-room floor between words (-54 dB)", -54f)
}

enum class CloudProvider(
    val id: String,
    val displayName: String,
    val subtitle: String
) {
    MODAL("modal", "Modal GPU", "Self-hosted serverless GPU studio"),
    AI_COUSTICS("aicoustics", "ai-coustics", "Commercial studio API via your own key"),
    FREE_HF_SPACE("free_hf_space", "Free Cloud", "Zero-key public HuggingFace Space");

    companion object {
        fun fromId(id: String?): CloudProvider =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: MODAL
    }
}

enum class CloudModelMode(
    val id: String,
    val displayName: String,
    val summary: String,
    val estTimePerMin: String
) {
    RESEMBLE("resemble", "Resemble", "Best empty studio booth polish", "~15 s/min"),
    MOSSFORMER("mossformer", "MossFormer2", "Clean 48 kHz voice + optional dereverb", "~10 s/min"),
    DEEPFILTER("deepfilter", "DeepFilterNet3", "Ultra-cheap CPU denoising", "~4 s/min");

    companion object {
        fun fromId(id: String?): CloudModelMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: RESEMBLE
    }
}

enum class AiCousticsModel(
    val id: String,
    val displayName: String,
    val summary: String
) {
    QUAIL_VOICE_FOCUS("quail-voice-focus", "Quail Voice Focus", "Maximum voice focus & silence"),
    SPARROW("sparrow", "Sparrow", "Fast natural speech enhancement");

    companion object {
        fun fromId(id: String?): AiCousticsModel =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: QUAIL_VOICE_FOCUS
    }
}

data class EnhanceOptions(
    val noiseReduction: NoiseReductionLevel = NoiseReductionLevel.NATURAL,
    val isolation: VoiceIsolationLevel = VoiceIsolationLevel.QUIET,
    val voiceClarity: VoiceClarityLevel = VoiceClarityLevel.CLEAR,
    val dereverb: Boolean = false,
    val wetDryMix: Float = 1.0f,
    val useCloud: Boolean = false,
    val cloudProvider: CloudProvider = CloudProvider.MODAL,
    val cloudModelMode: String = "resemble",
    val preferredModelId: String = "auto",
    val isolationBackend: String = "ten_vad"
) {
    fun toPreset(): EnhancePreset = when {
        useCloud -> EnhancePreset.STUDIO_CLOUD
        voiceClarity != VoiceClarityLevel.OFF -> EnhancePreset.PODCAST
        noiseReduction == NoiseReductionLevel.STRONG -> EnhancePreset.STRONG
        noiseReduction == NoiseReductionLevel.NATURAL -> EnhancePreset.NATURAL
        isolation != VoiceIsolationLevel.OFF || dereverb -> EnhancePreset.NATURAL
        else -> EnhancePreset.ORIGINAL
    }
}

enum class SaveDestinationType {
    DEFAULT_PUBLIC,
    SAF_TREE
}

data class SaveDestination(
    val type: SaveDestinationType = SaveDestinationType.DEFAULT_PUBLIC,
    val treeUriString: String? = null,
    val displayPath: String = DEFAULT_PUBLIC_DISPLAY_PATH
) {
    companion object {
        const val DEFAULT_PUBLIC_RELATIVE_PATH = "Recordings/StillVoice"
        const val DEFAULT_PUBLIC_DISPLAY_PATH = "Recordings/StillVoice"
    }
}

enum class ExportTarget(val displayName: String) {
    ORIGINAL("Original"),
    CLEAN("Clean"),
    BOTH("Both")
}

enum class ThemeMode(val displayName: String) {
    DARK("Dark"),
    LIGHT("Light"),
    SYSTEM("System")
}

enum class SortOrder(val displayName: String) {
    DATE_DESC("Newest"),
    DATE_ASC("Oldest"),
    NAME_ASC("Name A–Z"),
    DURATION_DESC("Longest")
}

enum class LibraryFilter(val displayName: String) {
    ALL("All"),
    RECORDED("Recorded"),
    IMPORTED("Imported"),
    ENHANCED("Enhanced"),
    STARRED("Starred")
}

data class Marker(
    val id: String,
    val recordingId: String,
    val timestampMs: Long,
    val label: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class Folder(
    val id: String,
    val name: String,
    val colorHex: Long = 0xFFE6C275L,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class ProcessedVariant(
    val id: String,
    val recordingId: String,
    val preset: EnhancePreset,
    val filePath: String,
    val format: AudioFormat,
    val sampleRateHz: Int,
    val channels: Int,
    val durationMs: Long,
    val fileSizeBytes: Long,
    val engineName: String,
    val wetDryMix: Float = 1.0f,
    val lufsIntegrated: Float? = null,
    val noiseReductionDb: Float? = null,
    val processingTimeMs: Long? = null,
    val peaks: FloatArray = FloatArray(0),
    val createdAtMs: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProcessedVariant) return false
        return id == other.id &&
            recordingId == other.recordingId &&
            preset == other.preset &&
            filePath == other.filePath &&
            format == other.format &&
            sampleRateHz == other.sampleRateHz &&
            channels == other.channels &&
            durationMs == other.durationMs &&
            fileSizeBytes == other.fileSizeBytes &&
            engineName == other.engineName &&
            wetDryMix == other.wetDryMix &&
            lufsIntegrated == other.lufsIntegrated &&
            noiseReductionDb == other.noiseReductionDb &&
            processingTimeMs == other.processingTimeMs &&
            peaks.contentEquals(other.peaks) &&
            createdAtMs == other.createdAtMs
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + recordingId.hashCode()
        result = 31 * result + preset.hashCode()
        result = 31 * result + filePath.hashCode()
        result = 31 * result + format.hashCode()
        result = 31 * result + sampleRateHz
        result = 31 * result + channels
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + fileSizeBytes.hashCode()
        result = 31 * result + engineName.hashCode()
        result = 31 * result + wetDryMix.hashCode()
        result = 31 * result + (lufsIntegrated?.hashCode() ?: 0)
        result = 31 * result + (noiseReductionDb?.hashCode() ?: 0)
        result = 31 * result + (processingTimeMs?.hashCode() ?: 0)
        result = 31 * result + peaks.contentHashCode()
        result = 31 * result + createdAtMs.hashCode()
        return result
    }
}

data class Recording(
    val id: String,
    val title: String,
    val source: RecordingSource,
    val originalFilePath: String,
    val originalFileName: String,
    val format: AudioFormat = AudioFormat.WAV,
    val sampleRateHz: Int = 48_000,
    val channels: Int = 1,
    val durationMs: Long = 0L,
    val fileSizeBytes: Long = 0L,
    val folderId: String? = null,
    val tags: List<String> = emptyList(),
    val isStarred: Boolean = false,
    val isDeleted: Boolean = false,
    val deletedAtMs: Long? = null,
    val notes: String = "",
    val peaks: FloatArray = FloatArray(0),
    val variants: List<ProcessedVariant> = emptyList(),
    val markers: List<Marker> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val hasEnhancedVariant: Boolean
        get() = variants.any { it.preset != EnhancePreset.ORIGINAL }

    val latestVariant: ProcessedVariant?
        get() = variants.filter { it.preset != EnhancePreset.ORIGINAL }.maxByOrNull { it.createdAtMs }

    fun variantFor(preset: EnhancePreset): ProcessedVariant? =
        if (preset == EnhancePreset.ORIGINAL) null
        else variants.filter { it.preset == preset }.maxByOrNull { it.createdAtMs }

    fun filePathFor(preset: EnhancePreset): String =
        variantFor(preset)?.filePath ?: originalFilePath

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Recording) return false
        return id == other.id &&
            title == other.title &&
            source == other.source &&
            originalFilePath == other.originalFilePath &&
            originalFileName == other.originalFileName &&
            format == other.format &&
            sampleRateHz == other.sampleRateHz &&
            channels == other.channels &&
            durationMs == other.durationMs &&
            fileSizeBytes == other.fileSizeBytes &&
            folderId == other.folderId &&
            tags == other.tags &&
            isStarred == other.isStarred &&
            isDeleted == other.isDeleted &&
            deletedAtMs == other.deletedAtMs &&
            notes == other.notes &&
            peaks.contentEquals(other.peaks) &&
            variants == other.variants &&
            markers == other.markers &&
            createdAtMs == other.createdAtMs &&
            updatedAtMs == other.updatedAtMs
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + source.hashCode()
        result = 31 * result + originalFilePath.hashCode()
        result = 31 * result + originalFileName.hashCode()
        result = 31 * result + format.hashCode()
        result = 31 * result + sampleRateHz
        result = 31 * result + channels
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + fileSizeBytes.hashCode()
        result = 31 * result + (folderId?.hashCode() ?: 0)
        result = 31 * result + tags.hashCode()
        result = 31 * result + isStarred.hashCode()
        result = 31 * result + isDeleted.hashCode()
        result = 31 * result + (deletedAtMs?.hashCode() ?: 0)
        result = 31 * result + notes.hashCode()
        result = 31 * result + peaks.contentHashCode()
        result = 31 * result + variants.hashCode()
        result = 31 * result + markers.hashCode()
        result = 31 * result + createdAtMs.hashCode()
        result = 31 * result + updatedAtMs.hashCode()
        return result
    }
}

data class CloudConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val privacyConsentGranted: Boolean = false,
    val timeoutSeconds: Int = 120,
    val provider: CloudProvider = CloudProvider.MODAL,
    val cloudModelMode: String = "resemble",
    val aiCousticsLicenseKey: String = "",
    val aiCousticsModel: String = "quail-voice-focus"
) {
    val isModalConfigured: Boolean
        get() = baseUrl.isNotBlank() && apiKey.isNotBlank()

    val isAiCousticsConfigured: Boolean
        get() = aiCousticsLicenseKey.isNotBlank()

    val isConfigured: Boolean
        get() = when (provider) {
            CloudProvider.FREE_HF_SPACE -> true
            CloudProvider.AI_COUSTICS -> isAiCousticsConfigured && baseUrl.isNotBlank()
            CloudProvider.MODAL -> isModalConfigured
        }
}

data class AppSettings(
    val saveDestination: SaveDestination = SaveDestination(),
    val exportFormat: AudioFormat = AudioFormat.WAV,
    val sampleRateHz: Int = 48_000,
    val bitrateKbps: Int = 192,
    val channels: Int = 1,
    val micGainDb: Float = 0.0f,
    val autoDenoiseOnSave: Boolean = false,
    val defaultEnhancePreset: EnhancePreset = EnhancePreset.NATURAL,
    val defaultWetDryMix: Float = 1.0f,
    val liveMonitorDefault: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val autoEmptyTrashEnabled: Boolean = true,
    val autoEmptyTrashDays: Int = 30,
    val skipSilenceThresholdDb: Float = -42f,
    val activeDenoiserId: String = "dpdfnet2_48khz_hr",
    val liveDenoiserId: String = "dpdfnet_baseline_int8",
    val naturalModelId: String = "dpdfnet2_48khz_hr",
    val strongModelId: String = "dpdfnet2_48khz_hr",
    val isolationBackend: String = "ten_vad",
    val liveDenoiseOnRecord: Boolean = false,
    val defaultIsolationLevel: VoiceIsolationLevel = VoiceIsolationLevel.QUIET,
    val cloudConfig: CloudConfig = CloudConfig()
)
