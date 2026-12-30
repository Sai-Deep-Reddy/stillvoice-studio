package com.stillvoice.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stillvoice.app.audio.CutRangeMs
import com.stillvoice.app.audio.EditHistoryState
import com.stillvoice.app.audio.EditRangeMath
import com.stillvoice.app.audio.EditSnapshot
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
import com.stillvoice.app.ui.components.EnhanceOptionsSelector
import com.stillvoice.app.ui.components.HairlineDivider
import com.stillvoice.app.ui.components.SeekableWaveformWithMarkers
import com.stillvoice.app.ui.components.SegmentedOption
import com.stillvoice.app.ui.components.SegmentedPillRow
import com.stillvoice.app.ui.components.SettingsToggleRow
import com.stillvoice.app.ui.components.VariantMetricsChip
import com.stillvoice.app.ui.components.WaveformMarkerPin
import com.stillvoice.app.ui.theme.MonoMicro
import com.stillvoice.app.ui.theme.MonoReadout
import com.stillvoice.app.ui.theme.StillVoiceTheme
import com.stillvoice.app.ui.util.formatDurationShort
import com.stillvoice.app.ui.util.formatSampleRate
import java.util.Locale

private enum class EditorSheetType { NONE, ENHANCE, EDIT, MARKERS }

/**
 * Focused full-screen Player & Editor.
 * Hero perceptual waveform + A/B pill + real metrics chip + transport + 3 focused sheets
 * (Enhance with separated Noise/Clarity, Edit with looping Preview Selection & nudges, Markers).
 */
