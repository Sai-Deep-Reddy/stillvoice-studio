package com.stillvoice.app.ui.util

import com.stillvoice.app.model.AppSettings
import com.stillvoice.app.model.ModelDownloadState
import com.stillvoice.app.model.ModelInfo
import com.stillvoice.app.model.VoiceIsolationLevel

/**
 * Single source of truth for honest, verified model labels, readiness checks,
 * and measured Vivo V2315 (Dimensity 6020, 4 GB RAM) speeds across Record, Settings, and Enhance.
 */
object ModelLabels {

    fun shortName(id: String): String = when (id) {
        "dpdfnet2_48khz_hr" -> "DPDFNet-2 48k"
        "dpdfnet2_16k", "dpdfnet2" -> "DPDFNet-2 Fast"
        "deepfilternet3_onnx" -> "DeepFilter3"
        "dpdfnet_baseline_int8" -> "DPDFNet INT8"
        "dpdfnet8_48khz_hr" -> "DPDFNet-8"
        "gtcrn_simple" -> "GTCRN Live"
        "builtin_dsp" -> "Built-in DSP"
        "auto" -> "Auto"
        else -> id
    }

    fun compactChipName(id: String): String = when (id) {
        "dpdfnet2_48khz_hr" -> "DPDF-2 48k"
        "dpdfnet2_16k", "dpdfnet2" -> "DPDF-2 16k"
        "deepfilternet3_onnx" -> "DF3"
        "dpdfnet_baseline_int8" -> "INT8"
        "dpdfnet8_48khz_hr" -> "DPDF-8"
        "gtcrn_simple" -> "GTCRN"
        "builtin_dsp" -> "DSP"
        "auto" -> "Auto"
        else -> id.take(10)
    }

    fun isModelReady(id: String, models: List<ModelInfo>): Boolean {
        if (id == "builtin_dsp" || id == "rms_gate") return true
        val normalized = if (id == "dpdfnet2") "dpdfnet2_16k" else id
        if (normalized == "auto") {
            return models.any {
                it.state == ModelDownloadState.READY &&
                    it.id != "ten_vad_int8" &&
                    it.id != "silero_vad_int8"
            }
        }
        return models.firstOrNull { it.id == normalized }?.state == ModelDownloadState.READY
    }

    /**
     * Returns `(displayLabel, isFallback)` for the EXACT engine that will run during Live Denoise.
     * Matches `StillVoiceApp.liveDenoiserFactory` + `ModelManager.getBestFastDenoiserInfo`.
     */
    fun resolveLiveEngine(liveDenoiserId: String, models: List<ModelInfo>): Pair<String, Boolean> {
        if (liveDenoiserId == "builtin_dsp") return "Built-in DSP" to false
        val normalized = if (liveDenoiserId == "dpdfnet2") "dpdfnet2_16k" else liveDenoiserId
        if (models.isEmpty() || isModelReady(normalized, models)) {
            return shortName(normalized) to false
        }
        // Fallback chain matches ModelManager.getBestFastDenoiserInfo order
        val fallbackOrder = listOf("dpdfnet_baseline_int8", "dpdfnet2_16k", "gtcrn_simple")
        for (candidate in fallbackOrder) {
            if (isModelReady(candidate, models)) {
                return "${shortName(candidate)} (fallback)" to true
            }
        }
        return "Built-in DSP (fallback)" to true
    }

    /**
     * Returns `(displayLabel, isFallback)` for the EXACT engine that will run during Offline Enhance.
     */
    fun resolveOfflineEngine(
        offlineId: String,
        models: List<ModelInfo>,
    ): Pair<String, Boolean> {
        if (offlineId == "builtin_dsp") return "Built-in DSP" to false
        val normalized = if (offlineId == "dpdfnet2") "dpdfnet2_16k" else offlineId
        if (normalized == "auto") {
            return if (models.isEmpty() || isModelReady("auto", models)) {
                "Auto (DPDF-2 ≤90s · DF3 >90s)" to false
            } else {
                "Built-in DSP (fallback)" to true
            }
        }
        if (models.isEmpty() || isModelReady(normalized, models)) {
            return shortName(normalized) to false
        }
        return "Built-in DSP (fallback)" to true
    }

    /**
     * Returns `(vadLabel, isRequestedReady)` matching `ModelManager.getReadyVadModelPath`.
     */
    fun resolveVadBackend(
        requestedBackend: String,
        models: List<ModelInfo>,
    ): Pair<String, Boolean> {
        if (requestedBackend == "rms_gate") return "RMS Gate" to true
        if (models.isEmpty()) {
            return when (requestedBackend) {
                "silero_vad" -> "Silero VAD" to true
                else -> "TEN VAD" to true
            }
        }
        val tenReady = isModelReady("ten_vad_int8", models)
        val sileroReady = isModelReady("silero_vad_int8", models)
        return when (requestedBackend) {
            "silero_vad" -> when {
                sileroReady -> "Silero VAD" to true
                tenReady -> "TEN VAD (Silero missing)" to false
                else -> "RMS Gate (VAD missing)" to false
            }
            else -> when {
                tenReady -> "TEN VAD" to true
                sileroReady -> "Silero VAD (TEN missing)" to false
                else -> "RMS Gate (VAD missing)" to false
            }
        }
    }

