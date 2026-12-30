package com.stillvoice.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.widget.Toast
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
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.stillvoice.app.model.AiCousticsModel
import com.stillvoice.app.model.AppSettings
import com.stillvoice.app.model.AudioFormat
import com.stillvoice.app.model.CloudConfig
import com.stillvoice.app.model.CloudHealthResult
import com.stillvoice.app.model.CloudModelMode
import com.stillvoice.app.model.CloudProvider
import com.stillvoice.app.model.ModelDownloadState
import com.stillvoice.app.model.ModelInfo
import com.stillvoice.app.model.SaveDestinationType
import com.stillvoice.app.model.ThemeMode
import com.stillvoice.app.model.VoiceIsolationLevel
import com.stillvoice.app.ui.components.AcousticBackdrop
import com.stillvoice.app.ui.components.BackdropMode
import com.stillvoice.app.ui.components.GroupSectionHeader
import com.stillvoice.app.ui.components.GroupedCard
import com.stillvoice.app.ui.components.HairlineDivider
import com.stillvoice.app.ui.components.SegmentedOption
import com.stillvoice.app.ui.components.SegmentedPillRow
import com.stillvoice.app.ui.components.SettingsActionRow
import com.stillvoice.app.ui.components.SettingsToggleRow
import com.stillvoice.app.ui.components.StillVoiceMark
import com.stillvoice.app.ui.theme.MonoMicro
import com.stillvoice.app.ui.theme.StillVoiceTheme
import com.stillvoice.app.ui.util.ModelLabels
import com.stillvoice.app.ui.util.formatBytes
import com.stillvoice.app.ui.util.formatSampleRate

private enum class SettingsSheetType { NONE, RECORDING_DEFAULTS, AI_MODELS, MODEL_COMPARE, CLOUD_STUDIO }

