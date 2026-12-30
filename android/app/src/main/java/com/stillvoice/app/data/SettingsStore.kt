package com.stillvoice.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.stillvoice.app.model.AppSettings
import com.stillvoice.app.model.AudioFormat
import com.stillvoice.app.model.CloudConfig
import com.stillvoice.app.model.CloudProvider
import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.SaveDestination
import com.stillvoice.app.model.SaveDestinationType
import com.stillvoice.app.model.ThemeMode
import com.stillvoice.app.model.VoiceIsolationLevel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.stillVoiceDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "stillvoice_settings"
)

/**
 * Preferences DataStore persistence for user recording, storage, enhancement,
 * theme, and optional cloud configuration settings.
 */
class SettingsStore(private val context: Context) {

    private object Keys {
        val SAVE_DEST_TYPE = stringPreferencesKey("save_dest_type")
        val SAVE_DEST_URI = stringPreferencesKey("save_dest_uri")
        val SAVE_DEST_DISPLAY = stringPreferencesKey("save_dest_display")
        val EXPORT_FORMAT = stringPreferencesKey("export_format")
        val SAMPLE_RATE_HZ = intPreferencesKey("sample_rate_hz")
        val BITRATE_KBPS = intPreferencesKey("bitrate_kbps")
        val CHANNELS = intPreferencesKey("channels")
        val MIC_GAIN_DB = floatPreferencesKey("mic_gain_db")
        val AUTO_DENOISE_ON_SAVE = booleanPreferencesKey("auto_denoise_on_save")
        val DEFAULT_ENHANCE_PRESET = stringPreferencesKey("default_enhance_preset")
        val DEFAULT_WET_DRY_MIX = floatPreferencesKey("default_wet_dry_mix")
        val LIVE_MONITOR_DEFAULT = booleanPreferencesKey("live_monitor_default")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val AUTO_EMPTY_TRASH_ENABLED = booleanPreferencesKey("auto_empty_trash_enabled")
        val AUTO_EMPTY_TRASH_DAYS = intPreferencesKey("auto_empty_trash_days")
        val SKIP_SILENCE_THRESHOLD_DB = floatPreferencesKey("skip_silence_threshold_db")
        val ACTIVE_DENOISER_ID = stringPreferencesKey("active_denoiser_id")
        val LIVE_DENOISER_ID = stringPreferencesKey("live_denoiser_id")
        val NATURAL_MODEL_ID = stringPreferencesKey("natural_model_id")
        val STRONG_MODEL_ID = stringPreferencesKey("strong_model_id")
        val ISOLATION_BACKEND = stringPreferencesKey("isolation_backend")
        val LIVE_DENOISE_ON_RECORD = booleanPreferencesKey("live_denoise_on_record")
        val DEFAULT_ISOLATION_LEVEL = stringPreferencesKey("default_isolation_level")
        val CLOUD_BASE_URL = stringPreferencesKey("cloud_base_url")
        val CLOUD_API_KEY = stringPreferencesKey("cloud_api_key")
        val CLOUD_PRIVACY_CONSENT = booleanPreferencesKey("cloud_privacy_consent")
        val CLOUD_PROVIDER = stringPreferencesKey("cloud_provider")
        val CLOUD_MODEL_MODE = stringPreferencesKey("cloud_model_mode")
        val AI_COUSTICS_LICENSE_KEY = stringPreferencesKey("ai_coustics_license_key")
        val AI_COUSTICS_MODEL = stringPreferencesKey("ai_coustics_model")
    }

    val settings: Flow<AppSettings> = context.stillVoiceDataStore.data
        .catch { e ->
            if (e is IOException) emit(androidx.datastore.preferences.core.emptyPreferences())
            else throw e
        }
        .map { p -> mapPreferences(p) }

    suspend fun current(): AppSettings = settings.first()

    suspend fun updateSaveDestination(dest: SaveDestination) {
        context.stillVoiceDataStore.edit { p ->
            p[Keys.SAVE_DEST_TYPE] = dest.type.name
            if (dest.treeUriString != null) p[Keys.SAVE_DEST_URI] = dest.treeUriString
            else p.remove(Keys.SAVE_DEST_URI)
            p[Keys.SAVE_DEST_DISPLAY] = dest.displayPath
        }
    }

    suspend fun resetSaveDestinationToDefault() {
        updateSaveDestination(SaveDestination())
    }

