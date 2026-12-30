package com.stillvoice.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.stillvoice.app.ai.DeepFilterNet3Engine
import com.stillvoice.app.ai.ModelManager
import com.stillvoice.app.ai.SherpaDpdfNetEngine
import com.stillvoice.app.audio.AbAudioPlayer
import com.stillvoice.app.audio.VoiceRecorderEngine
import com.stillvoice.app.cloud.StudioCloudClient
import com.stillvoice.app.data.RecordingDatabaseHelper
import com.stillvoice.app.data.RecordingRepository
import com.stillvoice.app.data.SettingsStore
import com.stillvoice.app.dsp.BroadcastDspChain
import com.stillvoice.app.model.AudioDspContract
import com.stillvoice.app.model.CloudClientContract
import com.stillvoice.app.model.EnhanceEngineContract
import com.stillvoice.app.model.ModelDownloadState
import com.stillvoice.app.model.ModelManagerContract
import com.stillvoice.app.processing.EnhanceOrchestrator
import com.stillvoice.app.storage.AudioFileStorage
import com.stillvoice.app.storage.ExternalAudioImporter
import com.stillvoice.app.storage.UserFolderExporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Lightweight manual dependency-injection container (zero kapt/KSP overhead).
 * Exposes core repositories, storage engines, audio engines, and DSP/AI/Cloud engines.
 */
class AppContainer(private val app: Application) {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val audioFileStorage: AudioFileStorage by lazy { AudioFileStorage(app) }
    val externalAudioImporter: ExternalAudioImporter by lazy {
        ExternalAudioImporter(app, audioFileStorage)
    }
    val userFolderExporter: UserFolderExporter by lazy {
        UserFolderExporter(app, audioFileStorage)
    }

    val dbHelper: RecordingDatabaseHelper by lazy { RecordingDatabaseHelper(app) }
    val recordingRepository: RecordingRepository by lazy {
        RecordingRepository(dbHelper, audioFileStorage)
    }
    val settingsStore: SettingsStore by lazy { SettingsStore(app) }

    private val dspChain: BroadcastDspChain by lazy {
        BroadcastDspChain(sampleRateHz = 48_000)
    }
    private val modelsDir: File by lazy { File(app.filesDir, "models") }
    private val modelManagerImpl: ModelManager by lazy {
        ModelManager(modelsDir = modelsDir)
    }
    private val sherpaEngine: SherpaDpdfNetEngine by lazy {
        SherpaDpdfNetEngine(modelManager = modelManagerImpl, dspChain = dspChain)
    }
    private val df3Engine: DeepFilterNet3Engine by lazy {
        DeepFilterNet3Engine(
            modelsDir = modelsDir,
            modelManager = modelManagerImpl,
            dspChain = dspChain,
            sherpaEngine = sherpaEngine
        )
    }
    private val cloudClientImpl: StudioCloudClient by lazy {
        StudioCloudClient()
    }
    private val enhanceOrchestratorImpl: EnhanceOrchestrator by lazy {
        EnhanceOrchestrator(
            dspChain = dspChain,
            sherpaEngine = sherpaEngine,
            cloudClient = cloudClientImpl,
            processedDir = File(app.filesDir, "processed"),
            modelManager = modelManagerImpl,
            deepFilterNet3Engine = df3Engine
        )
    }

    val dspEngine: AudioDspContract?
        get() = dspChain

    val modelManager: ModelManagerContract?
        get() = modelManagerImpl

    val cloudClient: CloudClientContract?
        get() = cloudClientImpl

    val enhanceOrchestrator: EnhanceEngineContract?
        get() = enhanceOrchestratorImpl

    val recorderEngine: VoiceRecorderEngine by lazy {
        VoiceRecorderEngine(
            context = app,
            fileStorage = audioFileStorage,
            dspEngineProvider = { dspChain },
            liveDenoiserFactory = { preferredId, sr ->
                // Honor the user's selected Live Denoiser directly!
                // DPDFNet Baseline INT8 (~0.27× RT) / DeepFilterNet3 (~0.26× RT) / GTCRN / DPDFNet-2 Fast / DSP.
                if (preferredId == DeepFilterNet3Engine.MODEL_ID) {
                    df3Engine.createLiveSession(sr)
                        ?: sherpaEngine.createLiveSession(preferredModelId = preferredId, sampleRateHz = sr)
                } else {
                    sherpaEngine.createLiveSession(preferredModelId = preferredId, sampleRateHz = sr)
                }
            }
        )
    }

    val abAudioPlayer: AbAudioPlayer by lazy { AbAudioPlayer() }

    /** Preloads library database, refreshes model status, auto-downloads default models, and prunes expired trash. */
    fun initializeAsync() {
        appScope.launch {
            audioFileStorage.cleanStaleTempFiles()
            recordingRepository.loadAll()
            modelManagerImpl.refreshModels()
            val settings = settingsStore.current()
            abAudioPlayer.setSkipSilenceThresholdDb(settings.skipSilenceThresholdDb)
            if (settings.autoEmptyTrashEnabled) {
                recordingRepository.pruneExpiredTrash(settings.autoEmptyTrashDays)
            }
            ensureDefaultModelsDownloaded()
        }
    }

    /**
     * Automatically downloads the core verified on-device AI models in the background on startup
     * (starting with tiny 126 KB TEN VAD INT8 and 212 KB Silero VAD INT8, followed by DPDFNet-2 48kHz,
     * DPDFNet-2 Fast 16kHz, DeepFilterNet3 48kHz, and DPDFNet Baseline INT8) whenever missing.
     */
    private suspend fun ensureDefaultModelsDownloaded() {
        val defaultModelIds = listOf(
            ModelManager.MODEL_TEN_VAD_INT8,
            ModelManager.MODEL_SILERO_VAD_INT8,
            ModelManager.MODEL_DPDFNET2_48K,
            ModelManager.MODEL_DPDFNET2_16K,
            ModelManager.MODEL_DEEPFILTERNET3,
            ModelManager.MODEL_DPDFNET_BASELINE_INT8
        )
        for (modelId in defaultModelIds) {
            val info = modelManagerImpl.models.value.firstOrNull { it.id == modelId }
            if (info != null && info.state == ModelDownloadState.NOT_DOWNLOADED) {
                runCatching { modelManagerImpl.downloadModel(modelId) }
            }
        }
    }
}

class StillVoiceApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        container = AppContainer(this)
        container.initializeAsync()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return

        val recordingChannel = NotificationChannel(
            CHANNEL_RECORDING,
            getString(R.string.channel_recording_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_recording_desc)
            setShowBadge(false)
            setSound(null, null)
        }

        val processingChannel = NotificationChannel(
            CHANNEL_PROCESSING,
            getString(R.string.channel_processing_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_processing_desc)
            setShowBadge(false)
            setSound(null, null)
        }

        nm.createNotificationChannel(recordingChannel)
        nm.createNotificationChannel(processingChannel)
    }

    companion object {
        const val CHANNEL_RECORDING = "stillvoice_recording"
        const val CHANNEL_PROCESSING = "stillvoice_processing"
    }
}