/**
 * Calm grouped Settings screen with clean primary AI Models list,
 * collapsible Optional Developer Plugins, and complete Modal + ai-coustics Cloud Studio sheet.
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    models: List<ModelInfo>,
    isAiRuntimeAvailable: Boolean,
    cloudHealthResult: CloudHealthResult?,
    isTestingCloud: Boolean,
    onPickDefaultFolder: () -> Unit,
    onResetDefaultFolder: () -> Unit,
    onUpdateAudioDefaults: (format: AudioFormat, sampleRateHz: Int, bitrateKbps: Int, channels: Int) -> Unit,
    onToggleAutoDenoise: (Boolean) -> Unit,
    onToggleLiveDenoiseOnRecord: (Boolean) -> Unit = {},
    onDefaultIsolationChange: (VoiceIsolationLevel) -> Unit = {},
    onToggleAutoEmptyTrash: (Boolean) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onActiveDenoiserChange: (String) -> Unit,
    onLiveDenoiserChange: (String) -> Unit = {},
    onNaturalModelChange: (String) -> Unit = {},
    onStrongModelChange: (String) -> Unit = {},
    onIsolationBackendChange: (String) -> Unit = {},
    onResetToBestDefaults: () -> Unit = {},
    onDownloadModel: (String) -> Unit,
    onDeleteModel: (String) -> Unit,
    onSaveCloudConfig: (CloudConfig) -> Unit,
    onTestCloudConnection: (CloudConfig) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = StillVoiceTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var activeSheet by remember { mutableStateOf(SettingsSheetType.NONE) }
    var showResetDialog by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    var isBatteryUnrestricted by remember {
        mutableStateOf(isIgnoringBatteryOptimizations(context))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isBatteryUnrestricted = isIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val readyModelCount = models.count { it.state == ModelDownloadState.READY }
    val chLabel = if (settings.channels == 2) "Stereo" else "Mono"
    val (resolvedLiveName, liveFallback) = ModelLabels.resolveLiveEngine(settings.liveDenoiserId, models)
    val (_, offlineFallback) = ModelLabels.resolveOfflineEngine(settings.activeDenoiserId, models)
    val activeEngineSummary = "${ModelLabels.compactChipName(settings.liveDenoiserId)} · ${ModelLabels.compactChipName(settings.activeDenoiserId)}"
    val liveSpeedShort = when (settings.liveDenoiserId) {
        "dpdfnet_baseline_int8" -> "~0.27× RT"
        "deepfilternet3_onnx" -> "~0.26× RT"
        "dpdfnet2_16k", "dpdfnet2" -> "~1.50× RT live"
        "gtcrn_simple" -> "~0.10× RT"
        "builtin_dsp" -> "Instant DSP"
        else -> "Live"
    }
    val autoCleanShort = buildString {
        val targetId = if (settings.activeDenoiserId == "auto") settings.naturalModelId else settings.activeDenoiserId
        append(ModelLabels.compactChipName(targetId))
        append(" + ")
        val (vadName, _) = ModelLabels.resolveVadBackend(settings.isolationBackend, models)
        append(vadName)
        append(" + Clear")
    }

    AcousticBackdrop(
        mode = BackdropMode.IDLE,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(scroll)
                .padding(horizontal = 24.dp, vertical = 16.dp),
        ) {
            // Sleek top brand strip
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 18.dp),
                shape = RoundedCornerShape(16.dp),
                color = colors.surfaceCard.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, colors.border),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StillVoiceMark(size = 28.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "StillVoice",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = "v1.0.0",
                            style = MonoMicro,
                            color = colors.textMuted,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (isAiRuntimeAvailable) colors.tealContainer.copy(alpha = 0.8f)
                                else colors.brassContainer.copy(alpha = 0.8f),
                            )
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (isAiRuntimeAvailable) colors.teal else colors.brass),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (isAiRuntimeAvailable) "AI Ready" else "DSP",
                            style = MonoMicro,
                            color = if (isAiRuntimeAvailable) colors.onTealContainer else colors.onBrassContainer,
                        )
                    }
                }
            }

            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineLarge,
                color = colors.textPrimary,
            )
            Spacer(Modifier.height(20.dp))

            // STORAGE
            GroupSectionHeader("Storage")
            GroupedCard {
                SettingsActionRow(
                    title = "Default Save Folder",
                    subtitle = settings.saveDestination.displayPath,
                    icon = Icons.Outlined.Folder,
                    iconTint = if (settings.saveDestination.type == SaveDestinationType.SAF_TREE) colors.brass else colors.textMuted,
                    onClick = onPickDefaultFolder,
                )
                if (settings.saveDestination.type == SaveDestinationType.SAF_TREE) {
                    HairlineDivider()
                    SettingsActionRow(
                        title = "Reset to Recordings/StillVoice",
                        icon = Icons.Outlined.Restore,
                        showChevron = false,
                        onClick = onResetDefaultFolder,
                    )
                }
                HairlineDivider()
                SettingsToggleRow(
                    title = "Auto-Empty Recycle Bin",
                    subtitle = "After ${settings.autoEmptyTrashDays} days",
                    icon = Icons.Outlined.DeleteSweep,
                    checked = settings.autoEmptyTrashEnabled,
                    onCheckedChange = onToggleAutoEmptyTrash,
                )
                HairlineDivider()
                SettingsActionRow(
                    title = "Background Battery",
                    subtitle = if (isBatteryUnrestricted) "Ready for long takes" else "Tap to allow unrestricted",
                    value = if (isBatteryUnrestricted) "Unrestricted" else "Optimized",
                    icon = Icons.Outlined.BatterySaver,
                    iconTint = if (isBatteryUnrestricted) colors.teal else colors.brass,
                    onClick = { openBatteryUnrestrictedSettings(context) },
                )
            }

            Spacer(Modifier.height(20.dp))

            // RECORDING DEFAULTS
            GroupSectionHeader("Recording Defaults")
            GroupedCard {
                SettingsActionRow(
                    title = "Audio Format",
                    value = "${settings.exportFormat.name} · ${formatSampleRate(settings.sampleRateHz)} · $chLabel",
                    icon = Icons.Outlined.GraphicEq,
                    onClick = { activeSheet = SettingsSheetType.RECORDING_DEFAULTS },
                )
                HairlineDivider()
                SettingsToggleRow(
                    title = "Live Denoise on Record",
                    subtitle = if (liveFallback) "Using $resolvedLiveName" else "${ModelLabels.compactChipName(settings.liveDenoiserId)} · $liveSpeedShort",
                    icon = Icons.Outlined.AutoAwesome,
                    iconTint = if (liveFallback && settings.liveDenoiseOnRecord) colors.ember
                        else if (settings.liveDenoiseOnRecord) colors.teal
                        else colors.textMuted,
                    checked = settings.liveDenoiseOnRecord,
                    onCheckedChange = onToggleLiveDenoiseOnRecord,
                    useTeal = true,
                )
                HairlineDivider()
                SettingsToggleRow(
                    title = "3-Stage Auto-Clean on Save",
                    subtitle = autoCleanShort,
                    icon = Icons.Outlined.AutoAwesome,
                    iconTint = if (offlineFallback && settings.autoDenoiseOnSave) colors.ember
                        else if (settings.autoDenoiseOnSave) colors.brass
                        else colors.textMuted,
                    checked = settings.autoDenoiseOnSave,
                    onCheckedChange = onToggleAutoDenoise,
                )
                HairlineDivider()
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        text = "DEFAULT VOICE ISOLATION",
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
                        selected = settings.defaultIsolationLevel,
                        onSelect = onDefaultIsolationChange,
                        useTealAccent = settings.defaultIsolationLevel != VoiceIsolationLevel.OFF,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // NOISE REDUCTION AI
            GroupSectionHeader("Noise Reduction AI")
            GroupedCard {
                SettingsActionRow(
                    title = "AI Models & Engine",
                    value = activeEngineSummary,
                    icon = Icons.Outlined.Memory,
                    iconTint = if (isAiRuntimeAvailable || readyModelCount > 0) colors.teal else colors.textMuted,
                    onClick = { activeSheet = SettingsSheetType.AI_MODELS },
                )
                HairlineDivider()
                SettingsActionRow(
                    title = "Model Comparison",
                    subtitle = "Power, runtime & efficiency",
                    value = "Compare",
                    icon = Icons.Outlined.CompareArrows,
                    iconTint = colors.brass,
                    onClick = { activeSheet = SettingsSheetType.MODEL_COMPARE },
                )
            }

            Spacer(Modifier.height(20.dp))

            // CLOUD STUDIO
            GroupSectionHeader("Cloud Studio")
            GroupedCard {
                SettingsActionRow(
                    title = "Cloud Studio",
                    subtitle = settings.cloudConfig.provider.displayName,
                    value = when {
                        !settings.cloudConfig.isConfigured -> "Setup"
                        !settings.cloudConfig.privacyConsentGranted -> "Paused"
                        else -> "Ready"
                    },
                    icon = Icons.Outlined.Cloud,
                    iconTint = if (settings.cloudConfig.isConfigured && settings.cloudConfig.privacyConsentGranted) {
                        colors.brass
                    } else {
                        colors.textMuted
                    },
                    onClick = { activeSheet = SettingsSheetType.CLOUD_STUDIO },
                )
            }

            Spacer(Modifier.height(20.dp))

            // APPEARANCE
            GroupSectionHeader("Appearance")
            GroupedCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(bottom = 12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DarkMode,
                            contentDescription = null,
                            tint = colors.textMuted,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(14.dp))
                        Text("Theme", style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                    }
                    SegmentedPillRow(
                        options = listOf(
                            SegmentedOption(ThemeMode.DARK, "Dark"),
                            SegmentedOption(ThemeMode.LIGHT, "Light"),
                            SegmentedOption(ThemeMode.SYSTEM, "System"),
                        ),
                        selected = settings.themeMode,
                        onSelect = onThemeModeChange,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            GroupSectionHeader("Defaults")
            GroupedCard {
                SettingsActionRow(
                    title = "Reset to Best Defaults",
                    subtitle = "WAV 48k · INT8 live · DPDF-2 48k",
                    icon = Icons.Outlined.Restore,
                    iconTint = colors.brass,
                    showChevron = false,
                    onClick = { showResetDialog = true },
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            containerColor = colors.surfaceCard,
            title = { Text("Reset to Best Defaults?", color = colors.textPrimary) },
            text = {
                Text(
                    "WAV 48 kHz Mono · 0 dB · Live INT8 ON · Offline DPDFNet-2 48k · TEN VAD Quiet · 100% wet.\n\n" +
                        "Cloud keys, Save Folder, and Theme stay unchanged.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetDialog = false
                        onResetToBestDefaults()
                    },
                ) {
                    Text("Reset", color = colors.brass)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text("Cancel", color = colors.textMuted)
                }
            },
        )
    }

    when (activeSheet) {
        SettingsSheetType.RECORDING_DEFAULTS -> RecordingDefaultsSheet(
            settings = settings,
            onSave = { fmt, sr, br, ch ->
                onUpdateAudioDefaults(fmt, sr, br, ch)
                activeSheet = SettingsSheetType.NONE
            },
            onDismiss = { activeSheet = SettingsSheetType.NONE },
        )

        SettingsSheetType.AI_MODELS -> AiModelsSheet(
            models = models,
            isAiRuntimeAvailable = isAiRuntimeAvailable,
            activeDenoiserId = settings.activeDenoiserId,
            liveDenoiserId = settings.liveDenoiserId,
            naturalModelId = settings.naturalModelId,
            strongModelId = settings.strongModelId,
            isolationBackend = settings.isolationBackend,
            onActiveDenoiserChange = onActiveDenoiserChange,
            onLiveDenoiserChange = onLiveDenoiserChange,
            onNaturalModelChange = onNaturalModelChange,
            onStrongModelChange = onStrongModelChange,
            onIsolationBackendChange = onIsolationBackendChange,
            onDownload = onDownloadModel,
            onDelete = onDeleteModel,
            onDismiss = { activeSheet = SettingsSheetType.NONE },
        )

        SettingsSheetType.MODEL_COMPARE -> ModelComparisonSheet(
            onDismiss = { activeSheet = SettingsSheetType.NONE },
        )

        SettingsSheetType.CLOUD_STUDIO -> CloudStudioSheet(
            config = settings.cloudConfig,
            healthResult = cloudHealthResult,
            isTesting = isTestingCloud,
            onSave = onSaveCloudConfig,
            onTest = onTestCloudConnection,
            onDismiss = { activeSheet = SettingsSheetType.NONE },
        )

        SettingsSheetType.NONE -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordingDefaultsSheet(
    settings: AppSettings,
    onSave: (AudioFormat, Int, Int, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    var format by remember { mutableStateOf(settings.exportFormat) }
    var sampleRate by remember { mutableStateOf(settings.sampleRateHz) }
    var bitrate by remember { mutableStateOf(settings.bitrateKbps) }
    var channels by remember { mutableStateOf(settings.channels) }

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
            Text("Recording Defaults", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
            Spacer(Modifier.height(18.dp))

            Text("FORMAT", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            Spacer(Modifier.height(8.dp))
            SegmentedPillRow(
                options = listOf(
                    SegmentedOption(AudioFormat.WAV, "WAV · Lossless"),
                    SegmentedOption(AudioFormat.M4A, "M4A · AAC"),
                ),
                selected = format,
                onSelect = { format = it },
            )

            Spacer(Modifier.height(16.dp))
            Text("SAMPLE RATE", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            Spacer(Modifier.height(8.dp))
            SegmentedPillRow(
                options = listOf(
                    SegmentedOption(48_000, "48 kHz"),
                    SegmentedOption(44_100, "44.1 kHz"),
                ),
                selected = sampleRate,
                onSelect = { sampleRate = it },
            )

            Spacer(Modifier.height(16.dp))
            Text("CHANNELS", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            Spacer(Modifier.height(8.dp))
            SegmentedPillRow(
                options = listOf(
                    SegmentedOption(1, "Mono"),
                    SegmentedOption(2, "Stereo"),
                ),
                selected = channels,
                onSelect = { channels = it },
            )

            if (format == AudioFormat.M4A) {
                Spacer(Modifier.height(16.dp))
                Text("AAC BITRATE", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                Spacer(Modifier.height(8.dp))
                SegmentedPillRow(
                    options = listOf(
                        SegmentedOption(128, "128k"),
                        SegmentedOption(192, "192k"),
                        SegmentedOption(256, "256k"),
                    ),
                    selected = bitrate,
                    onSelect = { bitrate = it },
                )
            }

            Spacer(Modifier.height(24.dp))
            Button(
                onClick = { onSave(format, sampleRate, bitrate, channels) },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.brass, contentColor = colors.onBrass),
            ) {
                Text("Apply Defaults")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiModelsSheet(
    models: List<ModelInfo>,
    isAiRuntimeAvailable: Boolean,
    activeDenoiserId: String,
    liveDenoiserId: String,
    naturalModelId: String,
    strongModelId: String,
    isolationBackend: String,
    onActiveDenoiserChange: (String) -> Unit,
    onLiveDenoiserChange: (String) -> Unit,
    onNaturalModelChange: (String) -> Unit,
    onStrongModelChange: (String) -> Unit,
    onIsolationBackendChange: (String) -> Unit,
    onDownload: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    var infoModel by remember { mutableStateOf<ModelInfo?>(null) }
    var showStageOverrides by remember { mutableStateOf(false) }
    var showDevPlugins by remember { mutableStateOf(false) }

    val primaryModels = remember(models) { models.filter { !it.isDeveloperPlugin } }
    val devPlugins = remember(models) { models.filter { it.isDeveloperPlugin } }
    val (resolvedLive, liveFallback) = ModelLabels.resolveLiveEngine(liveDenoiserId, models)
    val (resolvedOffline, offlineFallback) = ModelLabels.resolveOfflineEngine(activeDenoiserId, models)
    val (resolvedVad, vadReady) = ModelLabels.resolveVadBackend(isolationBackend, models)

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
                Text("AI Models & Engine", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (isAiRuntimeAvailable) colors.tealContainer.copy(alpha = 0.7f)
                            else colors.emberContainer.copy(alpha = 0.7f),
                        )
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (isAiRuntimeAvailable) colors.teal else colors.ember),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = if (isAiRuntimeAvailable) "ORT Ready" else "DSP Only",
                        style = MonoMicro,
                        color = if (isAiRuntimeAvailable) colors.onTealContainer else colors.onEmberContainer,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // 1. LIVE DENOISER (only models that can actually run live)
            Text("LIVE DENOISER", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            Spacer(Modifier.height(8.dp))
            CompactChipRow(
                options = listOf(
                    "dpdfnet_baseline_int8" to "INT8 · Best",
                    "deepfilternet3_onnx" to "DF3",
                    "dpdfnet2_16k" to "DPDF-2 16k*",
                    "gtcrn_simple" to "GTCRN",
                    "builtin_dsp" to "DSP",
                ),
                selected = liveDenoiserId,
                onSelect = onLiveDenoiserChange,
                useTeal = liveDenoiserId != "builtin_dsp",
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = if (liveFallback) {
                    "Missing — using $resolvedLive"
                } else {
                    ModelLabels.liveEngineGuide(liveDenoiserId)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (liveFallback) colors.ember else colors.textMuted,
            )

            Spacer(Modifier.height(16.dp))

            // 2. OFFLINE DENOISER
            Text("OFFLINE DENOISER", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            Spacer(Modifier.height(8.dp))
            CompactChipRow(
                options = listOf(
                    "dpdfnet2_48khz_hr" to "DPDF-2 48k",
                    "deepfilternet3_onnx" to "DF3",
                    "dpdfnet2_16k" to "DPDF-2 16k",
                    "dpdfnet_baseline_int8" to "INT8",
                    "dpdfnet8_48khz_hr" to "DPDF-8",
                    "auto" to "Auto",
                    "builtin_dsp" to "DSP",
                ),
                selected = activeDenoiserId,
                onSelect = onActiveDenoiserChange,
                useTeal = activeDenoiserId != "builtin_dsp",
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = if (offlineFallback) {
                    "Not downloaded — using $resolvedOffline"
                } else {
                    ModelLabels.offlineEngineGuide(activeDenoiserId)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (offlineFallback) colors.ember else colors.textMuted,
            )

            Spacer(Modifier.height(12.dp))
            HairlineDivider(modifier = Modifier.padding(horizontal = 0.dp))

            // 3. Collapsible per-stage overrides (keeps default view clean!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showStageOverrides = !showStageOverrides }
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Stage overrides & pause detector",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "VAD: $resolvedVad",
                        style = MonoMicro,
                        color = if (vadReady) colors.textMuted else colors.ember,
                    )
                }
                Icon(
                    imageVector = if (showStageOverrides) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = colors.textMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
            AnimatedVisibility(visible = showStageOverrides) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.border),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("Natural (Clean)", style = MaterialTheme.typography.labelMedium, color = colors.textPrimary)
                        Spacer(Modifier.height(6.dp))
                        CompactChipRow(
                            options = listOf(
                                "auto" to "Same as Offline",
                                "dpdfnet2_48khz_hr" to "DPDF-2 48k",
                                "deepfilternet3_onnx" to "DF3",
                                "dpdfnet2_16k" to "DPDF-2 16k",
                                "dpdfnet_baseline_int8" to "INT8",
                                "builtin_dsp" to "DSP",
                            ),
                            selected = naturalModelId,
                            onSelect = onNaturalModelChange,
                            useTeal = naturalModelId != "builtin_dsp",
                        )

                        Spacer(Modifier.height(12.dp))
                        Text("Strong", style = MaterialTheme.typography.labelMedium, color = colors.textPrimary)
                        Spacer(Modifier.height(6.dp))
                        CompactChipRow(
                            options = listOf(
                                "auto" to "Same as Offline",
                                "dpdfnet2_48khz_hr" to "DPDF-2 48k",
                                "dpdfnet8_48khz_hr" to "DPDF-8",
                                "deepfilternet3_onnx" to "DF3",
                                "dpdfnet2_16k" to "DPDF-2 16k",
                                "dpdfnet_baseline_int8" to "INT8",
                            ),
                            selected = strongModelId,
                            onSelect = onStrongModelChange,
                            useTeal = strongModelId != "builtin_dsp",
                        )

                        Spacer(Modifier.height(12.dp))
                        Text("Quiet / Silent Pause Detector", style = MaterialTheme.typography.labelMedium, color = colors.textPrimary)
                        Spacer(Modifier.height(6.dp))
                        SegmentedPillRow(
                            options = listOf(
                                SegmentedOption("ten_vad", "TEN VAD"),
                                SegmentedOption("silero_vad", "Silero VAD"),
                                SegmentedOption("rms_gate", "RMS Gate"),
                            ),
                            selected = if (isolationBackend == "auto") "ten_vad" else isolationBackend,
                            onSelect = onIsolationBackendChange,
                            useTealAccent = isolationBackend != "rms_gate",
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (!vadReady) {
                                "Selected VAD not downloaded — using $resolvedVad"
                            } else when (isolationBackend) {
                                "silero_vad" -> "32 ms neural speech detector · <1 s/min (212 KB)"
                                "rms_gate" -> "Zero-download RMS+ZCR gate · instant"
                                else -> "16 ms neural speech detector · <0.5 s/min (126 KB)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (!vadReady) colors.ember else colors.textMuted,
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text("MODELS", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            Spacer(Modifier.height(4.dp))

            if (primaryModels.isEmpty()) {
                Text(
                    "Model catalog loading…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                primaryModels.forEachIndexed { idx, model ->
                    val isLiveActive = model.id == liveDenoiserId
                    val isOfflineActive = model.id == activeDenoiserId
                    val isVadActive = (model.id == "ten_vad_int8" && (isolationBackend == "ten_vad" || isolationBackend == "auto")) ||
                        (model.id == "silero_vad_int8" && isolationBackend == "silero_vad")
                    val activeLabel = when {
                        isLiveActive && isOfflineActive -> "Live+Off"
                        isLiveActive -> "Live"
                        isOfflineActive -> "Offline"
                        isVadActive && model.state == ModelDownloadState.READY -> "VAD"
                        else -> null
                    }
                    ModelCatalogRow(
                        model = model,
                        activeBadgeLabel = activeLabel,
                        onSelect = {
                            when (model.id) {
                                "ten_vad_int8" -> onIsolationBackendChange("ten_vad")
                                "silero_vad_int8" -> onIsolationBackendChange("silero_vad")
                                "dpdfnet_baseline_int8", "gtcrn_simple" -> onLiveDenoiserChange(model.id)
                                else -> onActiveDenoiserChange(model.id)
                            }
                        },
                        onDownload = { onDownload(model.id) },
                        onDelete = { onDelete(model.id) },
                        onInfo = { infoModel = model },
                    )
                    if (idx < primaryModels.lastIndex) HairlineDivider()
                }
            }

            // Collapsed Optional Developer Plugins footer
            if (devPlugins.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                HairlineDivider(modifier = Modifier.padding(horizontal = 0.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showDevPlugins = !showDevPlugins }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Optional Developer Plugins (${devPlugins.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textMuted,
                    )
                    Icon(
                        imageVector = if (showDevPlugins) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = colors.textMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
                AnimatedVisibility(visible = showDevPlugins) {
                    Column {
                        devPlugins.forEachIndexed { idx, model ->
                            ModelCatalogRow(
                                model = model,
                                activeBadgeLabel = if (model.id == activeDenoiserId) "Offline" else null,
                                onSelect = {
                                    if (model.state == ModelDownloadState.READY) {
                                        onActiveDenoiserChange(model.id)
                                    } else {
                                        infoModel = model
                                    }
                                },
                                onDownload = { onDownload(model.id) },
                                onDelete = { onDelete(model.id) },
                                onInfo = { infoModel = model },
                            )
                            if (idx < devPlugins.lastIndex) HairlineDivider()
                        }
                    }
                }
            }
        }
    }

    infoModel?.let { model ->
        PluginInfoDialog(
            model = model,
            onDismiss = { infoModel = null },
        )
    }
}

@Composable
private fun CompactChipRow(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    useTeal: Boolean = true,
) {
    val colors = StillVoiceTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { (id, label) ->
            val isSelected = id == selected
            val shape = RoundedCornerShape(999.dp)
            val bg = when {
                isSelected && useTeal -> colors.teal
                isSelected -> colors.brass
                else -> colors.surfaceElevated
            }
            val fg = when {
                isSelected && useTeal -> colors.onTeal
                isSelected -> colors.onBrass
                else -> colors.textMuted
            }
            Box(
                modifier = Modifier
                    .clip(shape)
                    .background(bg)
                    .border(1.dp, if (isSelected) bg else colors.border, shape)
                    .clickable { onSelect(id) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ModelCatalogRow(
    model: ModelInfo,
    activeBadgeLabel: String? = null,
    onSelect: () -> Unit = {},
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onInfo: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    val isSelected = activeBadgeLabel != null
    val roleTag = ModelLabels.roleTag(model)
    val isPlugin = model.state == ModelDownloadState.EXTERNAL_PLUGIN_INFO
    val whenAndTime = ModelLabels.modelWhenAndTime(model.id)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (isSelected) colors.tealContainer.copy(alpha = 0.25f) else androidx.compose.ui.graphics.Color.Transparent)
                .clickable {
                    when {
                        model.state == ModelDownloadState.READY -> onSelect()
                        !isPlugin && (model.state == ModelDownloadState.NOT_DOWNLOADED || model.state == ModelDownloadState.ERROR) -> onDownload()
                        else -> onInfo()
                    }
                }
                .padding(vertical = 12.dp, horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isSelected) colors.teal else colors.textPrimary,
                    )
                    Text(
                        text = activeBadgeLabel ?: roleTag,
                        style = MonoMicro,
                        color = if (isSelected) colors.onTeal else if (isPlugin) colors.brass else colors.teal,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (isSelected) colors.teal
                                else if (isPlugin) colors.brassContainer.copy(alpha = 0.8f)
                                else colors.tealContainer.copy(alpha = 0.8f),
                            )
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    "${formatSampleRate(model.sampleRateHz)} · ${formatBytes(model.expectedSizeBytes)} · ${model.license}",
                    style = MonoMicro,
                    color = colors.textMuted,
                )
                if (whenAndTime.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = whenAndTime,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary.copy(alpha = 0.88f),
                    )
                } else {
                    Spacer(Modifier.height(2.dp))
                    Text(model.subtitle, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                }
            }
            Spacer(Modifier.width(4.dp))
            when (model.state) {
                ModelDownloadState.READY -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onInfo, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Outlined.Info, "Model details", tint = colors.textMuted, modifier = Modifier.size(17.dp))
                        }
                        IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Outlined.DeleteOutline, "Delete model", tint = colors.textMuted, modifier = Modifier.size(17.dp))
                        }
                    }
                }
                ModelDownloadState.DOWNLOADING, ModelDownloadState.VERIFYING -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = colors.teal,
                    )
                }
                ModelDownloadState.EXTERNAL_PLUGIN_INFO -> {
                    TextButton(onClick = onInfo) {
                        Icon(Icons.Outlined.Info, null, tint = colors.brass, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Info", color = colors.brass)
                    }
                }
                ModelDownloadState.NOT_DOWNLOADED, ModelDownloadState.ERROR -> {
                    TextButton(onClick = onDownload) {
                        Icon(Icons.Outlined.Download, null, tint = colors.brass, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Get", color = colors.brass)
                    }
                }
            }
        }
        if (model.state == ModelDownloadState.DOWNLOADING || model.state == ModelDownloadState.VERIFYING) {
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { model.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(999.dp)),
                color = colors.teal,
                trackColor = colors.surfaceElevated,
            )
        }
        if (!model.errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(model.errorMessage, style = MaterialTheme.typography.bodySmall, color = colors.ember)
        }
    }
}

@Composable
private fun PluginInfoDialog(
    model: ModelInfo,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    val context = LocalContext.current
    val lower = model.id.lowercase()

    val (githubUrl, summaryText, setupSteps) = when {
        lower.contains("voxlock") -> Triple(
            "https://github.com/arbazsiddiqui/voxlock",
            "VoxLock performs target-speaker voice isolation (16 kHz, Apache-2.0) to pull one speaker out of multi-voice crowds.",
            "Optional heavy model (~72 MB INT8). Best for noisy multi-speaker environments rather than single-voice studio recording.",
        )
        lower.contains("deepfilter") -> Triple(
            "https://github.com/Rikorose/DeepFilterNet",
            "DeepFilterNet3 is a high-quality 48 kHz speech denoiser (MIT/Apache-2.0) running via a separate native Rust library (libDF).",
            "Supported in our optional native-rust/ guide. Build libdf.so with cargo-ndk for 16 KB ELF alignment, or use DPDFNet-2 / GTCRN directly.",
        )
        else -> Triple(
            model.downloadUrl ?: "https://github.com/k2-fsa/sherpa-onnx",
            model.subtitle,
            "Sample rate: ${formatSampleRate(model.sampleRateHz)} · Size: ${formatBytes(model.expectedSizeBytes)} · License: ${model.license}.",
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceCard,
        title = { Text(model.displayName, color = colors.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(summaryText, style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                Text(setupSteps, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
                Text(
                    "${formatSampleRate(model.sampleRateHz)} · ${formatBytes(model.expectedSizeBytes)} · ${model.license}",
                    style = MonoMicro,
                    color = colors.teal,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(githubUrl)))
                    }
                    onDismiss()
                },
            ) {
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, tint = colors.brass, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("Open GitHub", color = colors.brass)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = colors.textMuted)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CloudStudioSheet(
    config: CloudConfig,
    healthResult: CloudHealthResult?,
    isTesting: Boolean,
    onSave: (CloudConfig) -> Unit,
    onTest: (CloudConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    val context = LocalContext.current

    var provider by remember(config.provider) { mutableStateOf(config.provider) }
    var url by remember(config.baseUrl) { mutableStateOf(config.baseUrl) }
    var apiKey by remember(config.apiKey) { mutableStateOf(config.apiKey) }
    var showModalKey by remember { mutableStateOf(false) }
    var cloudModelMode by remember(config.cloudModelMode) { mutableStateOf(config.cloudModelMode) }
    var aicKey by remember(config.aiCousticsLicenseKey) { mutableStateOf(config.aiCousticsLicenseKey) }
    var showAicKey by remember { mutableStateOf(false) }
    var aicModel by remember(config.aiCousticsModel) { mutableStateOf(config.aiCousticsModel) }
    var consent by remember(config.privacyConsentGranted) { mutableStateOf(config.privacyConsentGranted) }
    var showSetupGuide by remember { mutableStateOf(false) }

    fun currentDraft() = CloudConfig(
        baseUrl = url.trim(),
        apiKey = apiKey.trim(),
        privacyConsentGranted = consent,
        provider = provider,
        cloudModelMode = cloudModelMode,
        aiCousticsLicenseKey = aicKey.trim(),
        aiCousticsModel = aicModel,
    )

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
            Text("Cloud Studio", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
            Spacer(Modifier.height(14.dp))

            // Provider toggle: Free Cloud (No Key) | Modal | ai-coustics
            SegmentedPillRow(
                options = listOf(
                    SegmentedOption(CloudProvider.FREE_HF_SPACE, "Free Cloud (No Key)"),
                    SegmentedOption(CloudProvider.MODAL, "Modal"),
                    SegmentedOption(CloudProvider.AI_COUSTICS, "ai-coustics"),
                ),
                selected = provider,
                onSelect = { provider = it },
                useTealAccent = provider != CloudProvider.MODAL,
            )

            Spacer(Modifier.height(16.dp))

            if (provider == CloudProvider.FREE_HF_SPACE) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.teal.copy(alpha = 0.45f)),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Public HuggingFace Space",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.teal,
                        )
                        Text(
                            text = "No API key needed · ~5–15 s/min. Leave blank for default Space.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Custom HF Space URL (Optional)") },
                    placeholder = { Text("https://drewthomasson-deepfilternet2-no-limit.hf.space") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                // Shared Modal Endpoint URL
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Modal Endpoint URL") },
                    placeholder = { Text("https://your-app.modal.run") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))

                // Modal API Key (always optional/available for gateway auth)
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("Modal API Key") },
                    singleLine = true,
                    visualTransformation = if (showModalKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showModalKey = !showModalKey }) {
                            Icon(
                                if (showModalKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = "Toggle visibility",
                                tint = colors.textMuted,
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(14.dp))
            }

            if (provider == CloudProvider.MODAL) {
                Text("CLOUD MODEL", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                Spacer(Modifier.height(8.dp))
                SegmentedPillRow(
                    options = listOf(
                        SegmentedOption(CloudModelMode.RESEMBLE.id, "Resemble"),
                        SegmentedOption(CloudModelMode.MOSSFORMER.id, "MossFormer"),
                        SegmentedOption(CloudModelMode.DEEPFILTER.id, "DeepFilter"),
                    ),
                    selected = cloudModelMode,
                    onSelect = { cloudModelMode = it },
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    text = CloudModelMode.fromId(cloudModelMode).let { "${it.summary} · ${it.estTimePerMin}" },
                    style = MonoMicro,
                    color = colors.textMuted,
                )

                // Collapsible 3-step Modal deploy guide with Copy button
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showSetupGuide = !showSetupGuide }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("3-Step Modal Setup Guide", style = MaterialTheme.typography.labelMedium, color = colors.brass)
                    Icon(
                        if (showSetupGuide) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        null,
                        tint = colors.brass,
                        modifier = Modifier.size(18.dp),
                    )
                }
                AnimatedVisibility(visible = showSetupGuide) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.surfaceElevated,
                        border = BorderStroke(1.dp, colors.border),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("1. Free account at modal.com (\$30/mo credit)", style = MaterialTheme.typography.bodySmall, color = colors.textPrimary)
                            Text("2. Run deploy command in cloud-modal/", style = MaterialTheme.typography.bodySmall, color = colors.textPrimary)
                            Text("3. Paste your printed URL & secret key above", style = MaterialTheme.typography.bodySmall, color = colors.textPrimary)
                            Spacer(Modifier.height(4.dp))
                            OutlinedButton(
                                onClick = {
                                    val cmd = "cd clearvoice-studio/cloud-modal && modal setup && modal deploy app.py"
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("Modal Deploy", cmd))
                                    Toast.makeText(context, "Deploy command copied", Toast.LENGTH_SHORT).show()
                                },
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(1.dp, colors.brass.copy(alpha = 0.55f)),
                            ) {
                                Icon(Icons.Outlined.ContentCopy, null, tint = colors.brass, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Copy Deploy Command", color = colors.brass, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            } else if (provider == CloudProvider.AI_COUSTICS) {
                // ai-coustics section
                OutlinedTextField(
                    value = aicKey,
                    onValueChange = { aicKey = it },
                    label = { Text("ai-coustics License Key") },
                    singleLine = true,
                    visualTransformation = if (showAicKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showAicKey = !showAicKey }) {
                            Icon(
                                if (showAicKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = "Toggle visibility",
                                tint = colors.textMuted,
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Text("AI-COUSTICS MODEL", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                Spacer(Modifier.height(8.dp))
                SegmentedPillRow(
                    options = listOf(
                        SegmentedOption(AiCousticsModel.QUAIL_VOICE_FOCUS.id, "Quail Focus"),
                        SegmentedOption(AiCousticsModel.SPARROW.id, "Sparrow"),
                    ),
                    selected = aicModel,
                    onSelect = { aicModel = it },
                    useTealAccent = true,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Runs through your Modal endpoint (mode=aicoustics) with strict zero-retention key pass-through. Never logged or stored on server.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                )
                TextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://ai-coustics.com")))
                        }
                    },
                ) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, tint = colors.teal, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Get 30-day trial at ai-coustics.com", color = colors.teal, style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
            ) {
                SettingsToggleRow(
                    title = "Allow Cloud Upload",
                    subtitle = "Only when you tap Enhance with Cloud",
                    checked = consent,
                    onCheckedChange = { consent = it },
                )
            }

            if (healthResult != null) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (healthResult.ok) "✓ ${healthResult.message} (${healthResult.latencyMs} ms)" else "✕ ${healthResult.message}",
                    style = MonoMicro,
                    color = if (healthResult.ok) colors.teal else colors.ember,
                )
            }

            Spacer(Modifier.height(18.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    enabled = !isTesting && (provider == CloudProvider.FREE_HF_SPACE || url.isNotBlank()),
                    onClick = { onTest(currentDraft()) },
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.height(48.dp),
                ) {
                    Text(if (isTesting) "Testing…" else "Test", color = colors.textPrimary)
                }
                Button(
                    onClick = {
                        onSave(currentDraft())
                        onDismiss()
                    },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.brass, contentColor = colors.onBrass),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) {
                    Text("Save")
                }
            }
        }
    }
}

private data class ModelCompareEntry(
    val name: String,
    val badge: String,
    val runtime: String,
    val size: String,
    val power: Int,
    val efficiency: String,
    val highlight: Boolean = false,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelComparisonSheet(
    onDismiss: () -> Unit,
) {
    val colors = StillVoiceTheme.colors
    val onDevice = remember {
        listOf(
            ModelCompareEntry(
                name = "DPDFNet-2 48kHz",
                badge = "BEST OFFLINE",
                runtime = "~0.78× RT",
                size = "10.6 MB",
                power = 5,
                efficiency = "Offline only · +41.8 dB 3-step",
                highlight = true,
            ),
            ModelCompareEntry(
                name = "DPDFNet Baseline INT8",
                badge = "BEST LIVE",
                runtime = "~0.27× RT",
                size = "2.9 MB",
                power = 4,
                efficiency = "3.7× faster than live · +21.9 dB",
                highlight = true,
            ),
            ModelCompareEntry(
                name = "DeepFilterNet3 48kHz",
                badge = "FAST 48k",
                runtime = "~0.26× RT",
                size = "8.6 MB",
                power = 4,
                efficiency = "Live & offline · great long clips",
            ),
            ModelCompareEntry(
                name = "DPDFNet-2 Fast (16kHz)",
                badge = "REVERB",
                runtime = "0.53× / ~1.5×",
                size = "10.2 MB",
                power = 4,
                efficiency = "+3.8 dB reverb · drains long live",
            ),
            ModelCompareEntry(
                name = "DPDFNet-8 48kHz",
                badge = "HEAVIEST",
                runtime = "~1.8× RT",
                size = "14.9 MB",
                power = 5,
                efficiency = "Offline only · slowest",
            ),
            ModelCompareEntry(
                name = "GTCRN Live (16kHz)",
                badge = "LITE",
                runtime = "~0.10× RT",
                size = "0.5 MB",
                power = 2,
                efficiency = "Ultra-light battery saver",
            ),
            ModelCompareEntry(
                name = "Built-in DSP",
                badge = "INSTANT",
                runtime = "<0.05× RT",
                size = "0 MB",
                power = 1,
                efficiency = "No download · basic cleanup",
            ),
        )
    }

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
            Text("Model Comparison", style = MaterialTheme.typography.headlineMedium, color = colors.textPrimary)
            Spacer(Modifier.height(4.dp))
            Text(
                "Lower × RT = faster (0.27× RT ≈ 16 s per 1 min audio).",
                style = MonoMicro,
                color = colors.textMuted,
            )

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    color = colors.brassContainer.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, colors.brass.copy(alpha = 0.55f)),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("MOST POWERFUL", style = MonoMicro, color = colors.brass)
                        Spacer(Modifier.height(3.dp))
                        Text("DPDFNet-2 48k", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                        Text("~0.78× RT · Offline", style = MonoMicro, color = colors.textMuted)
                    }
                }
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    color = colors.tealContainer.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, colors.teal.copy(alpha = 0.55f)),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("MOST EFFICIENT LIVE", style = MonoMicro, color = colors.teal)
                        Spacer(Modifier.height(3.dp))
                        Text("DPDFNet INT8", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                        Text("~0.27× RT · Live", style = MonoMicro, color = colors.textMuted)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text("ON-DEVICE (MEASURED)", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            Spacer(Modifier.height(6.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column {
                    onDevice.forEachIndexed { idx, entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = entry.name,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (entry.highlight) colors.textPrimary else colors.textPrimary.copy(alpha = 0.9f),
                                    )
                                    Text(
                                        text = entry.badge,
                                        style = MonoMicro,
                                        color = if (entry.badge == "BEST LIVE") colors.teal
                                            else if (entry.badge == "BEST OFFLINE") colors.brass
                                            else colors.textMuted,
                                    )
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "${"★".repeat(entry.power)}${"☆".repeat(5 - entry.power)} · ${entry.size} · ${entry.efficiency}",
                                    style = MonoMicro,
                                    color = colors.textMuted,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = entry.runtime,
                                style = MonoMicro,
                                color = if (entry.highlight) colors.teal else colors.textPrimary,
                            )
                        }
                        if (idx < onDevice.lastIndex) HairlineDivider(modifier = Modifier.padding(horizontal = 12.dp))
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Text("CLOUD (OPTIONAL)", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            Spacer(Modifier.height(6.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Modal (Resemble / MossFormer2) · ~10–15 s/min · Studio booth", style = MonoMicro, color = colors.textPrimary)
                    Text("ai-coustics (Quail / Sparrow) · ~2–5 s/min · Pro API key", style = MonoMicro, color = colors.textPrimary)
                    Text("Free Cloud (HF Space) · ~5–15 s/min · No key required", style = MonoMicro, color = colors.textPrimary)
                }
            }
        }
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
    val pm = context.getSystemService(PowerManager::class.java) ?: return false
    return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
}

private fun openBatteryUnrestrictedSettings(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
    val pkgUri = Uri.parse("package:${context.packageName}")
    val intents = listOf(
        Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri),
        Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
    )
    for (intent in intents) {
        val launched = runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.isSuccess
        if (launched) return
    }
    Toast.makeText(context, "Open App Info → Battery → Unrestricted", Toast.LENGTH_SHORT).show()
}
