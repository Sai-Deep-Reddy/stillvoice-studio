package com.stillvoice.app.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.stillvoice.app.model.AppSettings
import com.stillvoice.app.model.ModelInfo
import com.stillvoice.app.model.RecorderState
import com.stillvoice.app.model.RecorderStatus
import com.stillvoice.app.model.SaveDestinationType
import com.stillvoice.app.ui.util.ModelLabels
import com.stillvoice.app.ui.components.AcousticBackdrop
import com.stillvoice.app.ui.components.BackdropMode
import com.stillvoice.app.ui.components.DbMeterBar
import com.stillvoice.app.ui.components.HairlineDivider
import com.stillvoice.app.ui.components.LiveWaveform
import com.stillvoice.app.ui.components.SaveLocationBadge
import com.stillvoice.app.ui.components.SettingsToggleRow
import com.stillvoice.app.ui.components.StillVoiceMark
import com.stillvoice.app.ui.theme.MonoMicro
import com.stillvoice.app.ui.theme.MonoReadout
import com.stillvoice.app.ui.theme.MonoTimerLarge
import com.stillvoice.app.ui.theme.StillVoiceTheme
import com.stillvoice.app.ui.util.formatSampleRate
import com.stillvoice.app.ui.util.formatTimerHundredths
import java.util.Locale

/**
 * Calm, uncluttered studio recording screen.
 * Advanced controls (gain, monitor, auto-denoise, format) live in the Input Controls sheet.
 */
