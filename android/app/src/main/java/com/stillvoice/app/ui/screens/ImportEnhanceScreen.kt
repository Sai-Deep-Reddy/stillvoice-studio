package com.stillvoice.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.stillvoice.app.model.EnhanceOptions
import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.EnhanceProgress
import com.stillvoice.app.model.NoiseReductionLevel
import com.stillvoice.app.model.PlaybackState
import com.stillvoice.app.model.PlaybackStatus
import com.stillvoice.app.model.Recording
import com.stillvoice.app.model.VoiceClarityLevel
import com.stillvoice.app.model.VoiceIsolationLevel
import com.stillvoice.app.ui.components.AcousticBackdrop
import com.stillvoice.app.ui.components.BackdropMode
import com.stillvoice.app.ui.components.EmptyStateCard
import com.stillvoice.app.ui.components.EnhanceOptionsSelector
import com.stillvoice.app.ui.components.SegmentedOption
import com.stillvoice.app.ui.components.SegmentedPillRow
import com.stillvoice.app.ui.components.StillVoiceMark
import com.stillvoice.app.ui.components.VariantMetricsChip
import com.stillvoice.app.ui.theme.MonoMicro
import com.stillvoice.app.ui.theme.MonoReadout
import com.stillvoice.app.ui.theme.StillVoiceTheme
import com.stillvoice.app.ui.util.formatBytes
import com.stillvoice.app.ui.util.formatDurationShort
import com.stillvoice.app.ui.util.formatSampleRate

/**
 * Calm 3-step external file Import & Denoise screen with separated
 * Background Noise vs Voice Clarity controls and real before/after readout chips.
 */
