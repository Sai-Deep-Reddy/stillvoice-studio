package com.stillvoice.app.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stillvoice.app.StillVoiceApp
import com.stillvoice.app.audio.RecordingForegroundService
import com.stillvoice.app.data.RecordingQuery
import com.stillvoice.app.model.AppSettings
import com.stillvoice.app.model.AudioFormat
import com.stillvoice.app.model.CloudConfig
import com.stillvoice.app.model.CloudHealthResult
import com.stillvoice.app.model.EnhanceOptions
import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.EnhanceProgress
import com.stillvoice.app.model.ExportTarget
import com.stillvoice.app.model.Folder
import com.stillvoice.app.model.LibraryFilter
import com.stillvoice.app.model.ModelInfo
import com.stillvoice.app.model.PlaybackState
import com.stillvoice.app.model.PlaybackStatus
import com.stillvoice.app.model.ProcessedVariant
import com.stillvoice.app.model.RecorderState
import com.stillvoice.app.model.Recording
import com.stillvoice.app.model.SaveDestination
import com.stillvoice.app.model.SortOrder
import com.stillvoice.app.model.ThemeMode
import com.stillvoice.app.model.VoiceIsolationLevel
import com.stillvoice.app.storage.WavCodec
import com.stillvoice.app.ui.components.ExportDestinationChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed interface UiEvent {
    data class Message(
        val text: String,
        val actionLabel: String? = null,
        val undoRecordingId: String? = null,
        val undoRecordingIds: List<String> = emptyList(),
    ) : UiEvent

    data class ShareIntent(val intent: Intent) : UiEvent
    data object RequestRecordPermission : UiEvent
    data object OpenImportTab : UiEvent
    data class OpenEditor(val recordingId: String) : UiEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as StillVoiceApp
    private val container = app.container

    val recorderState: StateFlow<RecorderState> = container.recorderEngine.state
    val playbackState: StateFlow<PlaybackState> = container.abAudioPlayer.state

    val settings: StateFlow<AppSettings> = container.settingsStore.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val allRecordings: StateFlow<List<Recording>> = container.recordingRepository.recordings
    val folders: StateFlow<List<Folder>> = container.recordingRepository.folders

    private val _libraryFilter = MutableStateFlow(LibraryFilter.ALL)
    val libraryFilter: StateFlow<LibraryFilter> = _libraryFilter.asStateFlow()

    private val _activeFolderId = MutableStateFlow<String?>(null)
    val activeFolderId: StateFlow<String?> = _activeFolderId.asStateFlow()

    private val _sortOrder = MutableStateFlow(SortOrder.DATE_DESC)
    val sortOrder: StateFlow<SortOrder> = _sortOrder.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val filteredRecordings: StateFlow<List<Recording>> = combine(
        allRecordings,
        _searchQuery,
        _libraryFilter,
        _activeFolderId,
        _sortOrder,
    ) { all, query, filter, folderId, sort ->
        RecordingQuery.filterAndSort(
            all = all,
            query = query,
            filter = filter,
            folderId = folderId,
            sortOrder = sort,
            includeDeleted = false,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val trashedRecordings: StateFlow<List<Recording>> = combine(allRecordings, _sortOrder) { all, sort ->
        RecordingQuery.filterAndSort(all = all, sortOrder = sort, includeDeleted = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _importedRecordingId = MutableStateFlow<String?>(null)
    val importedRecording: StateFlow<Recording?> = combine(
        allRecordings,
        _importedRecordingId,
    ) { all, id ->
        if (id == null) null else all.firstOrNull { it.id == id && !it.isDeleted }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    private val _enhanceProgressFlow = MutableStateFlow(EnhanceProgress())
    private val orchestratorTicker = MutableStateFlow(0)

    val enhanceProgress: StateFlow<EnhanceProgress> = orchestratorTicker
        .flatMapLatest {
            container.enhanceOrchestrator?.progress ?: _enhanceProgressFlow
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, EnhanceProgress())

    val models: StateFlow<List<ModelInfo>> = orchestratorTicker
        .flatMapLatest {
            container.modelManager?.models ?: flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val isAiRuntimeAvailable: StateFlow<Boolean> = orchestratorTicker
        .map { container.modelManager?.isRuntimeAvailable() == true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _cloudHealthResult = MutableStateFlow<CloudHealthResult?>(null)
    val cloudHealthResult: StateFlow<CloudHealthResult?> = _cloudHealthResult.asStateFlow()

    private val _isTestingCloud = MutableStateFlow(false)
    val isTestingCloud: StateFlow<Boolean> = _isTestingCloud.asStateFlow()

    // Non-destructive Enhance version Undo/Redo stacks keyed by recordingId (stores variant IDs)
    private val enhanceUndoMap = mutableMapOf<String, MutableList<String>>()
    private val enhanceRedoMap = mutableMapOf<String, MutableList<String>>()
    private val _enhanceHistoryFlags = MutableStateFlow<Map<String, Pair<Boolean, Boolean>>>(emptyMap())
    val enhanceHistoryFlags: StateFlow<Map<String, Pair<Boolean, Boolean>>> = _enhanceHistoryFlags.asStateFlow()

    private fun publishEnhanceHistory(recordingId: String) {
        val canUndo = enhanceUndoMap[recordingId]?.isNotEmpty() == true
        val canRedo = enhanceRedoMap[recordingId]?.isNotEmpty() == true
        _enhanceHistoryFlags.value = _enhanceHistoryFlags.value + (recordingId to (canUndo to canRedo))
    }

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            settings.collect { s ->
                container.recorderEngine.setMicGainDb(s.micGainDb)
                container.recorderEngine.setPreferredDenoiserId(s.liveDenoiserId)
                container.abAudioPlayer.setSkipSilenceThresholdDb(s.skipSilenceThresholdDb)
                // Sync persisted recording toggles into RecorderEngine whenever idle so cold reopen
                // never shows Live Denoise / Auto-Clean / Monitor as OFF in Input Controls!
                if (recorderState.value.status == com.stillvoice.app.model.RecorderStatus.IDLE) {
                    container.recorderEngine.setLiveDenoiseEnabled(s.liveDenoiseOnRecord)
                    container.recorderEngine.setAutoDenoiseEnabled(s.autoDenoiseOnSave)
                    container.recorderEngine.setLiveMonitorEnabled(s.liveMonitorDefault)
                }
            }
        }
    }

    fun refreshContractsIfWired() {
        orchestratorTicker.value += 1
        container.modelManager?.refreshModels()
    }

    // ---- Recording ----

    fun startRecording() {
        val s = settings.value
        container.recorderEngine.setPreferredDenoiserId(s.liveDenoiserId)
        val result = container.recorderEngine.startRecording(
            preferredSampleRateHz = s.sampleRateHz,
            channels = s.channels,
            micGainDb = s.micGainDb,
            liveMonitor = recorderState.value.liveMonitorEnabled,
            autoDenoise = recorderState.value.autoDenoiseEnabled,
        )
        result.onSuccess {
            RecordingForegroundService.start(app)
        }.onFailure { err ->
            emitMessage(err.message ?: "Could not start recording")
        }
    }

    fun pauseRecording() {
        container.recorderEngine.pauseRecording()
    }

    fun resumeRecording() {
        container.recorderEngine.resumeRecording()
    }

    fun stopAndSaveRecording() {
        viewModelScope.launch {
            val shouldAutoDenoise = recorderState.value.autoDenoiseEnabled
            val result = container.recorderEngine.stopAndSave()
            val liveCleanPath = container.recorderEngine.lastLiveDenoisedPath
            val liveEngineName = container.recorderEngine.lastLiveDenoiseEngine ?: "Live Denoise"
            RecordingForegroundService.sendAction(app, RecordingForegroundService.ACTION_STOP_SERVICE_ONLY)
            result.onSuccess { rec ->
                container.recordingRepository.upsertRecording(rec)
                val liveFile = liveCleanPath?.let { File(it) }?.takeIf { it.exists() && it.length() > WavCodec.WAV_HEADER_SIZE }
                if (liveFile != null) {
                    val meta = runCatching { WavCodec.parseHeader(liveFile) }.getOrNull()
                    val peaks = withContext(Dispatchers.IO) {
                        WavCodec.extractPeaks(liveFile, WavCodec.DEFAULT_WAVEFORM_BARS)
                    }
                    val variant = ProcessedVariant(
                        id = UUID.randomUUID().toString(),
                        recordingId = rec.id,
                        preset = EnhancePreset.NATURAL,
                        filePath = liveFile.absolutePath,
                        format = AudioFormat.WAV,
                        sampleRateHz = meta?.sampleRateHz ?: rec.sampleRateHz,
                        channels = meta?.channels ?: rec.channels,
                        durationMs = meta?.durationMs ?: rec.durationMs,
                        fileSizeBytes = liveFile.length(),
                        engineName = liveEngineName,
                        wetDryMix = 1.0f,
                        peaks = peaks,
                        createdAtMs = System.currentTimeMillis(),
                    )
                    container.recordingRepository.saveVariant(variant)
                    emitMessage("Saved Original + Live Clean!")
                } else {
                    emitMessage("Saved \"${rec.title}\"")
                }
                if (shouldAutoDenoise) {
                    val s = settings.value
                    enhanceWithOptions(
                        rec,
                        EnhanceOptions(
                            noiseReduction = com.stillvoice.app.model.NoiseReductionLevel.NATURAL,
                            isolation = s.defaultIsolationLevel.takeIf { it != VoiceIsolationLevel.OFF }
                                ?: VoiceIsolationLevel.QUIET,
                            voiceClarity = com.stillvoice.app.model.VoiceClarityLevel.CLEAR,
                            wetDryMix = s.defaultWetDryMix,
                            preferredModelId = s.activeDenoiserId,
                            isolationBackend = s.isolationBackend,
                        ),
                    )
                }
            }.onFailure { err ->
                emitMessage(err.message ?: "Failed to save recording")
            }
        }
    }

    fun openRecordingById(recordingId: String) {
        val rec = allRecordings.value.firstOrNull { it.id == recordingId } ?: return
        loadForPlayback(rec, rec.latestVariant?.preset, autoPlay = false)
        _events.tryEmit(UiEvent.OpenEditor(rec.id))
    }

    fun shareRecordingById(recordingId: String) {
        val rec = allRecordings.value.firstOrNull { it.id == recordingId } ?: return
        shareRecording(rec)
    }

    fun addRecorderMarker() {
        val marker = container.recorderEngine.dropMarker()
        if (marker != null) {
            emitMessage("Marker added")
        }
    }

    fun setMicGainDb(gainDb: Float) {
        container.recorderEngine.setMicGainDb(gainDb)
        viewModelScope.launch { container.settingsStore.updateMicGainDb(gainDb) }
    }

    fun setLiveMonitorEnabled(enabled: Boolean) {
        container.recorderEngine.setLiveMonitorEnabled(enabled)
    }

    fun setAutoDenoiseEnabled(enabled: Boolean) {
        container.recorderEngine.setAutoDenoiseEnabled(enabled)
        viewModelScope.launch { container.settingsStore.updateAutoDenoise(enabled) }
    }

    fun setLiveDenoiseEnabled(enabled: Boolean) {
        container.recorderEngine.setLiveDenoiseEnabled(enabled)
        viewModelScope.launch { container.settingsStore.updateLiveDenoiseOnRecord(enabled) }
    }

    fun setDefaultIsolationLevel(level: VoiceIsolationLevel) {
        viewModelScope.launch { container.settingsStore.updateDefaultIsolationLevel(level) }
    }

    // ---- Import & Enhance ----

    fun importAudioUri(uri: Uri, openTab: Boolean = true) {
        if (openTab) _events.tryEmit(UiEvent.OpenImportTab)
        _isImporting.value = true
        viewModelScope.launch {
            val s = settings.value
            val result = container.externalAudioImporter.importUri(
                uri = uri,
                targetSampleRateHz = s.sampleRateHz,
                targetChannels = s.channels,
            )
            _isImporting.value = false
            result.onSuccess { rec ->
                container.recordingRepository.upsertRecording(rec)
                _importedRecordingId.value = rec.id
                emitMessage("Imported \"${rec.title}\"")
            }.onFailure { err ->
                emitMessage(err.message ?: "Could not import audio file")
            }
        }
    }

    fun enhanceRecording(
        recording: Recording,
        preset: EnhancePreset,
        wetDryMix: Float,
    ) {
        refreshContractsIfWired()
        val orchestrator = container.enhanceOrchestrator
        if (orchestrator == null) {
            emitMessage("Enhancement engine is initializing…")
            return
        }
        if (preset.isCloud && !ensureCloudReady()) return
        viewModelScope.launch {
            val result = orchestrator.enhanceRecording(
                recording = recording,
                preset = preset,
                wetDryMix = wetDryMix,
                cloudConfig = if (preset.isCloud) settings.value.cloudConfig else null,
            )
            result.onSuccess { variant ->
                container.recordingRepository.saveVariant(variant)
                val dropText = variant.noiseReductionDb?.takeIf { it > 0.2f }
                    ?.let { " (-%.1f dB noise)".format(it) }.orEmpty()
                emitMessage("Cleaned with ${variant.engineName}$dropText")
            }.onFailure { err ->
                if (!err.message.orEmpty().contains("cancel", ignoreCase = true)) {
                    emitMessage(err.message ?: "Enhancement failed")
                }
            }
        }
    }

    fun enhanceWithOptions(
        recording: Recording,
        options: EnhanceOptions,
        sourcePreset: EnhancePreset = EnhancePreset.ORIGINAL,
    ) {
        refreshContractsIfWired()
        val orchestrator = container.enhanceOrchestrator
        if (orchestrator == null) {
            emitMessage("Enhancement engine is initializing…")
            return
        }
        if (options.useCloud && !ensureCloudReady(options.cloudProvider)) return
        viewModelScope.launch {
            val s = settings.value
            val stageModelId = when {
                options.useCloud -> options.preferredModelId
                options.preferredModelId.isNotBlank() && options.preferredModelId != "auto" -> options.preferredModelId
                options.noiseReduction == com.stillvoice.app.model.NoiseReductionLevel.STRONG ->
                    s.strongModelId.takeIf { it != "auto" } ?: s.activeDenoiserId
                options.noiseReduction == com.stillvoice.app.model.NoiseReductionLevel.NATURAL ->
                    s.naturalModelId.takeIf { it != "auto" } ?: s.activeDenoiserId
                else -> s.activeDenoiserId
            }
            val effectiveOptions = options.copy(
                preferredModelId = stageModelId,
                isolationBackend = s.isolationBackend,
            )
            val effectiveCloudConfig = if (options.useCloud) {
                s.cloudConfig.copy(
                    provider = options.cloudProvider,
                    cloudModelMode = if (options.cloudModelMode.isNotBlank()) options.cloudModelMode else s.cloudConfig.cloudModelMode,
                )
            } else {
                null
            }

            // Use the chosen source audio (Original master OR selected Clean/Studio variant!)
            val sourceVariant = if (sourcePreset != EnhancePreset.ORIGINAL) {
                recording.variantFor(sourcePreset)
            } else {
                null
            }
            val sourcePath = sourceVariant?.filePath?.takeIf { File(it).exists() }
                ?: recording.originalFilePath
            val previousLatestId = recording.latestVariant?.id

            val result = if (orchestrator is com.stillvoice.app.processing.EnhanceOrchestrator &&
                sourcePath != recording.originalFilePath
            ) {
                orchestrator.enhanceWithOptionsFromPath(
                    recording = recording,
                    inputWavPath = sourcePath,
                    options = effectiveOptions,
                    cloudConfig = effectiveCloudConfig,
                )
            } else {
                orchestrator.enhanceWithOptions(
                    recording = recording,
                    options = effectiveOptions,
                    cloudConfig = effectiveCloudConfig,
                )
            }
            result.onSuccess { variant ->
                val finalVariant = if (sourceVariant != null &&
                    !variant.engineName.contains(sourceVariant.engineName, ignoreCase = true)
                ) {
                    variant.copy(engineName = "${sourceVariant.engineName} → ${variant.engineName}")
                } else {
                    variant
                }
                if (previousLatestId != null) {
                    enhanceUndoMap.getOrPut(recording.id) { mutableListOf() }.add(previousLatestId)
                    enhanceRedoMap[recording.id]?.clear()
                    publishEnhanceHistory(recording.id)
                }
                container.recordingRepository.saveVariant(finalVariant)
                val updated = allRecordings.value.firstOrNull { it.id == recording.id }
                if (updated != null && playbackState.value.recordingId == recording.id) {
                    container.abAudioPlayer.switchPreset(updated, finalVariant.preset)
                }
                val dropText = finalVariant.noiseReductionDb?.takeIf { it > 0.2f }
                    ?.let { " (-%.1f dB noise)".format(it) }.orEmpty()
                val prefix = if (sourceVariant != null) "Stacked on Clean" else "Done"
                emitMessage("$prefix · ${finalVariant.engineName}$dropText")
            }.onFailure { err ->
                if (!err.message.orEmpty().contains("cancel", ignoreCase = true)) {
                    emitMessage(err.message ?: "Enhancement failed")
                }
            }
        }
    }

    fun undoEnhance(recording: Recording) {
        val undoList = enhanceUndoMap[recording.id] ?: return
        val prevId = undoList.removeLastOrNull() ?: return
        val currentLatestId = recording.latestVariant?.id
        if (currentLatestId != null && currentLatestId != prevId) {
            enhanceRedoMap.getOrPut(recording.id) { mutableListOf() }.add(currentLatestId)
        }
        publishEnhanceHistory(recording.id)
        viewModelScope.launch {
            runCatching {
                container.recordingRepository.promoteVariant(recording.id, prevId)
                val updated = allRecordings.value.firstOrNull { it.id == recording.id }
                val restored = updated?.variants?.firstOrNull { it.id == prevId }
                if (updated != null && restored != null) {
                    container.abAudioPlayer.switchPreset(updated, restored.preset)
                }
            }.onSuccess {
                emitMessage("Undid enhancement")
            }.onFailure { err ->
                emitMessage(err.message ?: "Undo failed")
            }
        }
    }

    fun redoEnhance(recording: Recording) {
        val redoList = enhanceRedoMap[recording.id] ?: return
        val nextId = redoList.removeLastOrNull() ?: return
        val currentLatestId = recording.latestVariant?.id
        if (currentLatestId != null && currentLatestId != nextId) {
            enhanceUndoMap.getOrPut(recording.id) { mutableListOf() }.add(currentLatestId)
        }
        publishEnhanceHistory(recording.id)
        viewModelScope.launch {
            runCatching {
                container.recordingRepository.promoteVariant(recording.id, nextId)
                val updated = allRecordings.value.firstOrNull { it.id == recording.id }
                val restored = updated?.variants?.firstOrNull { it.id == nextId }
                if (updated != null && restored != null) {
                    container.abAudioPlayer.switchPreset(updated, restored.preset)
                }
            }.onSuccess {
                emitMessage("Redid enhancement")
            }.onFailure { err ->
                emitMessage(err.message ?: "Redo failed")
            }
        }
    }

    private fun ensureCloudReady(provider: com.stillvoice.app.model.CloudProvider = settings.value.cloudConfig.provider): Boolean {
        val cfg = settings.value.cloudConfig.copy(provider = provider)
        if (provider != com.stillvoice.app.model.CloudProvider.FREE_HF_SPACE && cfg.baseUrl.isBlank()) {
            emitMessage("Add your Modal Endpoint URL in Settings → Cloud Studio first.")
            return false
        }
        if (provider == com.stillvoice.app.model.CloudProvider.AI_COUSTICS && !cfg.isAiCousticsConfigured) {
            emitMessage("Add your ai-coustics License Key in Settings → Cloud Studio first.")
            return false
        }
        if (provider == com.stillvoice.app.model.CloudProvider.MODAL && !cfg.isModalConfigured) {
            emitMessage("Add your Modal API Key in Settings → Cloud Studio first.")
            return false
        }
        if (!cfg.privacyConsentGranted) {
            emitMessage("Turn on \"Allow Cloud Upload\" in Settings → Cloud Studio first.")
            return false
        }
        return true
    }

    fun cancelEnhance() {
        container.enhanceOrchestrator?.cancelCurrent()
    }

    // ---- Playback / Editor ----

    fun loadForPlayback(recording: Recording, preset: EnhancePreset? = null, autoPlay: Boolean = false) {
        val chosen = preset ?: recording.latestVariant?.preset ?: EnhancePreset.ORIGINAL
        container.abAudioPlayer.loadRecording(recording, chosen, autoPlay)
    }

    fun togglePlay(recording: Recording, preset: EnhancePreset? = null) {
        val pb = playbackState.value
        if (pb.recordingId == recording.id && pb.status != PlaybackStatus.IDLE) {
            container.abAudioPlayer.togglePlayPause()
        } else {
            loadForPlayback(recording, preset, autoPlay = true)
        }
    }

    fun switchPlaybackPreset(recording: Recording, preset: EnhancePreset) {
        val pb = playbackState.value
        if (pb.recordingId == recording.id) {
            container.abAudioPlayer.switchPreset(recording, preset)
        } else {
            loadForPlayback(recording, preset, autoPlay = false)
        }
    }

    fun previewTrimRange(recording: Recording, startMs: Long, endMs: Long) {
        val preset = if (playbackState.value.recordingId == recording.id) {
            playbackState.value.activePreset
        } else {
            recording.latestVariant?.preset ?: EnhancePreset.ORIGINAL
        }
        container.abAudioPlayer.previewRange(recording, preset, startMs, endMs)
    }

    fun stopTrimPreview() {
        container.abAudioPlayer.stopRangePreview()
    }

    fun seekToMs(ms: Long) {
        container.abAudioPlayer.seekTo(ms)
    }

    fun skipByMs(deltaMs: Long) {
        container.abAudioPlayer.skipBy(deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        container.abAudioPlayer.setSpeed(speed)
    }

    fun setSkipSilence(enabled: Boolean) {
        container.abAudioPlayer.setSkipSilence(enabled)
    }

    fun addMarker(recordingId: String, label: String) {
        val pos = if (playbackState.value.recordingId == recordingId) playbackState.value.positionMs else 0L
        viewModelScope.launch {
            container.recordingRepository.addMarker(recordingId, pos, label)
            emitMessage("Marker saved")
        }
    }

    fun deleteMarker(markerId: String) {
        viewModelScope.launch {
            container.recordingRepository.deleteMarker(markerId)
        }
    }

    fun renameAndUpdateNotes(recording: Recording, newTitle: String, notes: String) {
        viewModelScope.launch {
            container.recordingRepository.renameRecording(recording.id, newTitle)
            container.recordingRepository.updateNotes(recording.id, notes)
            emitMessage("Details saved")
        }
    }

    fun exportEditedCopy(
        recording: Recording,
        keptRangesMs: List<com.stillvoice.app.audio.CutRangeMs>,
        softFade: Boolean = true,
        removeLongPauses: Boolean = false,
        suffixLabel: String = "Edited",
    ) {
        if (keptRangesMs.isEmpty()) {
            emitMessage("Cannot save an empty edit (all audio was cut).")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            var tempFile: File? = null
            runCatching {
                val activePreset = if (playbackState.value.recordingId == recording.id) {
                    playbackState.value.activePreset
                } else {
                    EnhancePreset.ORIGINAL
                }
                val sourceFile = File(recording.filePathFor(activePreset))
                val newId = UUID.randomUUID().toString()
                val outerFadeMs = if (softFade) 250L else 0L

                val (outFile, meta) = if (removeLongPauses) {
                    val tempId = "${newId}_tmp"
                    val (editedFile, _) = container.audioFileStorage.exportKeptRangesToNewMaster(
                        sourceWav = sourceFile,
                        newRecordingId = tempId,
                        keptRangesMs = keptRangesMs,
                        joinFadeMs = 22L,
                        outerFadeInMs = outerFadeMs,
                        outerFadeOutMs = outerFadeMs,
                    )
                    tempFile = editedFile
                    container.audioFileStorage.removeSilenceToNewMaster(
                        sourceWav = editedFile,
                        newRecordingId = newId,
                        thresholdDb = minOf(settings.value.skipSilenceThresholdDb, -46f),
                        minSilenceMs = 700L,
                        padKeepMs = 160L,
                    )
                } else {
                    container.audioFileStorage.exportKeptRangesToNewMaster(
                        sourceWav = sourceFile,
                        newRecordingId = newId,
                        keptRangesMs = keptRangesMs,
                        joinFadeMs = 22L,
                        outerFadeInMs = outerFadeMs,
                        outerFadeOutMs = outerFadeMs,
                    )
                }

                val peaks = WavCodec.extractPeaks(outFile, WavCodec.DEFAULT_WAVEFORM_BARS)
                val now = System.currentTimeMillis()
                val copy = Recording(
                    id = newId,
                    title = "${recording.title} ($suffixLabel)",
                    source = recording.source,
                    originalFilePath = outFile.absolutePath,
                    originalFileName = outFile.name,
                    format = AudioFormat.WAV,
                    sampleRateHz = meta.sampleRateHz,
                    channels = meta.channels,
                    durationMs = meta.durationMs,
                    fileSizeBytes = outFile.length(),
                    folderId = recording.folderId,
                    peaks = peaks,
                    createdAtMs = now,
                    updatedAtMs = now,
                )
                container.recordingRepository.upsertRecording(copy)
                copy
            }.onSuccess { copy ->
                emitMessage("Saved \"${copy.title}\"")
                _events.tryEmit(UiEvent.OpenEditor(copy.id))
            }.onFailure { err ->
                emitMessage(err.message ?: "Edit save failed")
            }.also {
                tempFile?.let { container.audioFileStorage.deleteFileSafely(it.absolutePath) }
            }
        }
    }

    fun exportTrimmedCopy(
        recording: Recording,
        startMs: Long,
        endMs: Long,
        softFade: Boolean = true,
        removeLongPauses: Boolean = false,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            var tempTrim: File? = null
            runCatching {
                val activePreset = if (playbackState.value.recordingId == recording.id) {
                    playbackState.value.activePreset
                } else {
                    EnhancePreset.ORIGINAL
                }
                val sourceFile = File(recording.filePathFor(activePreset))
                val newId = UUID.randomUUID().toString()
                val fadeMs = if (softFade) 250L else 0L

                val (outFile, meta) = if (removeLongPauses) {
                    val tempId = "${newId}_tmp"
                    val (trimmedFile, _) = container.audioFileStorage.trimToNewMaster(
                        sourceWav = sourceFile,
                        newRecordingId = tempId,
                        startMs = startMs,
                        endMs = endMs,
                        fadeInMs = fadeMs,
                        fadeOutMs = fadeMs,
                    )
                    tempTrim = trimmedFile
                    container.audioFileStorage.removeSilenceToNewMaster(
                        sourceWav = trimmedFile,
                        newRecordingId = newId,
                        thresholdDb = settings.value.skipSilenceThresholdDb,
                    )
                } else {
                    container.audioFileStorage.trimToNewMaster(
                        sourceWav = sourceFile,
                        newRecordingId = newId,
                        startMs = startMs,
                        endMs = endMs,
                        fadeInMs = fadeMs,
                        fadeOutMs = fadeMs,
                    )
                }

                val peaks = WavCodec.extractPeaks(outFile, WavCodec.DEFAULT_WAVEFORM_BARS)
                val now = System.currentTimeMillis()
                val suffix = if (removeLongPauses) "Cleaned" else "Trimmed"
                val copy = Recording(
                    id = newId,
                    title = "${recording.title} ($suffix)",
                    source = recording.source,
                    originalFilePath = outFile.absolutePath,
                    originalFileName = outFile.name,
                    format = AudioFormat.WAV,
                    sampleRateHz = meta.sampleRateHz,
                    channels = meta.channels,
                    durationMs = meta.durationMs,
                    fileSizeBytes = outFile.length(),
                    folderId = recording.folderId,
                    peaks = peaks,
                    createdAtMs = now,
                    updatedAtMs = now,
                )
                container.recordingRepository.upsertRecording(copy)
                copy
            }.onSuccess { copy ->
                emitMessage("Saved \"${copy.title}\"")
                _events.tryEmit(UiEvent.OpenEditor(copy.id))
            }.onFailure { err ->
                emitMessage(err.message ?: "Trim failed")
            }.also {
                tempTrim?.let { container.audioFileStorage.deleteFileSafely(it.absolutePath) }
            }
        }
    }

    // ---- Library ----

    fun setLibraryFilter(filter: LibraryFilter) {
        _libraryFilter.value = filter
    }

    fun setActiveFolder(folderId: String?) {
        _activeFolderId.value = folderId
    }

    fun setSortOrder(order: SortOrder) {
        _sortOrder.value = order
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun createFolder(name: String) {
        viewModelScope.launch {
            container.recordingRepository.createFolder(name)
            emitMessage("Folder created")
        }
    }

    fun renameRecording(recording: Recording, newTitle: String) {
        viewModelScope.launch {
            container.recordingRepository.renameRecording(recording.id, newTitle)
        }
    }

    fun toggleStar(recording: Recording) {
        viewModelScope.launch {
            container.recordingRepository.toggleStar(recording.id)
        }
    }

    fun moveToFolder(recording: Recording, folderId: String?) {
        viewModelScope.launch {
            container.recordingRepository.moveToFolder(recording.id, folderId)
            emitMessage("Moved")
        }
    }

    fun deleteRecording(recording: Recording) {
        if (playbackState.value.recordingId == recording.id) {
            container.abAudioPlayer.stop()
        }
        viewModelScope.launch {
            container.recordingRepository.moveToTrash(recording.id)
            _events.tryEmit(
                UiEvent.Message(
                    text = "Moved \"${recording.title}\" to Recycle Bin",
                    actionLabel = "Undo",
                    undoRecordingId = recording.id,
                ),
            )
        }
    }

    fun deleteMany(ids: Set<String>) {
        if (ids.isEmpty()) return
        if (playbackState.value.recordingId in ids) {
            container.abAudioPlayer.stop()
        }
        val list = ids.toList()
        viewModelScope.launch {
            container.recordingRepository.moveManyToTrash(list)
            _events.tryEmit(
                UiEvent.Message(
                    text = "Moved ${list.size} recording${if (list.size == 1) "" else "s"} to Recycle Bin",
                    actionLabel = "Undo",
                    undoRecordingIds = list,
                ),
            )
        }
    }

    fun restoreMany(ids: Collection<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            container.recordingRepository.restoreManyFromTrash(ids)
            emitMessage("Restored ${ids.size}")
        }
    }

    fun deleteManyForever(ids: Set<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            container.recordingRepository.deleteManyForever(ids)
            emitMessage("Deleted ${ids.size} permanently")
        }
    }

    fun restoreRecording(recordingId: String) {
        viewModelScope.launch {
            container.recordingRepository.restoreFromTrash(recordingId)
            emitMessage("Restored")
        }
    }

    fun deleteForever(recording: Recording) {
        viewModelScope.launch {
            container.recordingRepository.deleteForever(recording.id)
        }
    }

    fun emptyTrash() {
        viewModelScope.launch {
            container.recordingRepository.emptyTrash()
            emitMessage("Recycle Bin emptied")
        }
    }

    // ---- Export & Storage ----

    fun savePickedFolder(treeUri: Uri) {
        val result = container.userFolderExporter.persistAndBuildDestination(treeUri)
        result.onSuccess { dest ->
            viewModelScope.launch {
                container.settingsStore.updateSaveDestination(dest)
                emitMessage("Save folder set to ${dest.displayPath}")
            }
        }.onFailure { err ->
            emitMessage(err.message ?: "Folder cannot be used")
        }
    }

    fun resetDefaultFolder() {
        viewModelScope.launch {
            container.settingsStore.resetSaveDestinationToDefault()
            emitMessage("Reset to ${SaveDestination.DEFAULT_PUBLIC_DISPLAY_PATH}")
        }
    }

    fun exportRecording(
        recording: Recording,
        target: ExportTarget,
        format: AudioFormat,
        choice: ExportDestinationChoice,
    ) {
        viewModelScope.launch {
            val s = settings.value
            val dest = when (choice) {
                ExportDestinationChoice.DEFAULT_PUBLIC -> SaveDestination()
                ExportDestinationChoice.SAVED_SAF -> s.saveDestination
                ExportDestinationChoice.PICK_NEW_FOLDER -> s.saveDestination
            }
            val result = container.userFolderExporter.exportRecording(
                recording = recording,
                target = target,
                format = format,
                destination = dest,
                bitrateKbps = s.bitrateKbps,
            )
            if (result.success) {
                val loc = result.displayPaths.firstOrNull()?.substringBeforeLast('/') ?: dest.displayPath
                emitMessage("Saved ${result.displayPaths.size} file(s) to $loc")
            } else {
                emitMessage(result.errorMessage ?: "Export failed")
            }
        }
    }

    fun shareRecording(recording: Recording, preset: EnhancePreset? = null) {
        viewModelScope.launch {
            val chosen = preset ?: recording.latestVariant?.preset ?: EnhancePreset.ORIGINAL
            val res = container.userFolderExporter.buildShareIntent(
                recording = recording,
                preset = chosen,
                format = settings.value.exportFormat,
                bitrateKbps = settings.value.bitrateKbps,
            )
            res.onSuccess { intent ->
                _events.tryEmit(UiEvent.ShareIntent(intent))
            }.onFailure { err ->
                emitMessage(err.message ?: "Could not share file")
            }
        }
    }

    fun shareMany(ids: Set<String>) {
        if (ids.isEmpty()) return
        val targets = allRecordings.value.filter { it.id in ids && !it.isDeleted }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            val res = container.userFolderExporter.buildShareMultipleIntent(
                recordings = targets,
                format = settings.value.exportFormat,
                bitrateKbps = settings.value.bitrateKbps,
            )
            res.onSuccess { intent ->
                _events.tryEmit(UiEvent.ShareIntent(intent))
            }.onFailure { err ->
                emitMessage(err.message ?: "Could not share selected files")
            }
        }
    }

    // ---- Settings ----

    fun updateAudioDefaults(format: AudioFormat, sampleRateHz: Int, bitrateKbps: Int, channels: Int) {
        viewModelScope.launch {
            container.settingsStore.updateExportFormat(format)
            container.settingsStore.updateSampleRate(sampleRateHz)
            container.settingsStore.updateBitrate(bitrateKbps)
            container.settingsStore.updateChannels(channels)
            emitMessage("Defaults updated")
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { container.settingsStore.updateThemeMode(mode) }
    }

    fun setAutoEmptyTrash(enabled: Boolean) {
        viewModelScope.launch { container.settingsStore.updateAutoEmptyTrash(enabled) }
    }

    fun setActiveDenoiserId(modelId: String) {
        viewModelScope.launch {
            container.settingsStore.updateActiveDenoiserId(modelId)
        }
    }

    fun setLiveDenoiserId(modelId: String) {
        container.recorderEngine.setPreferredDenoiserId(modelId)
        viewModelScope.launch {
            container.settingsStore.updateLiveDenoiserId(modelId)
        }
    }

    fun resetToBestDefaults() {
        viewModelScope.launch {
            container.settingsStore.resetToBestDefaults()
            container.recorderEngine.setMicGainDb(0.0f)
            container.recorderEngine.setPreferredDenoiserId("dpdfnet_baseline_int8")
            if (recorderState.value.status == com.stillvoice.app.model.RecorderStatus.IDLE) {
                container.recorderEngine.setLiveDenoiseEnabled(true)
                container.recorderEngine.setAutoDenoiseEnabled(false)
                container.recorderEngine.setLiveMonitorEnabled(false)
            }
            emitMessage("Reset to best studio defaults")
        }
    }

    fun setNaturalModelId(modelId: String) {
        viewModelScope.launch {
            container.settingsStore.updateNaturalModelId(modelId)
        }
    }

    fun setStrongModelId(modelId: String) {
        viewModelScope.launch {
            container.settingsStore.updateStrongModelId(modelId)
        }
    }

    fun setIsolationBackend(backendId: String) {
        viewModelScope.launch {
            container.settingsStore.updateIsolationBackend(backendId)
        }
    }

    fun downloadModel(modelId: String) {
        refreshContractsIfWired()
        val mgr = container.modelManager
        if (mgr == null) {
            emitMessage("Model manager unavailable.")
            return
        }
        viewModelScope.launch {
            mgr.downloadModel(modelId)
                .onSuccess { emitMessage("${it.displayName} ready offline") }
                .onFailure { emitMessage(it.message ?: "Download failed") }
        }
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            container.modelManager?.deleteModel(modelId)
                ?.onSuccess { emitMessage("Model removed") }
                ?.onFailure { emitMessage(it.message ?: "Delete failed") }
        }
    }

    fun saveCloudConfig(config: CloudConfig) {
        viewModelScope.launch {
            container.settingsStore.updateCloudConfig(config)
            emitMessage("Cloud Studio settings saved")
        }
    }

    fun testCloudConnection(config: CloudConfig) {
        refreshContractsIfWired()
        val client = container.cloudClient
        if (client == null) {
            emitMessage("Cloud client unavailable.")
            return
        }
        _isTestingCloud.value = true
        _cloudHealthResult.value = null
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { client.checkHealth(config) }
            _cloudHealthResult.value = res
            _isTestingCloud.value = false
        }
    }

    private fun emitMessage(text: String) {
        _events.tryEmit(UiEvent.Message(text))
    }

    override fun onCleared() {
        container.abAudioPlayer.stop()
        super.onCleared()
    }
}