@Composable
fun PlayerEditorScreen(
    recording: Recording,
    playbackState: PlaybackState,
    enhanceProgress: EnhanceProgress,
    cloudConfigured: Boolean,
    activeDenoiserId: String,
    defaultIsolationLevel: VoiceIsolationLevel = VoiceIsolationLevel.QUIET,
    canUndoEnhance: Boolean = false,
    canRedoEnhance: Boolean = false,
    onBack: () -> Unit,
    onShare: () -> Unit,
    onExport: () -> Unit,
    onRenameAndNotes: (title: String, notes: String) -> Unit,
    onTogglePlay: () -> Unit,
    onSeekMs: (Long) -> Unit,
    onSkipByMs: (Long) -> Unit,
    onSwitchPreset: (EnhancePreset) -> Unit,
    onRunEnhanceOptions: (EnhanceOptions, EnhancePreset) -> Unit,
    onUndoEnhance: () -> Unit = {},
    onRedoEnhance: () -> Unit = {},
    onCancelEnhance: () -> Unit,
    onPreviewTrimRange: (startMs: Long, endMs: Long) -> Unit,
    onStopTrimPreview: () -> Unit,
    onExportTrimmed: (startMs: Long, endMs: Long, softFade: Boolean, removeLongPauses: Boolean) -> Unit,
    onExportEdited: (keptRangesMs: List<CutRangeMs>, softFade: Boolean, removeLongPauses: Boolean, suffixLabel: String) -> Unit = { kept, fade, rmPauses, _ ->
        val first = kept.firstOrNull()
        val last = kept.lastOrNull()
        if (first != null && last != null) onExportTrimmed(first.startMs, last.endMs, fade, rmPauses)
    },
    onToggleSkipSilence: (Boolean) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onAddMarker: (label: String) -> Unit,
    onDeleteMarker: (markerId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StillVoiceTheme.colors
    var activeSheet by remember { mutableStateOf(EditorSheetType.NONE) }
    var showRenameNotesDialog by remember { mutableStateOf(false) }
    var editHistory by remember(recording.id) { mutableStateOf(EditHistoryState()) }
    var selStartFrac by remember(recording.id) { mutableFloatStateOf(0f) }
    var selEndFrac by remember(recording.id) { mutableFloatStateOf(1f) }
    var softFade by remember(recording.id) { mutableStateOf(true) }

    val editState = editHistory.current
    val trimStartFrac = editState.trimStartFrac
    val trimEndFrac = editState.trimEndFrac
    val cutRanges = editState.cutRanges
    val removeLongPauses = editState.removeLongPauses

    val durationMs = recording.durationMs.coerceAtLeast(1L)
    val currentPosMs = if (playbackState.recordingId == recording.id) {
        playbackState.positionMs.coerceIn(0L, durationMs)
    } else {
        0L
    }
    val progress = currentPosMs.toFloat() / durationMs.toFloat()
    val isPlaying = playbackState.recordingId == recording.id && playbackState.status == PlaybackStatus.PLAYING
    val activePreset = if (playbackState.recordingId == recording.id) {
        playbackState.activePreset
    } else {
        recording.latestVariant?.preset ?: EnhancePreset.ORIGINAL
    }
    val activeVariant = recording.variantFor(activePreset)

    val isEnhancing = enhanceProgress.isRunning && enhanceProgress.recordingId == recording.id
    val displayPeaks = remember(recording.id, activePreset, recording.variants) {
        if (activeVariant != null && activeVariant.peaks.isNotEmpty()) activeVariant.peaks else recording.peaks
    }
    val markerPins = remember(recording.markers, durationMs) {
        recording.markers.map {
            WaveformMarkerPin(
                id = it.id,
                positionFraction = (it.timestampMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f),
                label = it.label,
            )
        }
    }

    val cleanVariant = recording.variants
        .filter { it.preset in setOf(EnhancePreset.NATURAL, EnhancePreset.STRONG, EnhancePreset.PODCAST) }
        .maxByOrNull { it.createdAtMs }
    val studioVariant = recording.variantFor(EnhancePreset.STUDIO_CLOUD)
    val abOptions = buildList {
        add(SegmentedOption(EnhancePreset.ORIGINAL, "Original"))
        if (cleanVariant != null) add(SegmentedOption(cleanVariant.preset, "Clean"))
        if (studioVariant != null) add(SegmentedOption(EnhancePreset.STUDIO_CLOUD, "Studio"))
    }

    val playerAccent = if (activePreset == EnhancePreset.ORIGINAL) colors.brass else colors.teal
    AcousticBackdrop(
        mode = if (isPlaying) BackdropMode.PLAYING else BackdropMode.IDLE,
        audioLevel = if (isPlaying) 0.45f else 0f,
        accentOverride = playerAccent,
        progressFraction = progress,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
        // Clean top bar with Rename & Notes action
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = {
                if (playbackState.isPreviewingRange) onStopTrimPreview()
                onBack()
            }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showRenameNotesDialog = true }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = recording.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(5.dp))
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "Edit title and notes",
                        tint = colors.textMuted.copy(alpha = 0.7f),
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = "${recording.format.name} · ${formatSampleRate(recording.sampleRateHz)}" +
                        if (recording.notes.isNotBlank()) " · Has note" else "",
                    style = MonoMicro,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onShare) {
                Icon(Icons.Outlined.Share, contentDescription = "Share", tint = colors.textMuted)
            }
            IconButton(onClick = onExport) {
                Icon(Icons.Outlined.Folder, contentDescription = "Save to folder", tint = colors.brass)
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            // Subtle progress banner while enhancing
            if (isEnhancing) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceCard,
                    border = BorderStroke(1.dp, colors.teal.copy(alpha = 0.45f)),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = enhanceProgress.message.ifBlank { "Enhancing…" },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.teal,
                            )
                            Text(
                                text = "${(enhanceProgress.fraction * 100).toInt()}%",
                                style = MonoMicro,
                                color = colors.teal,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { enhanceProgress.fraction.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(999.dp)),
                            color = colors.teal,
                            trackColor = colors.surfaceElevated,
                        )
                    }
                }
            } else if (activeVariant != null) {
                Row(
                    modifier = Modifier.padding(bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VariantMetricsChip(variant = activeVariant)
                    if (canUndoEnhance || canRedoEnhance) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = "Undo enhancement",
                            tint = if (canUndoEnhance) colors.teal else colors.textMuted.copy(alpha = 0.35f),
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .clickable(enabled = canUndoEnhance, onClick = onUndoEnhance),
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Redo,
                            contentDescription = "Redo enhancement",
                            tint = if (canRedoEnhance) colors.teal else colors.textMuted.copy(alpha = 0.35f),
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .clickable(enabled = canRedoEnhance, onClick = onRedoEnhance),
                        )
                    }
                }
            }

            // Hero waveform with perceptual dBFS scaling, cut overlays & marker ticks
            val cutFracs = remember(cutRanges, durationMs) {
                cutRanges.map {
                    (it.startMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) to
                        (it.endMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                }
            }
            SeekableWaveformWithMarkers(
                peaks = displayPeaks,
                progress = progress,
                onSeek = { frac -> onSeekMs((frac * durationMs).toLong()) },
                markers = markerPins,
                trimStartFraction = trimStartFrac,
                trimEndFraction = trimEndFrac,
                cutRangesFraction = cutFracs,
                accentColor = if (activePreset == EnhancePreset.ORIGINAL) colors.brass else colors.teal,
                height = 180.dp,
            )

            Spacer(Modifier.height(10.dp))

            // Monospace timestamps + quick Undo/Redo when edits exist
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(formatDurationShort(currentPosMs), style = MonoReadout, color = colors.textPrimary)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (editHistory.canUndo || editHistory.canRedo) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = "Undo edit",
                            tint = if (editHistory.canUndo) colors.brass else colors.textMuted.copy(alpha = 0.35f),
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .clickable(enabled = editHistory.canUndo) { editHistory = editHistory.undo() },
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Redo,
                            contentDescription = "Redo edit",
                            tint = if (editHistory.canRedo) colors.brass else colors.textMuted.copy(alpha = 0.35f),
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .clickable(enabled = editHistory.canRedo) { editHistory = editHistory.redo() },
                        )
                    } else {
                        Text(
                            text = when {
                                playbackState.isPreviewingRange && playbackState.recordingId == recording.id -> "LOOPING"
                                cutRanges.isNotEmpty() -> "${cutRanges.size} CUT${if (cutRanges.size == 1) "" else "S"}"
                                playbackState.playbackSpeed != 1.0f -> "${playbackState.playbackSpeed}×"
                                else -> ""
                            },
                            style = MonoMicro,
                            color = if (cutRanges.isNotEmpty()) colors.ember else colors.brass,
                        )
                    }
                }
                Text(formatDurationShort(durationMs), style = MonoReadout, color = colors.textMuted)
            }

            Spacer(Modifier.height(22.dp))

            // Single A/B segmented pill right beneath waveform
            if (abOptions.size > 1) {
                SegmentedPillRow(
                    options = abOptions,
                    selected = if (abOptions.any { it.value == activePreset }) activePreset else abOptions.last().value,
                    onSelect = onSwitchPreset,
                    useTealAccent = activePreset != EnhancePreset.ORIGINAL,
                )
            } else {
                TextButton(onClick = { activeSheet = EditorSheetType.ENHANCE }) {
                    Icon(Icons.Outlined.AutoAwesome, null, tint = colors.teal, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Enhance to compare Original vs Clean", color = colors.teal, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(Modifier.height(32.dp))

            // Clean transport row: -10s | Play/Pause | +10s
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { onSkipByMs(-10_000L) },
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Replay10,
                        contentDescription = "Back 10 seconds",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(28.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(if (activePreset == EnhancePreset.ORIGINAL) colors.brass else colors.teal)
                        .clickable(onClick = onTogglePlay),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = if (activePreset == EnhancePreset.ORIGINAL) colors.onBrass else colors.onTeal,
                        modifier = Modifier.size(34.dp),
                    )
                }

                IconButton(
                    onClick = { onSkipByMs(10_000L) },
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Forward10,
                        contentDescription = "Forward 10 seconds",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
        }

        // Compact 3-button bottom action strip
        HorizontalDivider(thickness = 1.dp, color = colors.borderSubtle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EditorToolButton(
                icon = Icons.Outlined.AutoAwesome,
                label = "Enhance",
                highlighted = recording.hasEnhancedVariant,
                onClick = { activeSheet = EditorSheetType.ENHANCE },
            )
            EditorToolButton(
                icon = Icons.Outlined.ContentCut,
                label = if (cutRanges.isNotEmpty()) "Edit (${cutRanges.size})" else "Edit",
                highlighted = editState.hasEdits() || playbackState.skipSilenceEnabled,
                onClick = { activeSheet = EditorSheetType.EDIT },
            )
            EditorToolButton(
                icon = Icons.Outlined.BookmarkBorder,
                label = if (recording.markers.isEmpty()) "Markers" else "Markers (${recording.markers.size})",
                highlighted = recording.markers.isNotEmpty(),
                onClick = { activeSheet = EditorSheetType.MARKERS },
            )
        }
        }
    }

    if (showRenameNotesDialog) {
        RenameAndNotesDialog(
            currentTitle = recording.title,
            currentNotes = recording.notes,
            onSave = { title, notes ->
                onRenameAndNotes(title, notes)
                showRenameNotesDialog = false
            },
            onDismiss = { showRenameNotesDialog = false },
        )
    }

    when (activeSheet) {
        EditorSheetType.ENHANCE -> EnhanceSheet(
            cloudConfigured = cloudConfigured,
            activeDenoiserId = activeDenoiserId,
            defaultIsolationLevel = defaultIsolationLevel,
            initialSourcePreset = activePreset,
            cleanVariant = cleanVariant,
            studioVariant = studioVariant,
            canUndoEnhance = canUndoEnhance,
            canRedoEnhance = canRedoEnhance,
            isEnhancing = isEnhancing,
            onRunEnhanceOptions = { opts, srcPreset ->
                onRunEnhanceOptions(opts, srcPreset)
                activeSheet = EditorSheetType.NONE
            },
            onUndoEnhance = onUndoEnhance,
            onRedoEnhance = onRedoEnhance,
            onCancelEnhance = onCancelEnhance,
            onDismiss = { activeSheet = EditorSheetType.NONE },
        )

        EditorSheetType.EDIT -> EditSheet(
            durationMs = durationMs,
            selStartFrac = selStartFrac,
            selEndFrac = selEndFrac,
            editHistory = editHistory,
            softFade = softFade,
            isPreviewingRange = playbackState.isPreviewingRange &&
                playbackState.recordingId == recording.id &&
                playbackState.status == PlaybackStatus.PLAYING,
            skipSilence = playbackState.skipSilenceEnabled,
            speed = playbackState.playbackSpeed,
            onSelectionChange = { s, e ->
                selStartFrac = s
                selEndFrac = e
            },
            onCutSelection = {
                val cs = (selStartFrac * durationMs).toLong()
                val ce = (selEndFrac * durationMs).toLong()
                val merged = EditRangeMath.addAndMergeCut(cutRanges, CutRangeMs(cs, ce), durationMs)
                if (merged != cutRanges) {
                    editHistory = editHistory.commit(editState.copy(cutRanges = merged))
                    selStartFrac = 0f
                    selEndFrac = 1f
                }
            },
            onTrimToSelection = {
                editHistory = editHistory.commit(
                    editState.copy(
                        trimStartFrac = selStartFrac.coerceIn(0f, 1f),
                        trimEndFrac = selEndFrac.coerceIn(selStartFrac, 1f),
                    ),
                )
            },
            onRemoveCut = { targetCut ->
                editHistory = editHistory.commit(
                    editState.copy(cutRanges = cutRanges.filterNot { it == targetCut }),
                )
            },
            onUndo = {
                editHistory = editHistory.undo()
            },
            onRedo = {
                editHistory = editHistory.redo()
            },
            onSoftFadeChange = { softFade = it },
            onRemoveLongPausesChange = { enabled ->
                editHistory = editHistory.commit(editState.copy(removeLongPauses = enabled))
            },
            onPreviewToggle = {
                val startMs = (selStartFrac * durationMs).toLong()
                val endMs = (selEndFrac * durationMs).toLong()
                val currentlyPreviewing = playbackState.isPreviewingRange &&
                    playbackState.recordingId == recording.id &&
                    playbackState.status == PlaybackStatus.PLAYING
                if (currentlyPreviewing) {
                    onStopTrimPreview()
                } else {
                    onPreviewTrimRange(startMs, endMs)
                }
            },
            onSaveEdited = {
                onStopTrimPreview()
                val kept = EditRangeMath.computeKeptRangesMs(
                    durationMs = durationMs,
                    trimStartFrac = trimStartFrac,
                    trimEndFrac = trimEndFrac,
                    cutRanges = cutRanges,
                )
                val suffix = when {
                    cutRanges.isNotEmpty() -> "Edited"
                    removeLongPauses -> "Cleaned"
                    else -> "Trimmed"
                }
                onExportEdited(kept, softFade, removeLongPauses, suffix)
                activeSheet = EditorSheetType.NONE
            },
            onResetAll = {
                onStopTrimPreview()
                editHistory = editHistory.commit(EditSnapshot())
                selStartFrac = 0f
                selEndFrac = 1f
            },
            onToggleSkipSilence = onToggleSkipSilence,
            onSpeedChange = onSpeedChange,
            onDismiss = {
                if (playbackState.isPreviewingRange) onStopTrimPreview()
                activeSheet = EditorSheetType.NONE
            },
        )

        EditorSheetType.MARKERS -> MarkersSheet(
            recording = recording,
            currentPosMs = currentPosMs,
            onJump = {
                onSeekMs(it)
                activeSheet = EditorSheetType.NONE
            },
            onAdd = onAddMarker,
            onDelete = onDeleteMarker,
            onDismiss = { activeSheet = EditorSheetType.NONE },
        )

        EditorSheetType.NONE -> Unit
    }
}