@Composable
fun RecordScreen(
    recorderState: RecorderState,
    settings: AppSettings,
    models: List<ModelInfo> = emptyList(),
    onStartRecord: () -> Unit,
    onPauseRecord: () -> Unit,
    onResumeRecord: () -> Unit,
    onStopAndSave: () -> Unit,
    onAddMarker: () -> Unit,
    onMicGainChange: (Float) -> Unit,
    onToggleLiveMonitor: (Boolean) -> Unit,
    onToggleAutoDenoise: (Boolean) -> Unit,
    onToggleLiveDenoise: (Boolean) -> Unit = {},
    onPickSaveLocation: () -> Unit,
    onOpenLastSaved: (String) -> Unit = {},
    onShareLastSaved: (String) -> Unit = {},
    onOpenEngineSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = StillVoiceTheme.colors
    var showInputSheet by remember { mutableStateOf(false) }

    val isRecording = recorderState.status == RecorderStatus.RECORDING
    val isPaused = recorderState.status == RecorderStatus.PAUSED
    val isActive = isRecording || isPaused
    val isSaving = recorderState.status == RecorderStatus.SAVING

    val liveAudioLevel = remember(recorderState.rmsDbfs) {
        ((recorderState.rmsDbfs + 54f) / 54f).coerceIn(0f, 1f)
    }

    AcousticBackdrop(
        mode = when {
            isRecording -> BackdropMode.RECORDING
            isPaused -> BackdropMode.PAUSED
            else -> BackdropMode.IDLE
        },
        audioLevel = if (isRecording) liveAudioLevel else 0f,
        isClipping = recorderState.isClipping,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Minimal top bar: subtle brand mark left, centered save-location pill, Tune icon right
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp, bottom = 8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    StillVoiceMark(
                        size = 20.dp,
                        audioLevel = liveAudioLevel,
                        isActive = isRecording,
                    )
                }
                SaveLocationBadge(
                label = settings.saveDestination.displayPath.substringAfterLast('/').ifBlank {
                    settings.saveDestination.displayPath
                },
                isCustomFolder = settings.saveDestination.type == SaveDestinationType.SAF_TREE,
                onClick = onPickSaveLocation,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 52.dp),
            )
            IconButton(
                onClick = { showInputSheet = true },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = "Input controls",
                    tint = if (recorderState.liveMonitorEnabled ||
                        recorderState.liveDenoiseEnabled ||
                        recorderState.autoDenoiseEnabled
                    ) {
                        colors.brass
                    } else {
                        colors.textMuted
                    },
                )
            }
        }

        Spacer(Modifier.weight(1f))

        // Subtle status line
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            val dotColor = when {
                isRecording -> colors.ember
                isPaused -> colors.brass
                isSaving -> colors.teal
                else -> colors.textMuted.copy(alpha = 0.5f)
            }
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = when {
                    isRecording -> "RECORDING"
                    isPaused -> "PAUSED"
                    isSaving -> "SAVING"
                    else -> "READY"
                },
                style = MonoMicro,
                color = if (isRecording) colors.ember else colors.textMuted,
            )
            if (isActive && recorderState.liveDenoiseEnabled && recorderState.liveDenoiseBypassed) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "FALLBACK",
                    style = MonoMicro,
                    color = colors.brass,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(colors.brassContainer.copy(alpha = 0.85f))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            if (recorderState.markers.isNotEmpty()) {
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "· ${recorderState.markers.size} mark${if (recorderState.markers.size == 1) "" else "s"}",
                    style = MonoMicro,
                    color = colors.teal,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Crisp monospace timer
        Text(
            text = formatTimerHundredths(recorderState.elapsedMs),
            style = MonoTimerLarge,
            color = colors.textPrimary,
            maxLines = 1,
        )

        Spacer(Modifier.height(10.dp))

        // Honest studio status strip: shows the EXACT engine that will run right now!
        val liveOn = recorderState.liveDenoiseEnabled
        val autoCleanOn = recorderState.autoDenoiseEnabled
        val (resolvedLiveName, liveIsFallback) = ModelLabels.resolveLiveEngine(settings.liveDenoiserId, models)
        val offlineTargetId = if (settings.activeDenoiserId == "auto") settings.naturalModelId else settings.activeDenoiserId
        val (resolvedOfflineName, offlineIsFallback) = ModelLabels.resolveOfflineEngine(offlineTargetId, models)
        val engineChipText = when {
            isActive && liveOn && recorderState.liveDenoiseActiveEngine.isNotBlank() &&
                recorderState.liveDenoiseActiveEngine != "Starting…" ->
                recorderState.liveDenoiseActiveEngine
                    .replace(" (Live)", "")
                    .replace("DPDFNet Baseline ", "")
                    .replace("DPDFNet-2 48kHz", "DPDF-2 48k")
                    .replace("DeepFilterNet3 48kHz", "DF3")
                    .let { "Live: $it" }
            liveOn -> "Live: ${if (liveIsFallback) resolvedLiveName else ModelLabels.compactChipName(settings.liveDenoiserId)}"
            autoCleanOn -> "Save: ${if (offlineIsFallback) resolvedOfflineName else ModelLabels.compactChipName(offlineTargetId)}"
            else -> "Off: ${if (offlineIsFallback) resolvedOfflineName else ModelLabels.compactChipName(offlineTargetId)}"
        }
        val engineIsWarning = (liveOn && liveIsFallback) || (!liveOn && offlineIsFallback)
        val chShort = if (settings.channels == 2) "STEREO" else "MONO"
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = colors.surfaceCard.copy(alpha = 0.92f),
                border = BorderStroke(1.2.dp, colors.border),
            ) {
                Text(
                    text = "${settings.exportFormat.name} · ${formatSampleRate(settings.sampleRateHz)} · $chShort",
                    style = MonoMicro,
                    color = colors.textPrimary.copy(alpha = 0.85f),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (engineIsWarning) colors.emberContainer.copy(alpha = 0.72f)
                    else colors.tealContainer.copy(alpha = 0.72f),
                border = BorderStroke(
                    1.2.dp,
                    if (engineIsWarning) colors.ember.copy(alpha = 0.72f)
                    else colors.teal.copy(alpha = 0.72f),
                ),
                modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable(onClick = onOpenEngineSettings),
            ) {
                Text(
                    text = engineChipText,
                    style = MonoMicro,
                    color = if (engineIsWarning) colors.ember else colors.teal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = colors.brassContainer.copy(alpha = 0.72f),
                border = BorderStroke(1.2.dp, colors.brass.copy(alpha = 0.72f)),
                modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable { showInputSheet = true },
            ) {
                Text(
                    text = String.format(Locale.US, "%+.0f dB", recorderState.micGainDb),
                    style = MonoMicro,
                    color = colors.brass,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // 1-tap toggles for Live Denoise & 3-Stage Auto-Clean on Save (single source of truth!)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (liveOn) colors.tealContainer.copy(alpha = 0.78f) else colors.surfaceCard.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, if (liveOn) colors.teal.copy(alpha = 0.7f) else colors.border),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onToggleLiveDenoise(!liveOn) },
            ) {
                Text(
                    text = if (liveOn) "Live Denoise: ON" else "Live Denoise: OFF",
                    style = MonoMicro,
                    color = if (liveOn) colors.teal else colors.textMuted,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (autoCleanOn) colors.brassContainer.copy(alpha = 0.78f) else colors.surfaceCard.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, if (autoCleanOn) colors.brass.copy(alpha = 0.7f) else colors.border),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onToggleAutoDenoise(!autoCleanOn) },
            ) {
                Text(
                    text = if (autoCleanOn) "3-Stage Auto-Clean: ON" else "3-Stage Auto-Clean: OFF",
                    style = MonoMicro,
                    color = if (autoCleanOn) colors.brass else colors.textMuted,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Studio Waveform Stage with live peak readout header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (isRecording) "INPUT WAVEFORM" else "SIGNAL MONITOR",
                style = MonoMicro,
                color = colors.textMuted.copy(alpha = 0.8f),
            )
            Text(
                text = if (isRecording && recorderState.peakDbfs > -90f) {
                    String.format(Locale.US, "PEAK %.1f dB", recorderState.peakDbfs)
                } else {
                    "48 kHz READY"
                },
                style = MonoMicro,
                color = if (recorderState.isClipping) colors.ember else colors.textMuted,
            )
        }

        LiveWaveform(
            amplitudes = recorderState.liveWaveform,
            isRecording = isRecording,
            isPaused = isPaused,
            isClipping = recorderState.isClipping,
            height = 172.dp,
        )

        Spacer(Modifier.height(14.dp))

        // Minimal thin dBFS bar
        DbMeterBar(
            rmsDb = recorderState.rmsDbfs,
            peakDb = recorderState.peakDbfs,
            isClipping = recorderState.isClipping,
            showScale = false,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        if (!recorderState.errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = recorderState.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = colors.ember,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val lastSavedId = recorderState.lastSavedRecordingId
        androidx.compose.animation.AnimatedVisibility(
            visible = !isActive && !isSaving && lastSavedId != null,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            if (lastSavedId != null) {
                Surface(
                    modifier = Modifier.padding(top = 18.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = colors.surfaceCard,
                    border = BorderStroke(1.dp, colors.teal.copy(alpha = 0.45f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(colors.teal),
                        )
                        Text(
                            text = "Saved",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textPrimary,
                        )
                        Text("·", color = colors.textMuted)
                        Text(
                            text = "Clean",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.teal,
                            modifier = Modifier.clickable { onOpenLastSaved(lastSavedId) },
                        )
                        Text("·", color = colors.textMuted)
                        Text(
                            text = "Share",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.brass,
                            modifier = Modifier.clickable { onShareLastSaved(lastSavedId) },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.weight(1.25f))

        // Aligned 3-button studio transport dock
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            // Left: Drop Marker (visible while active)
            Box(
                modifier = Modifier.size(64.dp),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.animation.AnimatedVisibility(visible = isActive, enter = fadeIn(), exit = fadeOut()) {
                    Surface(
                        modifier = Modifier
                            .size(56.dp)
                            .clickable(onClick = onAddMarker),
                        shape = CircleShape,
                        color = colors.surfaceCard,
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.BookmarkAdd,
                                contentDescription = "Drop marker",
                                tint = colors.teal,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }

            // Center: Clean hero Record / Pause / Resume button (no clock dial ticks)
            Box(
                modifier = Modifier.size(96.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isRecording) {
                    val infiniteTransition = rememberInfiniteTransition(label = "recordPulse")
                    val pulseScale by infiniteTransition.animateFloat(
                        initialValue = 1.0f,
                        targetValue = 1.18f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(1400),
                            repeatMode = RepeatMode.Reverse,
                        ),
                        label = "pulseScale",
                    )
                    Box(
                        modifier = Modifier
                            .size(86.dp)
                            .scale(pulseScale)
                            .clip(CircleShape)
                            .border(2.dp, colors.ember.copy(alpha = 0.55f), CircleShape),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(78.dp)
                        .clip(CircleShape)
                        .border(
                            width = 1.5.dp,
                            color = if (isPaused) colors.brass.copy(alpha = 0.9f) else colors.ember.copy(alpha = 0.9f),
                            shape = CircleShape,
                        )
                        .background(
                            when {
                                isRecording -> colors.ember
                                isPaused -> colors.brass
                                else -> colors.ember
                            },
                        )
                        .clickable(enabled = !isSaving) {
                            when {
                                isRecording -> onPauseRecord()
                                isPaused -> onResumeRecord()
                                else -> onStartRecord()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when {
                            isRecording -> Icons.Rounded.Pause
                            isPaused -> Icons.Rounded.PlayArrow
                            else -> Icons.Outlined.Mic
                        },
                        contentDescription = when {
                            isRecording -> "Pause recording"
                            isPaused -> "Resume recording"
                            else -> "Start recording"
                        },
                        tint = if (isPaused) colors.onBrass else colors.onEmber,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }

            // Right: Stop & Save (visible while active)
            Box(
                modifier = Modifier.size(64.dp),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.animation.AnimatedVisibility(visible = isActive, enter = fadeIn(), exit = fadeOut()) {
                    Surface(
                        modifier = Modifier
                            .size(56.dp)
                            .clickable(enabled = !isSaving, onClick = onStopAndSave),
                        shape = CircleShape,
                        color = colors.brass,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = "Stop and save",
                                tint = colors.onBrass,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
            }
        }
        }
    }

    if (showInputSheet) {
        InputControlsSheet(
            recorderState = recorderState,
            settings = settings,
            models = models,
            onMicGainChange = onMicGainChange,
            onToggleLiveMonitor = onToggleLiveMonitor,
            onToggleAutoDenoise = onToggleAutoDenoise,
            onToggleLiveDenoise = onToggleLiveDenoise,
            onDismiss = { showInputSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InputControlsSheet(
    recorderState: RecorderState,
    settings: AppSettings,
    models: List<ModelInfo>,
    onMicGainChange: (Float) -> Unit,
    onToggleLiveMonitor: (Boolean) -> Unit,
    onToggleAutoDenoise: (Boolean) -> Unit,
    onToggleLiveDenoise: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surfaceCard,
        contentColor = colors.textPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Input Controls",
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.textPrimary,
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.border),
                ) {
                    val chLabel = if (settings.channels == 2) "Stereo" else "Mono"
                    Text(
                        text = "${settings.exportFormat.name} · ${formatSampleRate(settings.sampleRateHz)} · $chLabel",
                        style = MonoMicro,
                        color = colors.textMuted,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // Mic Gain slider
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Mic Gain",
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.textPrimary,
                )
                Text(
                    text = String.format(Locale.US, "%+.1f dB", recorderState.micGainDb),
                    style = MonoReadout,
                    color = colors.brass,
                )
            }
            Slider(
                value = recorderState.micGainDb.coerceIn(-12f, 24f),
                onValueChange = onMicGainChange,
                valueRange = -12f..24f,
                colors = SliderDefaults.colors(
                    thumbColor = colors.brass,
                    activeTrackColor = colors.brass,
                    inactiveTrackColor = colors.surfaceHigh,
                ),
            )

            Spacer(Modifier.height(10.dp))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column {
                    SettingsToggleRow(
                        title = "Headphone Monitor",
                        subtitle = "Hear live processed audio",
                        icon = Icons.Outlined.Headphones,
                        iconTint = if (recorderState.liveMonitorEnabled) colors.teal else colors.textMuted,
                        checked = recorderState.liveMonitorEnabled,
                        onCheckedChange = onToggleLiveMonitor,
                        useTeal = true,
                    )
                    if (recorderState.liveMonitorEnabled) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .padding(bottom = 12.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.emberContainer.copy(alpha = 0.7f))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = colors.ember,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Use wired or closed-back headphones to prevent feedback.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onEmberContainer,
                            )
                        }
                    }
                    HairlineDivider()
                    val (liveEngineName, _) = ModelLabels.resolveLiveEngine(settings.liveDenoiserId, models)
                    val liveSpeedNote = when (settings.liveDenoiserId) {
                        "dpdfnet_baseline_int8" -> "~0.27× RT (3.7× faster than live)"
                        "deepfilternet3_onnx" -> "~0.26× RT full-band 48 kHz"
                        "dpdfnet2_16k", "dpdfnet2" -> "~1.50× RT live (drains long takes)"
                        "gtcrn_simple" -> "~0.10× RT ultra-light"
                        "builtin_dsp" -> "Instant built-in DSP"
                        else -> "Live capture"
                    }
                    SettingsToggleRow(
                        title = "Live Denoise ($liveEngineName)",
                        subtitle = "$liveSpeedNote · keeps 48 kHz original",
                        icon = Icons.Outlined.AutoAwesome,
                        iconTint = if (recorderState.liveDenoiseEnabled) colors.teal else colors.textMuted,
                        checked = recorderState.liveDenoiseEnabled,
                        onCheckedChange = onToggleLiveDenoise,
                        useTeal = true,
                    )
                    HairlineDivider()
                    SettingsToggleRow(
                        title = "3-Stage Auto-Clean on Save",
                        subtitle = ModelLabels.autoCleanSummary(settings, models),
                        icon = Icons.Outlined.AutoAwesome,
                        iconTint = if (recorderState.autoDenoiseEnabled) colors.brass else colors.textMuted,
                        checked = recorderState.autoDenoiseEnabled,
                        onCheckedChange = onToggleAutoDenoise,
                    )
                }
            }
        }
    }
}