    suspend fun updateExportFormat(format: AudioFormat) {
        context.stillVoiceDataStore.edit { it[Keys.EXPORT_FORMAT] = format.name }
    }

    suspend fun updateSampleRate(sampleRateHz: Int) {
        val safe = if (sampleRateHz == 44_100) 44_100 else 48_000
        context.stillVoiceDataStore.edit { it[Keys.SAMPLE_RATE_HZ] = safe }
    }

    suspend fun updateBitrate(bitrateKbps: Int) {
        val safe = when {
            bitrateKbps <= 128 -> 128
            bitrateKbps <= 192 -> 192
            else -> 256
        }
        context.stillVoiceDataStore.edit { it[Keys.BITRATE_KBPS] = safe }
    }

    suspend fun updateChannels(channels: Int) {
        context.stillVoiceDataStore.edit { it[Keys.CHANNELS] = channels.coerceIn(1, 2) }
    }

    suspend fun updateMicGainDb(gainDb: Float) {
        context.stillVoiceDataStore.edit { it[Keys.MIC_GAIN_DB] = gainDb.coerceIn(-12f, 24f) }
    }

    suspend fun updateAutoDenoise(enabled: Boolean) {
        context.stillVoiceDataStore.edit { it[Keys.AUTO_DENOISE_ON_SAVE] = enabled }
    }

    suspend fun updateDefaultPreset(preset: EnhancePreset) {
        context.stillVoiceDataStore.edit { it[Keys.DEFAULT_ENHANCE_PRESET] = preset.id }
    }

    suspend fun updateDefaultWetDryMix(mix: Float) {
        context.stillVoiceDataStore.edit { it[Keys.DEFAULT_WET_DRY_MIX] = mix.coerceIn(0f, 1f) }
    }

    suspend fun updateLiveMonitorDefault(enabled: Boolean) {
        context.stillVoiceDataStore.edit { it[Keys.LIVE_MONITOR_DEFAULT] = enabled }
    }