@Composable
private fun EditorToolButton(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (highlighted) colors.teal else colors.textMuted,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlighted) colors.teal else colors.textMuted,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EnhanceSheet(
    cloudConfigured: Boolean,
    activeDenoiserId: String,
    defaultIsolationLevel: VoiceIsolationLevel,
    initialSourcePreset: EnhancePreset,
    cleanVariant: com.stillvoice.app.model.ProcessedVariant?,
    studioVariant: com.stillvoice.app.model.ProcessedVariant?,
    canUndoEnhance: Boolean,
    canRedoEnhance: Boolean,
    isEnhancing: Boolean,
    onRunEnhanceOptions: (EnhanceOptions, EnhancePreset) -> Unit,
    onUndoEnhance: () -> Unit,
    onRedoEnhance: () -> Unit,
    onCancelEnhance: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    val sourceOptions = buildList {
        add(SegmentedOption(EnhancePreset.ORIGINAL, "Original"))
        if (cleanVariant != null) add(SegmentedOption(cleanVariant.preset, "Clean"))
        if (studioVariant != null) add(SegmentedOption(EnhancePreset.STUDIO_CLOUD, "Studio"))
    }
    var selectedSource by remember(initialSourcePreset, cleanVariant?.id, studioVariant?.id) {
        mutableStateOf(
            if (sourceOptions.any { it.value == initialSourcePreset }) initialSourcePreset
            else EnhancePreset.ORIGINAL,
        )
    }
    val startsOnClean = selectedSource != EnhancePreset.ORIGINAL
    var options by remember(activeDenoiserId, defaultIsolationLevel, startsOnClean) {
        mutableStateOf(
            EnhanceOptions(
                // When stacking on top of an already-denoised Clean clip, default Noise Removal OFF
                // so the user doesn't accidentally double-denoise their voice.
                noiseReduction = if (startsOnClean) NoiseReductionLevel.OFF else NoiseReductionLevel.NATURAL,
                isolation = defaultIsolationLevel,
                voiceClarity = VoiceClarityLevel.CLEAR,
                wetDryMix = 1.0f,
                useCloud = false,
                preferredModelId = activeDenoiserId,
            ),
        )
    }
    val nothingSelected = options.noiseReduction == NoiseReductionLevel.OFF &&
        options.isolation == VoiceIsolationLevel.OFF &&
        options.voiceClarity == VoiceClarityLevel.OFF &&
        !options.dereverb &&
        !options.useCloud

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceCard,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Enhance", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
                if (canUndoEnhance || canRedoEnhance) {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(onClick = onUndoEnhance, enabled = canUndoEnhance) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Undo,
                                contentDescription = "Undo enhance",
                                tint = if (canUndoEnhance) colors.teal else colors.textMuted.copy(alpha = 0.35f),
                            )
                        }
                        IconButton(onClick = onRedoEnhance, enabled = canRedoEnhance) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Redo,
                                contentDescription = "Redo enhance",
                                tint = if (canRedoEnhance) colors.teal else colors.textMuted.copy(alpha = 0.35f),
                            )
                        }
                    }
                }
            }

            if (sourceOptions.size > 1) {
                Spacer(Modifier.height(14.dp))
                Text("ENHANCE FROM", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                Spacer(Modifier.height(6.dp))
                SegmentedPillRow(
                    options = sourceOptions,
                    selected = selectedSource,
                    onSelect = { selectedSource = it },
                    useTealAccent = selectedSource != EnhancePreset.ORIGINAL,
                )
                Spacer(Modifier.height(5.dp))
                val chosenVariant = when (selectedSource) {
                    EnhancePreset.STUDIO_CLOUD -> studioVariant
                    EnhancePreset.ORIGINAL -> null
                    else -> cleanVariant
                }
                Text(
                    text = if (chosenVariant != null) {
                        "Builds on top of ${chosenVariant.engineName}"
                    } else {
                        "Starts fresh from raw original audio"
                    },
                    style = MonoMicro,
                    color = if (chosenVariant != null) colors.teal else colors.textMuted,
                )
            }

            Spacer(Modifier.height(14.dp))
            EnhanceOptionsSelector(
                options = options,
                cloudConfigured = cloudConfigured,
                onOptionsChange = { options = it },
            )
            Spacer(Modifier.height(18.dp))
            if (isEnhancing) {
                OutlinedButton(
                    onClick = onCancelEnhance,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text("Cancel Processing", color = colors.ember)
                }
            } else {
                Button(
                    enabled = !nothingSelected,
                    onClick = { onRunEnhanceOptions(options, selectedSource) },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.teal, contentColor = colors.onTeal),
                ) {
                    Text(
                        text = when {
                            nothingSelected -> "Choose Noise or Clarity"
                            selectedSource != EnhancePreset.ORIGINAL -> "Apply to Clean"
                            else -> "Apply to Original"
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditSheet(
    durationMs: Long,
    selStartFrac: Float,
    selEndFrac: Float,
    editHistory: EditHistoryState,
    softFade: Boolean,
    isPreviewingRange: Boolean,
    skipSilence: Boolean,
    speed: Float,
    onSelectionChange: (Float, Float) -> Unit,
    onCutSelection: () -> Unit,
    onTrimToSelection: () -> Unit,
    onRemoveCut: (CutRangeMs) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSoftFadeChange: (Boolean) -> Unit,
    onRemoveLongPausesChange: (Boolean) -> Unit,
    onPreviewToggle: () -> Unit,
    onSaveEdited: () -> Unit,
    onResetAll: () -> Unit,
    onToggleSkipSilence: (Boolean) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    val editState = editHistory.current
    val startMs = (selStartFrac * durationMs).toLong()
    val endMs = (selEndFrac * durationMs).toLong()
    val minFrac = (200f / durationMs.coerceAtLeast(200L)).coerceAtMost(0.5f)
    val stepFrac = (500f / durationMs.coerceAtLeast(500L))
    val keptRanges = remember(editState, durationMs) {
        EditRangeMath.computeKeptRangesMs(
            durationMs = durationMs,
            trimStartFrac = editState.trimStartFrac,
            trimEndFrac = editState.trimEndFrac,
            cutRanges = editState.cutRanges,
        )
    }
    val keptDurationMs = EditRangeMath.totalKeptDurationMs(keptRanges)
    val canSave = editState.hasEdits() && keptRanges.isNotEmpty()
    val isSubSelection = selStartFrac > 0.005f || selEndFrac < 0.995f
    val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceCard,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            // Header with Undo / Redo buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Edit & Playback", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(
                        onClick = onUndo,
                        enabled = editHistory.canUndo,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = "Undo",
                            tint = if (editHistory.canUndo) colors.brass else colors.textMuted.copy(alpha = 0.35f),
                        )
                    }
                    IconButton(
                        onClick = onRedo,
                        enabled = editHistory.canRedo,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Redo,
                            contentDescription = "Redo",
                            tint = if (editHistory.canRedo) colors.brass else colors.textMuted.copy(alpha = 0.35f),
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            // Selection header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Select Clip Range", style = MaterialTheme.typography.labelLarge, color = colors.textPrimary)
                Text(
                    "${formatTenths(startMs)} – ${formatTenths(endMs)}",
                    style = MonoReadout,
                    color = colors.brass,
                )
            }

            RangeSlider(
                value = selStartFrac..selEndFrac,
                onValueChange = { range ->
                    if (range.endInclusive - range.start >= minFrac) {
                        onSelectionChange(range.start, range.endInclusive)
                    }
                },
                colors = SliderDefaults.colors(
                    thumbColor = colors.brass,
                    activeTrackColor = colors.brass,
                    inactiveTrackColor = colors.surfaceHigh,
                ),
            )

            // Fine -0.5s / +0.5s nudge buttons for Start & End
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                NudgeControl(
                    label = "Start",
                    onMinus = { onSelectionChange((selStartFrac - stepFrac).coerceIn(0f, selEndFrac - minFrac), selEndFrac) },
                    onPlus = { onSelectionChange((selStartFrac + stepFrac).coerceIn(0f, selEndFrac - minFrac), selEndFrac) },
                )
                NudgeControl(
                    label = "End",
                    onMinus = { onSelectionChange(selStartFrac, (selEndFrac - stepFrac).coerceIn(selStartFrac + minFrac, 1f)) },
                    onPlus = { onSelectionChange(selStartFrac, (selEndFrac + stepFrac).coerceIn(selStartFrac + minFrac, 1f)) },
                )
            }

            Spacer(Modifier.height(12.dp))

            // Cut Out / Delete selection vs Keep Only (Trim)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    enabled = endMs - startMs >= 100L && isSubSelection,
                    onClick = onCutSelection,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isSubSelection) colors.ember.copy(alpha = 0.75f) else colors.border,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = null,
                        tint = if (isSubSelection) colors.ember else colors.textMuted,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "Cut Out",
                        color = if (isSubSelection) colors.ember else colors.textMuted,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                OutlinedButton(
                    enabled = isSubSelection,
                    onClick = onTrimToSelection,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isSubSelection) colors.brass.copy(alpha = 0.75f) else colors.border,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCut,
                        contentDescription = null,
                        tint = if (isSubSelection) colors.brass else colors.textMuted,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "Keep Only",
                        color = if (isSubSelection) colors.brass else colors.textMuted,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            // Active cut segments list (tap × to restore any cut)
            if (editState.cutRanges.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "CUT CLIPS (${editState.cutRanges.size}) · TAP × TO RESTORE",
                    style = MonoMicro,
                    color = colors.ember,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    editState.cutRanges.forEach { cut ->
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onRemoveCut(cut) },
                            shape = RoundedCornerShape(999.dp),
                            color = colors.emberContainer.copy(alpha = 0.65f),
                            border = BorderStroke(1.dp, colors.ember.copy(alpha = 0.5f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "${formatTenths(cut.startMs)}–${formatTenths(cut.endMs)}",
                                    style = MonoMicro,
                                    color = colors.textPrimary,
                                )
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Restore cut clip",
                                    tint = colors.ember,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Prominent Preview Selection Play/Pause button
            OutlinedButton(
                onClick = onPreviewToggle,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, if (isPreviewingRange) colors.teal else colors.border),
            ) {
                Icon(
                    imageVector = if (isPreviewingRange) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = if (isPreviewingRange) colors.teal else colors.textPrimary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (isPreviewingRange) "Stop Selection Preview" else "Preview Selection (Loop)",
                    color = if (isPreviewingRange) colors.teal else colors.textPrimary,
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            Spacer(Modifier.height(12.dp))

            // Soft Fade & Remove Long Pauses toggles
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column {
                    SettingsToggleRow(
                        title = "Soft Fade In/Out",
                        subtitle = "250 ms edges + 22 ms smooth cut joins",
                        checked = softFade,
                        onCheckedChange = onSoftFadeChange,
                    )
                    HairlineDivider()
                    SettingsToggleRow(
                        title = "Remove Long Pauses",
                        subtitle = "Cuts pauses ≥0.7s (keeps ~0.3s gap)",
                        checked = editState.removeLongPauses,
                        onCheckedChange = onRemoveLongPausesChange,
                        useTeal = true,
                    )
                }
            }

            if (editState.hasEdits()) {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onResetAll,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Text("Reset", color = colors.textMuted)
                    }
                    Button(
                        enabled = canSave,
                        onClick = onSaveEdited,
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.brass, contentColor = colors.onBrass),
                    ) {
                        Text(
                            if (keptRanges.isEmpty()) "All Audio Cut"
                            else "Save Copy (${formatDurationShort(keptDurationMs)})",
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))

            // Playback Speed
            Text("PLAYBACK SPEED", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            Spacer(Modifier.height(8.dp))
            SegmentedPillRow(
                options = speeds.map { SegmentedOption(it, if (it == 1.0f) "1×" else "${it}×") },
                selected = speeds.minByOrNull { kotlin.math.abs(it - speed) } ?: 1.0f,
                onSelect = onSpeedChange,
            )

            Spacer(Modifier.height(14.dp))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
            ) {
                SettingsToggleRow(
                    title = "Skip Silence on Play",
                    subtitle = "Skips pauses ≥0.9s with ~0.4s smooth gap",
                    checked = skipSilence,
                    onCheckedChange = onToggleSkipSilence,
                    useTeal = true,
                )
            }
        }
    }
}