    /**
     * Exact dynamic subtitle for 3-Stage Auto-Clean matching `MainViewModel.stopAndSaveRecording`.
     */
    fun autoCleanSummary(settings: AppSettings, models: List<ModelInfo>): String {
        val modelId = if (settings.activeDenoiserId == "auto") {
            settings.naturalModelId
        } else {
            settings.activeDenoiserId
        }
        val (engineName, _) = resolveOfflineEngine(modelId, models)
        val (vadName, _) = resolveVadBackend(settings.isolationBackend, models)
        val effectiveIso = settings.defaultIsolationLevel.takeIf { it != VoiceIsolationLevel.OFF }
            ?: VoiceIsolationLevel.QUIET
        val isoLabel = if (effectiveIso == VoiceIsolationLevel.SILENT_BOOTH) "Silent (-54 dB)" else "Quiet (-30 dB)"
        return "$engineName + $vadName $isoLabel + Clear (-16 LUFS)"
    }

    fun liveEngineGuide(id: String): String = when (id) {
        "dpdfnet_baseline_int8" -> "0.27× RT (3.7× faster than live) · +21.9 dB drop · Safe for 10–60 min takes"
        "deepfilternet3_onnx" -> "~0.26× RT · Full-band 48 kHz live cleanup · Good for long takes"
        "dpdfnet2_16k", "dpdfnet2" -> "~1.50× RT live (0.53× RT offline) · +3.8 dB better on reverb · Drains after stop on long takes"
        "gtcrn_simple" -> "~0.10× RT · Ultra-light 535 KB live fallback for low battery"
        "builtin_dsp" -> "<0.05× RT · Instant zero-download spectral denoiser"
        else -> "Select a live-safe model below"
    }

    fun offlineEngineGuide(id: String): String = when (id) {
        "dpdfnet2_48khz_hr" -> "Best HD 48 kHz (+41.8 dB 3-step) · ~47 s/min (~0.78× RT · offline only)"
        "deepfilternet3_onnx" -> "Fast full-band 48 kHz · ~16 s/min (~0.26× RT · live & offline)"
        "dpdfnet2_16k", "dpdfnet2" -> "16 kHz (+3.8 dB vs INT8 on reverb) · ~32 s/min offline (~0.53× RT)"
        "dpdfnet_baseline_int8" -> "Compact 2.9 MB 16 kHz · ~16 s/min (~0.27× RT · best live)"
        "dpdfnet8_48khz_hr" -> "Heaviest 48 kHz denoiser · ~110 s/min (~1.8× RT · offline only)"
        "gtcrn_simple" -> "Ultra-light 535 KB · ~6 s/min (~0.10× RT)"
        "builtin_dsp" -> "Zero-download spectral cleanup · <3 s/min"
        else -> "Uses DPDFNet-2 48k (≤90s) or DeepFilterNet3 (>90s)"
    }

    fun modelWhenAndTime(id: String): String = when (id) {
        "dpdfnet2_48khz_hr" -> "Offline only · Best HD 48 kHz (+41.8 dB 3-step) · ~47 s/min (~0.78× RT)"
        "dpdfnet_baseline_int8" -> "Best live · 10–60 min safe (+21.9 dB drop) · ~16 s/min (~0.27× RT)"
        "deepfilternet3_onnx" -> "Live & offline · Fast 48 kHz for long clips · ~16 s/min (~0.26× RT)"
        "dpdfnet2_16k" -> "Offline fast / short live · +3.8 dB reverb · 0.53× RT off (~1.50× RT live)"
        "dpdfnet8_48khz_hr" -> "Offline only · Heaviest 48 kHz denoiser · ~110 s/min (~1.8× RT)"
        "gtcrn_simple" -> "Live lite · 535 KB low-power fallback · ~6 s/min (~0.10× RT)"
        "ten_vad_int8" -> "16 ms neural pause gate (Quiet/Silent) · <0.5 s/min"
        "silero_vad_int8" -> "32 ms neural pause gate (Quiet/Silent) · <1 s/min"
        else -> ""
    }

    fun roleTag(model: ModelInfo): String = when (model.id.lowercase()) {
        "dpdfnet2_48khz_hr" -> "OFFLINE HD"
        "dpdfnet_baseline_int8" -> "BEST LIVE"
        "deepfilternet3_onnx" -> "FAST 48k"
        "dpdfnet2_16k" -> "FAST OFF"
        "dpdfnet8_48khz_hr" -> "OFFLINE ONLY"
        "gtcrn_simple" -> "LIVE LITE"
        "ten_vad_int8" -> "FAST VAD"
        "silero_vad_int8" -> "VAD"
        else -> if (model.state == ModelDownloadState.EXTERNAL_PLUGIN_INFO) "OPTIONAL" else "OFFLINE"
    }
}