    suspend fun updateThemeMode(mode: ThemeMode) {
        context.stillVoiceDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun updateAutoEmptyTrash(enabled: Boolean) {
        context.stillVoiceDataStore.edit { it[Keys.AUTO_EMPTY_TRASH_ENABLED] = enabled }
    }

    suspend fun updateSkipSilenceThresholdDb(thresholdDb: Float) {
        context.stillVoiceDataStore.edit {
            it[Keys.SKIP_SILENCE_THRESHOLD_DB] = thresholdDb.coerceIn(-60f, -20f)
        }
    }

    suspend fun updateActiveDenoiserId(id: String) {
        val allowed = setOf(
            "auto",
            "fast",
            "hd_48k",
            "deepfilternet3_onnx",
            "dpdfnet8_48khz_hr",
            "dpdfnet2_48khz_hr",
            "dpdfnet2_16k",
            "dpdfnet2",
            "dpdfnet4_16k",
            "dpdfnet4",
            "dpdfnet_baseline_int8",
            "gtcrn_simple",
            "fastenhancer_s",
            "builtin_dsp"
        )
        val safe = id.trim().lowercase().takeIf { it in allowed } ?: "dpdfnet2_48khz_hr"
        context.stillVoiceDataStore.edit { it[Keys.ACTIVE_DENOISER_ID] = safe }
    }

    suspend fun updateLiveDenoiserId(id: String) {
        val allowedLive = setOf(
            "dpdfnet_baseline_int8",
            "deepfilternet3_onnx",
            "dpdfnet2_16k",
            "dpdfnet2",
            "gtcrn_simple",
            "builtin_dsp"
        )
        val normalized = if (id.trim().lowercase() == "dpdfnet2") "dpdfnet2_16k" else id.trim().lowercase()
        val safe = normalized.takeIf { it in allowedLive } ?: "dpdfnet_baseline_int8"
        context.stillVoiceDataStore.edit { it[Keys.LIVE_DENOISER_ID] = safe }
    }

    /**
     * Resets all audio quality, model pairing, isolation, and recording defaults back to the
     * verified best-output settings (preserving user's Cloud API keys, Save Folder, and Theme).
     */
    suspend fun resetToBestDefaults() {
        context.stillVoiceDataStore.edit { p ->
            p[Keys.EXPORT_FORMAT] = AudioFormat.WAV.name
            p[Keys.SAMPLE_RATE_HZ] = 48_000
            p[Keys.BITRATE_KBPS] = 192
            p[Keys.CHANNELS] = 1
            p[Keys.MIC_GAIN_DB] = 0.0f
            p[Keys.LIVE_DENOISE_ON_RECORD] = true
            p[Keys.AUTO_DENOISE_ON_SAVE] = false
            p[Keys.LIVE_MONITOR_DEFAULT] = false
            p[Keys.DEFAULT_ENHANCE_PRESET] = EnhancePreset.NATURAL.id
            p[Keys.DEFAULT_WET_DRY_MIX] = 1.0f
            p[Keys.ACTIVE_DENOISER_ID] = "dpdfnet2_48khz_hr"
            p[Keys.LIVE_DENOISER_ID] = "dpdfnet_baseline_int8"
            p[Keys.NATURAL_MODEL_ID] = "dpdfnet2_48khz_hr"
            p[Keys.STRONG_MODEL_ID] = "dpdfnet2_48khz_hr"
            p[Keys.ISOLATION_BACKEND] = "ten_vad"
            p[Keys.DEFAULT_ISOLATION_LEVEL] = VoiceIsolationLevel.QUIET.id
            p[Keys.SKIP_SILENCE_THRESHOLD_DB] = -42f
            p[Keys.AUTO_EMPTY_TRASH_ENABLED] = true
        }
    }

    suspend fun updateNaturalModelId(id: String) {
        val safe = sanitizeModelId(id)
        context.stillVoiceDataStore.edit { it[Keys.NATURAL_MODEL_ID] = safe }
    }

    suspend fun updateStrongModelId(id: String) {
        val safe = sanitizeModelId(id)
        context.stillVoiceDataStore.edit { it[Keys.STRONG_MODEL_ID] = safe }
    }

    suspend fun updateIsolationBackend(id: String) {
        val allowed = setOf("ten_vad", "silero_vad", "rms_gate", "auto")
        val safe = id.trim().lowercase().takeIf { it in allowed } ?: "ten_vad"
        context.stillVoiceDataStore.edit { it[Keys.ISOLATION_BACKEND] = safe }
    }

    private fun sanitizeModelId(id: String): String {
        val allowed = setOf(
            "auto",
            "deepfilternet3_onnx",
            "dpdfnet2_48khz_hr",
            "dpdfnet2_16k",
            "dpdfnet2",
            "dpdfnet4_16k",
            "dpdfnet4",
            "dpdfnet8_48khz_hr",
            "dpdfnet_baseline_int8",
            "gtcrn_simple",
            "fastenhancer_s",
            "builtin_dsp"
        )
        return id.trim().lowercase().takeIf { it in allowed } ?: "dpdfnet2_48khz_hr"
    }

    suspend fun updateLiveDenoiseOnRecord(enabled: Boolean) {
        context.stillVoiceDataStore.edit { it[Keys.LIVE_DENOISE_ON_RECORD] = enabled }
    }

    suspend fun updateDefaultIsolationLevel(level: VoiceIsolationLevel) {
        context.stillVoiceDataStore.edit { it[Keys.DEFAULT_ISOLATION_LEVEL] = level.id }
    }

    suspend fun updateCloudConfig(config: CloudConfig) {
        context.stillVoiceDataStore.edit { p ->
            p[Keys.CLOUD_BASE_URL] = config.baseUrl.trim()
            p[Keys.CLOUD_API_KEY] = config.apiKey.trim()
            p[Keys.CLOUD_PRIVACY_CONSENT] = config.privacyConsentGranted
            p[Keys.CLOUD_PROVIDER] = config.provider.id
            p[Keys.CLOUD_MODEL_MODE] = config.cloudModelMode.trim().ifBlank { "resemble" }
            p[Keys.AI_COUSTICS_LICENSE_KEY] = config.aiCousticsLicenseKey.trim()
            p[Keys.AI_COUSTICS_MODEL] = config.aiCousticsModel.trim().ifBlank { "quail-voice-focus" }
        }
    }

    private fun mapPreferences(p: Preferences): AppSettings {
        val destType = runCatching {
            SaveDestinationType.valueOf(p[Keys.SAVE_DEST_TYPE] ?: SaveDestinationType.DEFAULT_PUBLIC.name)
        }.getOrDefault(SaveDestinationType.DEFAULT_PUBLIC)

        val saveDest = SaveDestination(
            type = destType,
            treeUriString = p[Keys.SAVE_DEST_URI],
            displayPath = p[Keys.SAVE_DEST_DISPLAY] ?: SaveDestination.DEFAULT_PUBLIC_DISPLAY_PATH
        )

        return AppSettings(
            saveDestination = saveDest,
            exportFormat = runCatching {
                AudioFormat.valueOf(p[Keys.EXPORT_FORMAT] ?: AudioFormat.WAV.name)
            }.getOrDefault(AudioFormat.WAV),
            sampleRateHz = p[Keys.SAMPLE_RATE_HZ] ?: 48_000,
            bitrateKbps = p[Keys.BITRATE_KBPS] ?: 192,
            channels = (p[Keys.CHANNELS] ?: 1).coerceIn(1, 2),
            micGainDb = (p[Keys.MIC_GAIN_DB] ?: 0.0f).coerceIn(-12f, 24f),
            autoDenoiseOnSave = p[Keys.AUTO_DENOISE_ON_SAVE] ?: false,
            defaultEnhancePreset = EnhancePreset.fromId(p[Keys.DEFAULT_ENHANCE_PRESET]),
            defaultWetDryMix = (p[Keys.DEFAULT_WET_DRY_MIX] ?: 1.0f).coerceIn(0f, 1f),
            liveMonitorDefault = p[Keys.LIVE_MONITOR_DEFAULT] ?: false,
            themeMode = runCatching {
                ThemeMode.valueOf(p[Keys.THEME_MODE] ?: ThemeMode.DARK.name)
            }.getOrDefault(ThemeMode.DARK),
            autoEmptyTrashEnabled = p[Keys.AUTO_EMPTY_TRASH_ENABLED] ?: true,
            autoEmptyTrashDays = p[Keys.AUTO_EMPTY_TRASH_DAYS] ?: 30,
            skipSilenceThresholdDb = p[Keys.SKIP_SILENCE_THRESHOLD_DB] ?: -42f,
            activeDenoiserId = p[Keys.ACTIVE_DENOISER_ID] ?: "dpdfnet2_48khz_hr",
            liveDenoiserId = p[Keys.LIVE_DENOISER_ID]?.let {
                if (it == "dpdfnet2") "dpdfnet2_16k" else it
            }?.takeIf {
                it in setOf(
                    "dpdfnet_baseline_int8",
                    "deepfilternet3_onnx",
                    "dpdfnet2_16k",
                    "gtcrn_simple",
                    "builtin_dsp"
                )
            } ?: "dpdfnet_baseline_int8",
            naturalModelId = p[Keys.NATURAL_MODEL_ID] ?: "dpdfnet2_48khz_hr",
            strongModelId = p[Keys.STRONG_MODEL_ID] ?: "dpdfnet2_48khz_hr",
            isolationBackend = p[Keys.ISOLATION_BACKEND]?.takeIf {
                it in setOf("ten_vad", "silero_vad", "rms_gate", "auto")
            } ?: "ten_vad",
            liveDenoiseOnRecord = p[Keys.LIVE_DENOISE_ON_RECORD] ?: false,
            defaultIsolationLevel = VoiceIsolationLevel.entries.firstOrNull {
                it.id.equals(p[Keys.DEFAULT_ISOLATION_LEVEL], ignoreCase = true)
            } ?: VoiceIsolationLevel.QUIET,
            cloudConfig = CloudConfig(
                baseUrl = p[Keys.CLOUD_BASE_URL].orEmpty(),
                apiKey = p[Keys.CLOUD_API_KEY].orEmpty(),
                privacyConsentGranted = p[Keys.CLOUD_PRIVACY_CONSENT] ?: false,
                provider = CloudProvider.fromId(p[Keys.CLOUD_PROVIDER]),
                cloudModelMode = p[Keys.CLOUD_MODEL_MODE]?.takeIf { it.isNotBlank() } ?: "resemble",
                aiCousticsLicenseKey = p[Keys.AI_COUSTICS_LICENSE_KEY].orEmpty(),
                aiCousticsModel = p[Keys.AI_COUSTICS_MODEL]?.takeIf { it.isNotBlank() } ?: "quail-voice-focus"
            )
        )
    }
}