@Composable
private fun NudgeControl(
    label: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, style = MonoMicro, color = colors.textMuted)
        Surface(
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onMinus),
            shape = RoundedCornerShape(8.dp),
            color = colors.surfaceElevated,
            border = BorderStroke(1.dp, colors.border),
        ) {
            Text("-0.5s", style = MonoMicro, color = colors.textPrimary, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
        }
        Surface(
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onPlus),
            shape = RoundedCornerShape(8.dp),
            color = colors.surfaceElevated,
            border = BorderStroke(1.dp, colors.border),
        ) {
            Text("+0.5s", style = MonoMicro, color = colors.textPrimary, modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp))
        }
    }
}

@Composable
private fun RenameAndNotesDialog(
    currentTitle: String,
    currentNotes: String,
    onSave: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    var title by remember(currentTitle) { mutableStateOf(currentTitle) }
    var notes by remember(currentNotes) { mutableStateOf(currentNotes) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceCard,
        title = { Text("Details & Notes", color = colors.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notes") },
                    placeholder = { Text("Add context, speaker names, or reminders…") },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank(),
                onClick = { onSave(title.trim(), notes.trim()) },
            ) {
                Text("Save", color = colors.brass)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colors.textMuted)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MarkersSheet(
    recording: Recording,
    currentPosMs: Long,
    onJump: (Long) -> Unit,
    onAdd: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    var labelText by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceCard,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Text("Markers", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = labelText,
                    onValueChange = { labelText = it },
                    placeholder = { Text("Note at ${formatDurationShort(currentPosMs)}", color = colors.textMuted) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        val finalLabel = labelText.trim().ifBlank { "Mark ${recording.markers.size + 1}" }
                        onAdd(finalLabel)
                        labelText = ""
                    },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.teal, contentColor = colors.onTeal),
                ) {
                    Icon(Icons.Outlined.BookmarkAdd, null, modifier = Modifier.size(18.dp))
                }
            }

            Spacer(Modifier.height(14.dp))
            if (recording.markers.isEmpty()) {
                Text(
                    text = "No markers yet. Tap the icon above to bookmark this moment.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                recording.markers.sortedBy { it.timestampMs }.forEachIndexed { idx, marker ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onJump(marker.timestampMs) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = formatDurationShort(marker.timestampMs),
                            style = MonoReadout,
                            color = colors.teal,
                        )
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = marker.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        IconButton(onClick = { onDelete(marker.id) }) {
                            Icon(Icons.Outlined.DeleteOutline, "Delete marker", tint = colors.textMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                    if (idx < recording.markers.lastIndex) HairlineDivider()
                }
            }
        }
    }
}

private fun formatTenths(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSec = safe / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    val tenths = (safe % 1000L) / 100L
    return String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths)
}
