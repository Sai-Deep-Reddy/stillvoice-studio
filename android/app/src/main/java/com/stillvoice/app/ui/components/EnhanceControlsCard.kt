package com.stillvoice.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stillvoice.app.model.CloudProvider
import com.stillvoice.app.model.EnhanceOptions
import com.stillvoice.app.model.NoiseReductionLevel
import com.stillvoice.app.model.ProcessedVariant
import com.stillvoice.app.model.VoiceClarityLevel
import com.stillvoice.app.model.VoiceIsolationLevel
import com.stillvoice.app.ui.theme.MonoMicro
import com.stillvoice.app.ui.theme.StillVoiceTheme
import java.util.Locale

private enum class EngineChoice(
    val label: String,
    val recommendation: String,
    val modelId: String,
    val isCloud: Boolean = false,
    val cloudProvider: CloudProvider = CloudProvider.MODAL,
) {
    AUTO(
        label = "Auto",
        recommendation = "DPDFNet-2 48k (≤90s) · DeepFilter3 (>90s) · exact offline switch",
        modelId = "auto",
    ),
    DPDFNET_2(
        label = "DPDFNet-2 HD",
        recommendation = "Best offline HD 48 kHz (+41.8 dB 3-step) · ~47 s/min (~0.78× RT · offline only)",
        modelId = "dpdfnet2_48khz_hr",
    ),
    DPDFNET_2_FAST(
        label = "DPDFNet-2 Fast",
        recommendation = "16 kHz (+3.8 dB vs INT8 on reverb) · ~32 s/min offline (~0.53× RT)",
        modelId = "dpdfnet2_16k",
    ),
    DEEPFILTER_3(
        label = "DeepFilter3",
        recommendation = "Fast full-band 48 kHz & long clips · ~16 s/min (~0.26× RT)",
        modelId = "deepfilternet3_onnx",
    ),
    DPDFNET_INT8(
        label = "INT8",
        recommendation = "Compact 2.9 MB 16 kHz · ~16 s/min (~0.27× RT · best live)",
        modelId = "dpdfnet_baseline_int8",
    ),
    GTCRN(
        label = "GTCRN",
        recommendation = "Ultra-light 535 KB fallback · ~6 s/min (~0.10× RT)",
        modelId = "gtcrn_simple",
    ),
    DPDFNET_8(
        label = "DPDFNet-8",
        recommendation = "Heaviest 48 kHz denoiser · ~110 s/min (~1.8× RT · offline only)",
        modelId = "dpdfnet8_48khz_hr",
    ),
    FREE_CLOUD(
        label = "Free Cloud",
        recommendation = "Zero-key public HF Space · ~5–15 s/min (no API key)",
        modelId = "cloud_free_hf",
        isCloud = true,
        cloudProvider = CloudProvider.FREE_HF_SPACE,
    ),
    MODAL(
        label = "Modal",
        recommendation = "Studio-booth cloud polish · ~5–15 s/min (\$30/mo free)",
        modelId = "cloud_modal",
        isCloud = true,
        cloudProvider = CloudProvider.MODAL,
    ),
    AI_COUSTICS(
        label = "ai-coustics",
        recommendation = "Pro voice isolation SDK (30-day trial) · ~2–5 s/min",
        modelId = "cloud_aicoustics",
        isCloud = true,
        cloudProvider = CloudProvider.AI_COUSTICS,
    ),
    DSP(
        label = "DSP",
        recommendation = "Zero-download built-in cleanup · <3 s/min",
        modelId = "builtin_dsp",
    ),
}

/**
 * Clean 1-tap Engine Selector with concise recommendation line + 3-stage Voice-Over controls:
 * 1 · Noise Removal  (Off | Natural | Strong)
 * 2 · Voice Isolation (Off | Quiet -30 dB | Silent -54 dB natural room floor)
 * 3 · Voice Clarity  (Off | Clear | Warm)
 * + collapsible Fine-tune row (Wet/Dry Mix defaulting to 100%).
 */