@Composable
fun ImportEnhanceScreen(
    importedRecording: Recording?,
    isImporting: Boolean,
    enhanceProgress: EnhanceProgress,
    playbackState: PlaybackState,
    cloudConfigured: Boolean,
    activeDenoiserId: String,
    defaultIsolationLevel: VoiceIsolationLevel = VoiceIsolationLevel.QUIET,
    canUndoEnhance: Boolean = false,
    canRedoEnhance: Boolean = false,
    onPickFile: () -> Unit,
    onEnhanceOptions: (Recording, EnhanceOptions, EnhancePreset) -> Unit,
    onUndoEnhance: () -> Unit = {},
    onRedoEnhance: () -> Unit = {},
    onCancelEnhance: () -> Unit,
    onTogglePlay: (Recording, EnhancePreset) -> Unit,
    onSwitchPreviewPreset: (Recording, EnhancePreset) -> Unit,
    onSaveToFolder: (Recording) -> Unit,
    onOpenInEditor: (Recording) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StillVoiceTheme.colors
    val recording = importedRecording
    val latestVariant = recording?.latestVariant
    var selectedSource by remember(recording?.id, latestVariant?.preset) {
        mutableStateOf(
            if (latestVariant != null) latestVariant.preset else EnhancePreset.ORIGINAL,
        )
    }
    var options by remember(activeDenoiserId, defaultIsolationLevel, selectedSource) {
        mutableStateOf(
            EnhanceOptions(
                noiseReduction = if (selectedSource != EnhancePreset.ORIGINAL) NoiseReductionLevel.OFF else NoiseReductionLevel.NATURAL,
                isolation = defaultIsolationLevel,
                voiceClarity = VoiceClarityLevel.CLEAR,
                wetDryMix = 1.0f,
                useCloud = false,
                preferredModelId = activeDenoiserId,
            ),
        )
    }

    val scroll = rememberScrollState()
    val isEnhancing = enhanceProgress.isRunning &&
        (recording != null && enhanceProgress.recordingId == recording.id)
    val isPlayingThis = recording != null &&
        playbackState.recordingId == recording.id &&
        playbackState.status == PlaybackStatus.PLAYING

    AcousticBackdrop(
        mode = if (isEnhancing) BackdropMode.ENHANCING else BackdropMode.IDLE,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(scroll)
                .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
        Text(
            text = "Enhance",
            style = MaterialTheme.typography.headlineLarge,
            color = colors.textPrimary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Clean background noise or brighten any voice file — your original stays untouched.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textMuted,
        )

        Spacer(Modifier.height(28.dp))

        if (recording == null && !isImporting) {
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                StillVoiceMark(size = 38.dp, isActive = true, audioLevel = 0.25f)
            }
            EmptyStateCard(
                icon = Icons.Outlined.UploadFile,
                title = "Choose Audio File",
                description = "WAV, M4A, MP3, FLAC, OGG, AAC, or 3GP.\nProcessed right on your phone.",
                actionLabel = "Browse Phone",
                onAction = onPickFile,
            )
            return@Column
        }

        if (isImporting) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = colors.surfaceCard,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column(modifier = Modifier.padding(24.dp)) {
                    Text(
                        text = "Preparing audio…",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                    )
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = colors.brass,
                        trackColor = colors.surfaceElevated,
                    )
                }
            }
            return@Column
        }

        if (recording != null) {
            // Step 1: Compact source summary card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = colors.surfaceCard,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.brassContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AudioFile,
                            contentDescription = null,
                            tint = colors.brass,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = recording.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${formatDurationShort(recording.durationMs)} · ${formatSampleRate(recording.sampleRateHz)} · ${formatBytes(recording.fileSizeBytes)}",
                            style = MonoMicro,
                            color = colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = onPickFile) {
                        Text("Change", color = colors.brass)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Step 2: Source picker (when Clean exists) + Separated Noise Reduction & Voice Clarity
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = colors.surfaceCard,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    if (latestVariant != null) {
                        val srcOptions = listOf(
                            SegmentedOption(EnhancePreset.ORIGINAL, "Original"),
                            SegmentedOption(latestVariant.preset, "Clean"),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("ENHANCE FROM", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                            if (canUndoEnhance || canRedoEnhance) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                                        contentDescription = "Undo enhance",
                                        tint = if (canUndoEnhance) colors.teal else colors.textMuted.copy(alpha = 0.35f),
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .clickable(enabled = canUndoEnhance, onClick = onUndoEnhance),
                                    )
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.Redo,
                                        contentDescription = "Redo enhance",
                                        tint = if (canRedoEnhance) colors.teal else colors.textMuted.copy(alpha = 0.35f),
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .clickable(enabled = canRedoEnhance, onClick = onRedoEnhance),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        SegmentedPillRow(
                            options = srcOptions,
                            selected = if (srcOptions.any { it.value == selectedSource }) selectedSource else EnhancePreset.ORIGINAL,
                            onSelect = { selectedSource = it },
                            useTealAccent = selectedSource != EnhancePreset.ORIGINAL,
                        )
                        Spacer(Modifier.height(5.dp))
                        Text(
                            text = if (selectedSource != EnhancePreset.ORIGINAL) {
                                "Builds on top of ${latestVariant.engineName}"
                            } else {
                                "Starts fresh from raw original audio"
                            },
                            style = MonoMicro,
                            color = if (selectedSource != EnhancePreset.ORIGINAL) colors.teal else colors.textMuted,
                        )
                        Spacer(Modifier.height(14.dp))
                    }
                    EnhanceOptionsSelector(
                        options = options,
                        cloudConfigured = cloudConfigured,
                        onOptionsChange = { options = it },
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            val nothingSelected = options.noiseReduction == NoiseReductionLevel.OFF &&
                options.isolation == VoiceIsolationLevel.OFF &&
                options.voiceClarity == VoiceClarityLevel.OFF &&
                !options.dereverb &&
                !options.useCloud

            // Step 3: Primary CTA / Progress
            if (isEnhancing) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceCard,
                    border = BorderStroke(1.dp, colors.teal.copy(alpha = 0.5f)),
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = enhanceProgress.message.ifBlank { "Enhancing audio…" },
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${(enhanceProgress.fraction * 100).toInt()}%",
                                style = MonoReadout,
                                color = colors.teal,
                            )
                        }
                        if (enhanceProgress.activeEngineName.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = enhanceProgress.activeEngineName,
                                style = MonoMicro,
                                color = colors.textMuted,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { enhanceProgress.fraction.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp)),
                            color = colors.teal,
                            trackColor = colors.surfaceElevated,
                        )
                        Spacer(Modifier.height(10.dp))
                        TextButton(
                            onClick = onCancelEnhance,
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text("Cancel", color = colors.textMuted)
                        }
                    }
                }
            } else {
                Button(
                    enabled = !nothingSelected,
                    onClick = { onEnhanceOptions(recording, options, selectedSource) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (latestVariant == null) colors.brass else colors.surfaceElevated,
                        contentColor = if (latestVariant == null) colors.onBrass else colors.textPrimary,
                    ),
                    border = if (latestVariant != null) BorderStroke(1.dp, colors.border) else null,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when {
                            nothingSelected -> "Choose Noise or Clarity"
                            latestVariant == null -> "Clean Audio"
                            selectedSource != EnhancePreset.ORIGINAL -> "Apply to Clean"
                            else -> "Apply to Original"
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            if (!enhanceProgress.errorMessage.isNullOrBlank() && enhanceProgress.recordingId == recording.id) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = enhanceProgress.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.ember,
                )
            }

            // Result A/B Preview + Measured Readout + Save to Folder
            if (latestVariant != null && !isEnhancing) {
                Spacer(Modifier.height(16.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceCard,
                    border = BorderStroke(1.dp, colors.teal.copy(alpha = 0.45f)),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "RESULT",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.teal,
                            )
                            VariantMetricsChip(variant = latestVariant)
                        }
                        Spacer(Modifier.height(12.dp))
                        val activePreview = if (playbackState.recordingId == recording.id) {
                            playbackState.activePreset
                        } else {
                            latestVariant.preset
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(colors.teal)
                                    .clickable { onTogglePlay(recording, activePreview) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (isPlayingThis) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlayingThis) "Pause" else "Play",
                                    tint = colors.onTeal,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            SegmentedPillRow(
                                options = listOf(
                                    SegmentedOption(EnhancePreset.ORIGINAL, "Original"),
                                    SegmentedOption(latestVariant.preset, "Clean"),
                                ),
                                selected = if (activePreview == EnhancePreset.ORIGINAL) {
                                    EnhancePreset.ORIGINAL
                                } else {
                                    latestVariant.preset
                                },
                                onSelect = { onSwitchPreviewPreset(recording, it) },
                                useTealAccent = activePreview != EnhancePreset.ORIGINAL,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = { onSaveToFolder(recording) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp),
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.brass,
                                    contentColor = colors.onBrass,
                                ),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Folder,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Save to Folder", style = MaterialTheme.typography.labelLarge)
                            }
                            OutlinedButton(
                                onClick = { onOpenInEditor(recording) },
                                modifier = Modifier.height(48.dp),
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(1.dp, colors.border),
                            ) {
                                Text("Edit", color = colors.textPrimary)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(32.dp))
        }
        }
    }
}