@Composable
fun EnhanceOptionsSelector(
    options: EnhanceOptions,
    cloudConfigured: Boolean,
    onOptionsChange: (EnhanceOptions) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StillVoiceTheme.colors
    var showFineTune by remember { mutableStateOf(false) }

    val selectedEngine = remember(options.useCloud, options.cloudProvider, options.preferredModelId) {
        when {
            options.useCloud && options.cloudProvider == CloudProvider.FREE_HF_SPACE -> EngineChoice.FREE_CLOUD
            options.useCloud && options.cloudProvider == CloudProvider.AI_COUSTICS -> EngineChoice.AI_COUSTICS
            options.useCloud -> EngineChoice.MODAL
            options.preferredModelId == "dpdfnet2_16k" || options.preferredModelId == "dpdfnet2" -> EngineChoice.DPDFNET_2_FAST
            options.preferredModelId == "deepfilternet3_onnx" -> EngineChoice.DEEPFILTER_3
            options.preferredModelId == "dpdfnet_baseline_int8" -> EngineChoice.DPDFNET_INT8
            options.preferredModelId == "gtcrn_simple" -> EngineChoice.GTCRN
            options.preferredModelId == "dpdfnet2_48khz_hr" -> EngineChoice.DPDFNET_2
            options.preferredModelId == "dpdfnet8_48khz_hr" -> EngineChoice.DPDFNET_8
            options.preferredModelId == "builtin_dsp" -> EngineChoice.DSP
            options.preferredModelId == "auto" -> EngineChoice.AUTO
            else -> EngineChoice.AUTO
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // Side-by-side 1-tap Engine strip
        Text(
            text = "ENGINE",
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EngineChoice.entries.forEach { choice ->
                val isSelected = choice == selectedEngine
                val pillShape = RoundedCornerShape(999.dp)
                val bg = when {
                    isSelected && choice.isCloud -> colors.brass
                    isSelected -> colors.teal
                    else -> colors.surfaceElevated
                }
                val fg = when {
                    isSelected && choice.isCloud -> colors.onBrass
                    isSelected -> colors.onTeal
                    else -> colors.textMuted
                }
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(bg)
                        .border(1.dp, if (isSelected) bg else colors.border, pillShape)
                        .clickable {
                            onOptionsChange(
                                if (choice.isCloud) {
                                    options.copy(
                                        useCloud = true,
                                        cloudProvider = choice.cloudProvider,
                                    )
                                } else {
                                    options.copy(
                                        useCloud = false,
                                        preferredModelId = choice.modelId,
                                    )
                                },
                            )
                        }
                        .padding(horizontal = 13.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = choice.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = fg,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        val needsPaidKeyWarning = selectedEngine.isCloud &&
            selectedEngine.cloudProvider != CloudProvider.FREE_HF_SPACE &&
            !cloudConfigured
        Text(
            text = if (needsPaidKeyWarning) {
                "${selectedEngine.recommendation} · Configure key in Settings"
            } else {
                selectedEngine.recommendation
            },
            style = MonoMicro,
            color = if (needsPaidKeyWarning) colors.brass else colors.textMuted,
        )

        Spacer(Modifier.height(16.dp))

        // Stage 1: Noise Removal
        Text(
            text = "1 · NOISE REMOVAL",
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(8.dp))
        SegmentedPillRow(
            options = listOf(
                SegmentedOption(NoiseReductionLevel.OFF, "Off"),
                SegmentedOption(NoiseReductionLevel.NATURAL, "Natural"),
                SegmentedOption(NoiseReductionLevel.STRONG, "Strong"),
            ),
            selected = options.noiseReduction,
            onSelect = { onOptionsChange(options.copy(noiseReduction = it)) },
            useTealAccent = options.noiseReduction != NoiseReductionLevel.OFF,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = options.noiseReduction.description,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )

        Spacer(Modifier.height(14.dp))

        // Stage 2: Voice Isolation (Silent Booth Gate)
        Text(
            text = "2 · VOICE ISOLATION",
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(8.dp))
        SegmentedPillRow(
            options = listOf(
                SegmentedOption(VoiceIsolationLevel.OFF, "Off"),
                SegmentedOption(VoiceIsolationLevel.QUIET, "Quiet"),
                SegmentedOption(VoiceIsolationLevel.SILENT_BOOTH, "Silent"),
            ),
            selected = options.isolation,
            onSelect = { onOptionsChange(options.copy(isolation = it)) },
            useTealAccent = options.isolation != VoiceIsolationLevel.OFF,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = when (options.isolation) {
                VoiceIsolationLevel.OFF -> "Leave pauses between words untouched"
                VoiceIsolationLevel.QUIET -> "Gentle studio floor (-30 dB) between phrases"
                VoiceIsolationLevel.SILENT_BOOTH -> "Quiet empty-room floor (-54 dB) between words"
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )

        Spacer(Modifier.height(14.dp))

        // Stage 3: Voice Clarity
        Text(
            text = "3 · VOICE CLARITY",
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted,
        )
        Spacer(Modifier.height(8.dp))
        SegmentedPillRow(
            options = listOf(
                SegmentedOption(VoiceClarityLevel.OFF, "Off"),
                SegmentedOption(VoiceClarityLevel.CLEAR, "Clear"),
                SegmentedOption(VoiceClarityLevel.WARM_STUDIO, "Warm"),
            ),
            selected = options.voiceClarity,
            onSelect = { onOptionsChange(options.copy(voiceClarity = it)) },
            useTealAccent = false,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = options.voiceClarity.description,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
        )

        Spacer(Modifier.height(14.dp))

        // Room Dereverb 1-tap toggle row/chip
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (options.dereverb) colors.tealContainer.copy(alpha = 0.65f) else colors.surfaceElevated,
            border = BorderStroke(
                1.dp,
                if (options.dereverb) colors.teal.copy(alpha = 0.55f) else colors.border,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onOptionsChange(options.copy(dereverb = !options.dereverb)) },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Room Echo Removal",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (options.dereverb) colors.teal else colors.textPrimary,
                    )
                    Text(
                        text = "Reduces late tail by -8 dB (keeps 35 ms direct voice)",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (options.dereverb) "ON" else "OFF",
                    style = MonoMicro,
                    color = if (options.dereverb) colors.onTeal else colors.textMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (options.dereverb) colors.teal else colors.surfaceCard)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Collapsible Fine-tune row (Wet/Dry defaults to 100%)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { showFineTune = !showFineTune }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Fine-tune · ${(options.wetDryMix * 100).toInt()}% Wet",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textMuted,
            )
            Icon(
                imageVector = if (showFineTune) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(18.dp),
            )
        }

        AnimatedVisibility(visible = showFineTune) {
            Column(modifier = Modifier.padding(top = 4.dp)) {
                WetDrySlider(
                    wetPercent = options.wetDryMix,
                    onWetPercentChange = { onOptionsChange(options.copy(wetDryMix = it)) },
                    label = "Original ↔ Enhanced",
                )
            }
        }
    }
}

/**
 * Concise measured enhancement readout chip, e.g.:
 * "2.4s · Noise -14.1 dB · -16.0 LUFS"
 */
@Composable
fun VariantMetricsChip(
    variant: ProcessedVariant,
    modifier: Modifier = Modifier,
) {
    val colors = StillVoiceTheme.colors
    val parts = buildList {
        variant.processingTimeMs?.takeIf { it > 0L }?.let { ms ->
            add(String.format(Locale.US, "%.1fs", ms / 1000.0))
        }
        variant.noiseReductionDb?.let { drop ->
            if (drop > 0.1f) add(String.format(Locale.US, "Noise -%.1f dB", drop))
        }
        variant.lufsIntegrated?.let { lufs ->
            if (lufs > -60f) add(String.format(Locale.US, "%.1f LUFS", lufs))
        }
        if (size < 2) add(shortEngineLabel(variant.engineName))
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = colors.tealContainer.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, colors.teal.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(colors.teal),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = parts.joinToString(" · "),
                style = MonoMicro,
                color = colors.onTealContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun shortEngineLabel(raw: String): String = when {
    raw.contains("DPDFNet-2 Fast", ignoreCase = true) || raw.contains("dpdfnet2_16k", ignoreCase = true) -> "DPDFNet-2 Fast"
    raw.contains("DPDFNet-8", ignoreCase = true) -> "DPDFNet-8"
    raw.contains("DPDFNet-2", ignoreCase = true) -> "DPDFNet-2 48k"
    raw.contains("DeepFilter", ignoreCase = true) -> "DeepFilter3"
    raw.contains("Free Cloud", ignoreCase = true) || raw.contains("HF Space", ignoreCase = true) -> "Free Cloud"
    raw.contains("ai-coustics", ignoreCase = true) || raw.contains("quail", ignoreCase = true) || raw.contains("sparrow", ignoreCase = true) -> "ai-coustics"
    raw.contains("Baseline", ignoreCase = true) || raw.contains("INT8", ignoreCase = true) -> "DPDFNet INT8"
    raw.contains("GTCRN", ignoreCase = true) -> "GTCRN"
    raw.contains("TEN VAD", ignoreCase = true) -> "TEN VAD"
    raw.contains("MossFormer", ignoreCase = true) -> "MossFormer2"
    raw.contains("Resemble", ignoreCase = true) -> "Resemble"
    raw.contains("DSP", ignoreCase = true) || raw.contains("Broadcast", ignoreCase = true) -> "Studio DSP"
    else -> raw.take(18)
}
