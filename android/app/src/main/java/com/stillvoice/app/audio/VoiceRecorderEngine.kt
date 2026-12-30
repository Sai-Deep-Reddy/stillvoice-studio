package com.stillvoice.app.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import com.stillvoice.app.ai.ModelManager
import com.stillvoice.app.model.AudioDspContract
import com.stillvoice.app.model.AudioFormat
import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.LiveDenoiserSession
import com.stillvoice.app.model.Marker
import com.stillvoice.app.model.RecorderState
import com.stillvoice.app.model.RecorderStatus
import com.stillvoice.app.model.Recording
import com.stillvoice.app.model.RecordingSource
import com.stillvoice.app.storage.AudioFileStorage
import com.stillvoice.app.storage.WavCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * High-fidelity pure-PCM16 AudioRecord engine:
 * - Prefers 48 kHz (falls back automatically to 44.1 kHz if device rejects 48 kHz)
 * - Disables OEM NoiseSuppressor / AGC / AEC so master recordings remain uncolored
 * - Software mic gain (dB) with soft-limiter knee to prevent harsh digital clipping
 * - Live RMS / peak dBFS meters + clipping warning (>= -0.5 dBFS)
 * - Live waveform ring buffer (`StateFlow<RecorderState>`)
 * - Pause/Resume & timestamp marker dropping
 * - Optional low-latency headphone monitoring routed through [AudioDspContract]
 */
class VoiceRecorderEngine(
    private val context: Context,
    private val fileStorage: AudioFileStorage,
    private val dspEngineProvider: () -> AudioDspContract?,
    private val liveDenoiserFactory: ((preferredModelId: String, sampleRateHz: Int) -> LiveDenoiserSession?)? = null
) {
    private val _state = MutableStateFlow(RecorderState())
    val state: StateFlow<RecorderState> = _state.asStateFlow()

    private val isRecordingFlag = AtomicBoolean(false)
    private val isPausedFlag = AtomicBoolean(false)
    private val liveMonitorFlag = AtomicBoolean(false)
    private val autoDenoiseFlag = AtomicBoolean(false)
    private val liveDenoiseFlag = AtomicBoolean(false)
    private val liveWorkerShouldStop = AtomicBoolean(false)
    private val liveBypassedFlag = AtomicBoolean(false)

    @Volatile
    private var micGainDb: Float = 0f

    @Volatile
    private var monitorPreset: EnhancePreset = EnhancePreset.NATURAL

    @Volatile
    private var preferredDenoiserId: String = "auto"

    @Volatile
    var lastLiveDenoisedPath: String? = null
        private set

    @Volatile
    var lastLiveDenoiseEngine: String? = null
        private set

    private var activeRecordingId: String? = null
    private var activeOutputFile: File? = null
    private var activeLiveOutputFile: File? = null
    private var activeLiveTempFile: File? = null
    private var activeLiveEngineName: String? = null
    private var activeSampleRateHz: Int = 48_000
    private var activeChannels: Int = 1
    private var captureThread: Thread? = null
    private var liveDenoiseThread: Thread? = null
    private var liveChunkQueue: ArrayBlockingQueue<FloatArray>? = null
    private var totalFramesWritten: Long = 0L

    private val waveBars = ArrayDeque<Float>(WAVEFORM_HISTORY_SIZE)
    private val pendingMarkers = mutableListOf<Marker>()

    fun setMicGainDb(gainDb: Float) {
        val clamped = gainDb.coerceIn(-12f, 24f)
        micGainDb = clamped
        _state.update { it.copy(micGainDb = clamped) }
    }

    fun setLiveMonitorEnabled(enabled: Boolean) {
        liveMonitorFlag.set(enabled)
        _state.update { it.copy(liveMonitorEnabled = enabled) }
    }

    fun setAutoDenoiseEnabled(enabled: Boolean) {
        autoDenoiseFlag.set(enabled)
        _state.update { it.copy(autoDenoiseEnabled = enabled) }
    }

    fun setLiveDenoiseEnabled(enabled: Boolean) {
        liveDenoiseFlag.set(enabled)
        _state.update { it.copy(liveDenoiseEnabled = enabled) }
    }

    fun setPreferredDenoiserId(id: String) {
        preferredDenoiserId = id.trim().ifBlank { "auto" }
    }

    fun setMonitorPreset(preset: EnhancePreset) {
        monitorPreset = if (preset == EnhancePreset.STUDIO_CLOUD) EnhancePreset.PODCAST else preset
    }

    fun dropMarker(label: String? = null): Marker? {
        val recId = activeRecordingId ?: return null
        val status = _state.value.status
        if (status != RecorderStatus.RECORDING && status != RecorderStatus.PAUSED) return null
        val ts = _state.value.elapsedMs
        val markerLabel = label?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Marker ${pendingMarkers.size + 1}"
        val marker = Marker(
            id = UUID.randomUUID().toString(),
            recordingId = recId,
            timestampMs = ts,
            label = markerLabel,
            createdAtMs = System.currentTimeMillis()
        )
        synchronized(pendingMarkers) {
            pendingMarkers.add(marker)
            _state.update { it.copy(markers = pendingMarkers.toList()) }
        }
        return marker
    }

    @SuppressLint("MissingPermission")
    fun startRecording(
        preferredSampleRateHz: Int = 48_000,
        channels: Int = 1,
        micGainDb: Float = this.micGainDb,
        liveMonitor: Boolean = liveMonitorFlag.get(),
        autoDenoise: Boolean = autoDenoiseFlag.get()
    ): Result<Unit> = runCatching {
        if (isRecordingFlag.get()) {
            return@runCatching
        }

        val ch = channels.coerceIn(1, 2)
        val channelConfig = if (ch == 2) AndroidAudioFormat.CHANNEL_IN_STEREO else AndroidAudioFormat.CHANNEL_IN_MONO
        val encoding = AndroidAudioFormat.ENCODING_PCM_16BIT

        val candidates = if (preferredSampleRateHz == 44_100) {
            listOf(44_100, 48_000)
        } else {
            listOf(48_000, 44_100)
        }

        var selectedRate = 48_000
        var audioRecord: AudioRecord? = null
        var minBufBytes = 0

        for (rate in candidates) {
            val minBuf = AudioRecord.getMinBufferSize(rate, channelConfig, encoding)
            if (minBuf <= 0) continue
            val bufSize = max(minBuf * 2, rate / 10 * 2 * ch)
            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    rate,
                    channelConfig,
                    encoding,
                    bufSize
                ).takeIf { it.state == AudioRecord.STATE_INITIALIZED }
                    ?: AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        rate,
                        channelConfig,
                        encoding,
                        bufSize
                    )
            }.getOrNull()

            if (recorder != null && recorder.state == AudioRecord.STATE_INITIALIZED) {
                audioRecord = recorder
                selectedRate = rate
                minBufBytes = bufSize
                break
            } else {
                recorder?.release()
            }
        }

        val recorder = audioRecord ?: error("Could not initialize microphone hardware.")

        // Disable OEM audio effects so raw studio master remains uncolored
        disableOemEffects(recorder.audioSessionId)

        val recordingId = UUID.randomUUID().toString()
        val masterFile = fileStorage.createMasterFile(recordingId)

        lastLiveDenoisedPath = null
        lastLiveDenoiseEngine = null
        activeRecordingId = recordingId
        activeOutputFile = masterFile
        activeLiveOutputFile = null
        activeLiveTempFile = null
        activeLiveEngineName = null
        activeSampleRateHz = selectedRate
        activeChannels = ch
        totalFramesWritten = 0L
        this.micGainDb = micGainDb.coerceIn(-12f, 24f)
        liveMonitorFlag.set(liveMonitor)
        autoDenoiseFlag.set(autoDenoise)
        liveBypassedFlag.set(false)
        liveWorkerShouldStop.set(false)
        isPausedFlag.set(false)
        isRecordingFlag.set(true)
        synchronized(waveBars) { waveBars.clear() }
        synchronized(pendingMarkers) { pendingMarkers.clear() }

        val enableLiveDenoise = liveDenoiseFlag.get()
        if (enableLiveDenoise) {
            val liveTarget = fileStorage.createVariantFile(recordingId, EnhancePreset.NATURAL, "liveclean")
            val liveTmp = File(liveTarget.parentFile, ".${liveTarget.name}.${System.nanoTime()}.tmp")
            val queue = ArrayBlockingQueue<FloatArray>(LIVE_QUEUE_CAPACITY)
            activeLiveOutputFile = liveTarget
            activeLiveTempFile = liveTmp
            liveChunkQueue = queue
            liveDenoiseThread = Thread({
                // Keep neural denoiser on big Cortex-A76 cores without preempting URGENT_AUDIO capture
                Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
                runLiveDenoiseLoop(queue, liveTmp, liveTarget, selectedRate)
            }, "StillVoice-LiveDenoise").apply { start() }
        } else {
            liveChunkQueue = null
            liveDenoiseThread = null
        }

        _state.value = RecorderState(
            status = RecorderStatus.RECORDING,
            elapsedMs = 0L,
            rmsDbfs = -96f,
            peakDbfs = -96f,
            isClipping = false,
            liveWaveform = emptyList(),
            markers = emptyList(),
            micGainDb = this.micGainDb,
            sampleRateHz = selectedRate,
            channels = ch,
            liveMonitorEnabled = liveMonitor,
            autoDenoiseEnabled = autoDenoise,
            liveDenoiseEnabled = enableLiveDenoise,
            liveDenoiseActiveEngine = if (enableLiveDenoise) "Starting…" else "",
            liveDenoiseBypassed = false
        )

        dspEngineProvider()?.reset()

        val readShortsCount = (selectedRate / 50) * ch // ~20 ms chunks
        captureThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            runCaptureLoop(recorder, masterFile, selectedRate, ch, readShortsCount, minBufBytes)
        }, "StillVoice-Capture").apply { start() }
    }

    fun pauseRecording() {
        if (!isRecordingFlag.get() || isPausedFlag.get()) return
        isPausedFlag.set(true)
        _state.update {
            it.copy(
                status = RecorderStatus.PAUSED,
                rmsDbfs = -96f,
                peakDbfs = -96f,
                isClipping = false
            )
        }
    }

    fun resumeRecording() {
        if (!isRecordingFlag.get() || !isPausedFlag.get()) return
        isPausedFlag.set(false)
        _state.update { it.copy(status = RecorderStatus.RECORDING) }
    }

    suspend fun stopAndSave(): Result<Recording> = withContext(Dispatchers.IO) {
        runCatching {
            val recId = activeRecordingId ?: error("No active recording")
            val outFile = activeOutputFile ?: error("Missing recording file")
            val sampleRate = activeSampleRateHz
            val channels = activeChannels

            _state.update { it.copy(status = RecorderStatus.SAVING) }
            isRecordingFlag.set(false)
            isPausedFlag.set(false)
            captureThread?.join(3000L)
            captureThread = null

            // Drain and finalize side-by-side live denoised WAV completely so it is ALWAYS saved
            // as the Clean variant (never orphaned on disk when recording > 15s!)
            liveWorkerShouldStop.set(true)
            val queuedRemainingMs = ((liveChunkQueue?.size ?: 0) * 20L).coerceAtLeast(0L)
            val drainWaitMs = (30_000L + queuedRemainingMs * 3L).coerceIn(30_000L, 180_000L)
            val worker = liveDenoiseThread
            if (worker != null) {
                worker.join(drainWaitMs)
                if (worker.isAlive) {
                    runCatching {
                        android.util.Log.w("StillVoice", "Live denoise still draining after ${drainWaitMs}ms; waiting extra 60s")
                    }
                    worker.join(60_000L)
                }
            }
            liveDenoiseThread = null
            liveChunkQueue = null

            val liveFinal = activeLiveOutputFile
            if (liveFinal != null && liveFinal.exists() && liveFinal.length() > WavCodec.WAV_HEADER_SIZE) {
                lastLiveDenoisedPath = liveFinal.absolutePath
                lastLiveDenoiseEngine = activeLiveEngineName ?: "Live Denoise"
            }

            if (!outFile.exists() || outFile.length() <= WavCodec.WAV_HEADER_SIZE) {
                fileStorage.deleteFileSafely(outFile.absolutePath)
                error("Recording is empty.")
            }

            WavCodec.patchWavHeader(outFile, sampleRate, channels, 16)
            val meta = WavCodec.parseHeader(outFile)
            val peaks = WavCodec.extractPeaks(outFile, WavCodec.DEFAULT_WAVEFORM_BARS)
            val markersCopy = synchronized(pendingMarkers) { pendingMarkers.toList() }

            val now = System.currentTimeMillis()
            val timestampTitle = SimpleDateFormat("MMM d · HH:mm", Locale.getDefault()).format(Date(now))
            val recording = Recording(
                id = recId,
                title = "Recording $timestampTitle",
                source = RecordingSource.RECORDED,
                originalFilePath = outFile.absolutePath,
                originalFileName = outFile.name,
                format = AudioFormat.WAV,
                sampleRateHz = meta.sampleRateHz,
                channels = meta.channels,
                durationMs = meta.durationMs,
                fileSizeBytes = outFile.length(),
                markers = markersCopy,
                peaks = peaks,
                createdAtMs = now,
                updatedAtMs = now
            )

            activeRecordingId = null
            activeOutputFile = null
            activeLiveOutputFile = null
            activeLiveTempFile = null
            activeLiveEngineName = null

            _state.update {
                RecorderState(
                    micGainDb = micGainDb,
                    sampleRateHz = sampleRate,
                    channels = channels,
                    liveMonitorEnabled = liveMonitorFlag.get(),
                    autoDenoiseEnabled = autoDenoiseFlag.get(),
                    liveDenoiseEnabled = liveDenoiseFlag.get(),
                    lastSavedRecordingId = recording.id
                )
            }

            recording
        }.onFailure { err ->
            _state.update {
                it.copy(
                    status = RecorderStatus.ERROR,
                    errorMessage = err.message ?: "Failed to save recording"
                )
            }
        }
    }

    fun discardRecording() {
        isRecordingFlag.set(false)
        isPausedFlag.set(false)
        liveWorkerShouldStop.set(true)
        captureThread?.join(1500L)
        captureThread = null
        liveDenoiseThread?.join(1500L)
        liveDenoiseThread = null
        liveChunkQueue = null
        activeOutputFile?.let { fileStorage.deleteFileSafely(it.absolutePath) }
        activeLiveOutputFile?.let { fileStorage.deleteFileSafely(it.absolutePath) }
        activeLiveTempFile?.let { fileStorage.deleteFileSafely(it.absolutePath) }
        activeRecordingId = null
        activeOutputFile = null
        activeLiveOutputFile = null
        activeLiveTempFile = null
        activeLiveEngineName = null
        lastLiveDenoisedPath = null
        lastLiveDenoiseEngine = null
        synchronized(waveBars) { waveBars.clear() }
        synchronized(pendingMarkers) { pendingMarkers.clear() }
        _state.value = RecorderState(
            micGainDb = micGainDb,
            liveMonitorEnabled = liveMonitorFlag.get(),
            autoDenoiseEnabled = autoDenoiseFlag.get(),
            liveDenoiseEnabled = liveDenoiseFlag.get()
        )
    }

    private fun runCaptureLoop(
        recorder: AudioRecord,
        outputFile: File,
        sampleRateHz: Int,
        channels: Int,
        chunkShorts: Int,
        @Suppress("UNUSED_PARAMETER") minBufBytes: Int
    ) {
        val readBuf = ShortArray(chunkShorts)
        val monoFloatBuf = FloatArray(chunkShorts / max(1, channels))
        val byteBuf = ByteArray(chunkShorts * 2)
        var monitorTrack: AudioTrack? = null
        var monitorWriteBuf: ShortArray? = null

        try {
            BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { bos ->
                WavCodec.writeWavHeader(bos, 0L, sampleRateHz, channels, 16)
                recorder.startRecording()
                var lastUiUpdateMs = 0L

                while (isRecordingFlag.get()) {
                    val read = recorder.read(readBuf, 0, readBuf.size)
                    if (read <= 0) {
                        if (read == AudioRecord.ERROR_INVALID_OPERATION || read == AudioRecord.ERROR_BAD_VALUE) {
                            break
                        }
                        continue
                    }

                    if (isPausedFlag.get()) {
                        // Release monitor audio track cleanly while paused
                        val track = monitorTrack
                        if (track != null) {
                            runCatching { track.pause(); track.flush() }
                        }
                        continue
                    }

                    val gainLinear = dbToLinear(micGainDb)
                    val clipLinear = dbToLinear(CLIP_THRESHOLD_DBFS)
                    val frames = read / channels
                    var sumSq = 0.0
                    var maxAbs = 0f
                    var hotSamples = 0

                    var bIdx = 0
                    for (f in 0 until frames) {
                        var monoSum = 0f
                        for (c in 0 until channels) {
                            val idx = f * channels + c
                            val raw = readBuf[idx] / 32768f
                            val gained = softLimit(raw * gainLinear)
                            monoSum += gained
                            val absVal = abs(gained)
                            if (absVal > maxAbs) maxAbs = absVal
                            if (absVal >= clipLinear) hotSamples++
                            sumSq += gained * gained
                            val pcm = (gained * 32767f).roundToInt().coerceIn(-32768, 32767)
                            byteBuf[bIdx++] = (pcm and 0xFF).toByte()
                            byteBuf[bIdx++] = ((pcm ushr 8) and 0xFF).toByte()
                        }
                        monoFloatBuf[f] = monoSum / channels
                    }

                    bos.write(byteBuf, 0, bIdx)
                    totalFramesWritten += frames

                    // Non-blocking enqueue to dedicated live denoiser worker (never stalls AudioRecord!)
                    val liveQueue = liveChunkQueue
                    if (liveQueue != null && frames > 0) {
                        val copy = monoFloatBuf.copyOf(frames)
                        if (!liveQueue.offer(copy)) {
                            // Queue full (60s buffer exceeded) — drop oldest 20 ms frame to keep capture lock-free
                            liveQueue.poll()
                            liveQueue.offer(copy)
                        }
                    }

                    // Optional low-latency headphone monitoring routed through live DSP
                    if (liveMonitorFlag.get()) {
                        if (monitorTrack == null) {
                            monitorTrack = createMonitorTrack(sampleRateHz)
                            monitorWriteBuf = ShortArray(monoFloatBuf.size)
                            monitorTrack?.play()
                        }
                        dspEngineProvider()?.processFrame(
                            samples = monoFloatBuf,
                            count = frames,
                            sampleRateHz = sampleRateHz,
                            preset = monitorPreset,
                            wetDryMix = 1.0f
                        )
                        val outShort = monitorWriteBuf!!
                        for (i in 0 until frames) {
                            outShort[i] = (monoFloatBuf[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                        }
                        monitorTrack?.write(outShort, 0, frames, AudioTrack.WRITE_NON_BLOCKING)
                    } else if (monitorTrack != null) {
                        val track = monitorTrack
                        runCatching { track?.stop(); track?.release() }
                        monitorTrack = null
                        monitorWriteBuf = null
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdateMs >= 45L) {
                        lastUiUpdateMs = now
                        val totalSamples = max(1, read)
                        val rms = sqrt(sumSq / totalSamples).toFloat()
                        val rmsDb = linearToDbfs(rms)
                        val peakDb = linearToDbfs(maxAbs)
                        val isClip = hotSamples >= CLIP_CONSECUTIVE_SAMPLES_THRESHOLD
                        val barAmp = perceptualWaveformAmp(maxAbs, rms)

                        val waveSnapshot = synchronized(waveBars) {
                            if (waveBars.size >= WAVEFORM_HISTORY_SIZE) waveBars.removeFirst()
                            waveBars.addLast(barAmp)
                            waveBars.toList()
                        }
                        val elapsedMs = (totalFramesWritten * 1000L) / sampleRateHz
                        _state.update {
                            it.copy(
                                elapsedMs = elapsedMs,
                                rmsDbfs = rmsDb,
                                peakDbfs = peakDb,
                                isClipping = isClip,
                                liveWaveform = waveSnapshot
                            )
                        }
                    }
                }
                bos.flush()
            }
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    status = RecorderStatus.ERROR,
                    errorMessage = t.message ?: "Recording error"
                )
            }
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            runCatching { monitorTrack?.stop() }
            runCatching { monitorTrack?.release() }
        }
    }

    private fun runLiveDenoiseLoop(
        queue: ArrayBlockingQueue<FloatArray>,
        tempFile: File,
        targetFile: File,
        sampleRateHz: Int
    ) {
        var session: LiveDenoiserSession? = runCatching {
            liveDenoiserFactory?.invoke(preferredDenoiserId, sampleRateHz)
        }.getOrNull()

        val engineLabel = session?.engineName ?: "DSP Fallback"
        activeLiveEngineName = engineLabel
        _state.update {
            it.copy(
                liveDenoiseActiveEngine = engineLabel,
                liveDenoiseBypassed = session == null && liveBypassedFlag.get()
            )
        }

        var writtenFrames = 0L
        var rollingRatio = 0.0
        var fallbackSession: LiveDenoiserSession? = null
        var lastWrittenSample = 0f
        var pcmBytes = ByteArray(65_536)
        // Coalesce 20 ms capture chunks into ~480 ms contiguous blocks (23,040 samples @ 48 kHz =
        // 48 × 480-sample 10 ms hops = 7,680 samples @ 16 kHz = 48 × 160-sample 10 ms hops).
        // Cuts JNI + resampling + GC overhead by 24× and keeps Dimensity 6020 cooler on 10-min takes!
        val targetBatchSamples = ((sampleRateHz * LIVE_BATCH_TARGET_MS) / 1000).coerceAtLeast(sampleRateHz / 5)

        try {
            tempFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
            BufferedOutputStream(FileOutputStream(tempFile), 64 * 1024).use { bos ->
                WavCodec.writeWavHeader(bos, 0L, sampleRateHz, channels = 1, bitsPerSample = 16)

                fun writeOut(out: FloatArray) {
                    if (out.isEmpty()) return
                    val needed = out.size * 2
                    if (pcmBytes.size < needed) pcmBytes = ByteArray(needed)
                    var b = 0
                    for (i in out.indices) {
                        val s = out[i].coerceIn(-1f, 1f)
                        val v = (s * 32767f).roundToInt().coerceIn(-32768, 32767)
                        pcmBytes[b++] = (v and 0xFF).toByte()
                        pcmBytes[b++] = ((v ushr 8) and 0xFF).toByte()
                    }
                    bos.write(pcmBytes, 0, b)
                    writtenFrames += out.size
                    lastWrittenSample = out[out.size - 1].coerceIn(-1f, 1f)
                }

                while (!liveWorkerShouldStop.get() || queue.isNotEmpty()) {
                    val firstChunk = queue.poll(60L, TimeUnit.MILLISECONDS) ?: continue
                    val batch = coalesceLiveBatch(
                        queue = queue,
                        firstChunk = firstChunk,
                        targetBatchSamples = targetBatchSamples,
                        stopping = liveWorkerShouldStop.get()
                    )

                    val activeSession = session
                    var switchedToFallback = false
                    val output: FloatArray = if (activeSession != null) {
                        val t0 = System.nanoTime()
                        val processedResult = runCatching {
                            activeSession.processChunk(batch, batch.size, sampleRateHz)
                        }
                        val processed = processedResult.getOrElse {
                            val tail = runCatching { activeSession.flush() }.getOrDefault(FloatArray(0))
                            if (tail.isNotEmpty()) writeOut(tail)
                            if (fallbackSession == null) {
                                fallbackSession = runCatching {
                                    liveDenoiserFactory?.invoke(
                                        ModelManager.DENOISER_BUILTIN_DSP,
                                        sampleRateHz
                                    )
                                }.getOrNull()
                            }
                            val replacement = fallbackSession
                            if (replacement != null && activeSession !== replacement) {
                                runCatching { activeSession.release() }
                                session = replacement
                                switchedToFallback = true
                            }
                            replacement?.processChunk(batch, batch.size, sampleRateHz) ?: batch
                        }
                        val elapsedNs = (System.nanoTime() - t0).toDouble()
                        if (processed.isNotEmpty()) {
                            val inDurNs = (batch.size.toDouble() / sampleRateHz.toDouble()) * 1_000_000_000.0
                            val rtf = if (inDurNs > 0.0) elapsedNs / inDurNs else 0.0
                            rollingRatio = if (rollingRatio == 0.0) rtf else rollingRatio * 0.85 + rtf * 0.15
                            // Only fall back gracefully if sustained RTF > 1.80 AND backlog > 30s of audio
                            // after 10s of warmup; flush active session first so there is zero click/cut!
                            if (rollingRatio > 1.80 &&
                                queue.size > LIVE_BACKLOG_FALLBACK_CHUNKS &&
                                writtenFrames > sampleRateHz * 10L
                            ) {
                                if (fallbackSession == null) {
                                    fallbackSession = runCatching {
                                        liveDenoiserFactory?.invoke(
                                            ModelManager.DENOISER_BUILTIN_DSP,
                                            sampleRateHz
                                        )
                                    }.getOrNull()
                                }
                                if (fallbackSession != null && activeSession !== fallbackSession) {
                                    val tail = runCatching { activeSession.flush() }.getOrDefault(FloatArray(0))
                                    if (tail.isNotEmpty()) writeOut(tail)
                                    runCatching { activeSession.release() }
                                    session = fallbackSession
                                    switchedToFallback = true
                                    activeLiveEngineName = "$engineLabel (DSP fallback)"
                                    _state.update {
                                        it.copy(
                                            liveDenoiseBypassed = false,
                                            liveDenoiseActiveEngine = "$engineLabel (DSP fallback)"
                                        )
                                    }
                                }
                            }
                        }
                        processed
                    } else {
                        batch
                    }

                    if (switchedToFallback && output.size > 1) {
                        val fadeLen = minOf(128, output.size)
                        val prev = lastWrittenSample
                        for (i in 0 until fadeLen) {
                            val alpha = (0.5 * (1.0 - kotlin.math.cos(kotlin.math.PI * (i + 1).toDouble() / (fadeLen + 1).toDouble()))).toFloat()
                            output[i] = prev * (1f - alpha) + output[i] * alpha
                        }
                    }
                    writeOut(output)
                }
                // Flush buffered tail from live engines cleanly
                if (session != null) {
                    val tail = runCatching { session.flush() }.getOrDefault(FloatArray(0))
                    writeOut(tail)
                }
                bos.flush()
            }

            if (writtenFrames > 0L && tempFile.exists()) {
                WavCodec.patchWavHeader(tempFile, sampleRateHz, channels = 1, bitsPerSample = 16)
                WavCodec.atomicReplace(tempFile, targetFile)
            } else {
                tempFile.delete()
            }
        } catch (t: Throwable) {
            runCatching { android.util.Log.e("StillVoice", "Live denoise worker failed", t) }
            _state.update {
                it.copy(
                    liveDenoiseBypassed = true,
                    liveDenoiseActiveEngine = "Error: ${t.javaClass.simpleName}"
                )
            }
            tempFile.delete()
        } finally {
            runCatching { session?.release() }
            if (fallbackSession !== session) runCatching { fallbackSession?.release() }
        }
    }

    private fun createMonitorTrack(sampleRateHz: Int): AudioTrack? = runCatching {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AndroidAudioFormat.CHANNEL_OUT_MONO,
            AndroidAudioFormat.ENCODING_PCM_16BIT
        )
        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AndroidAudioFormat.Builder()
                    .setEncoding(AndroidAudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AndroidAudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuf, sampleRateHz / 25 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        builder.build()
    }.getOrNull()

    private fun disableOemEffects(audioSessionId: Int) {
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(audioSessionId)?.apply {
                    enabled = false
                }
            }
        }
        runCatching {
            if (AutomaticGainControl.isAvailable()) {
                AutomaticGainControl.create(audioSessionId)?.apply {
                    enabled = false
                }
            }
        }
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(audioSessionId)?.apply {
                    enabled = false
                }
            }
        }
    }

    companion object {
        const val WAVEFORM_HISTORY_SIZE = 80
        const val CLIP_THRESHOLD_DBFS = -0.35f
        const val CLIP_CONSECUTIVE_SAMPLES_THRESHOLD = 4
        const val LIVE_QUEUE_CAPACITY = 6000 // ~120 seconds (2 min) of 20 ms chunks
        const val LIVE_BATCH_TARGET_MS = 480 // 480 ms contiguous batch (48 × 10 ms neural hops)
        const val LIVE_BACKLOG_FALLBACK_CHUNKS = 1500 // 30 seconds backlog threshold

        /**
         * Coalesces small 20 ms capture chunks from [queue] into a single contiguous block
         * of ~[targetBatchSamples] samples so JNI/ONNX & resamplers run 12× less often
         * without 20 ms boundary discontinuities.
         */
        fun coalesceLiveBatch(
            queue: ArrayBlockingQueue<FloatArray>,
            firstChunk: FloatArray,
            targetBatchSamples: Int,
            stopping: Boolean
        ): FloatArray {
            if (firstChunk.size >= targetBatchSamples) return firstChunk
            val parts = ArrayList<FloatArray>(16)
            parts.add(firstChunk)
            var total = firstChunk.size

            while (total < targetBatchSamples) {
                val next = if (stopping) {
                    queue.poll()
                } else {
                    queue.poll() ?: queue.poll(22L, TimeUnit.MILLISECONDS)
                } ?: break
                parts.add(next)
                total += next.size
            }

            if (parts.size == 1) return firstChunk
            val merged = FloatArray(total)
            var offset = 0
            for (p in parts) {
                System.arraycopy(p, 0, merged, offset, p.size)
                offset += p.size
            }
            return merged
        }

        /** Soft-limiter curve keeping signal transparent below 0.85 and smoothly saturating above. */
        fun softLimit(sample: Float): Float {
            val a = abs(sample)
            if (a <= 0.85f) return sample
            val sign = if (sample >= 0f) 1f else -1f
            val excess = (a - 0.85f) / 0.15f
            val limited = 0.85f + 0.145f * tanh(excess.toDouble()).toFloat()
            return (sign * limited).coerceIn(-0.998f, 0.998f)
        }

        fun dbToLinear(db: Float): Float = 10.0.pow((db / 20.0)).toFloat()

        fun linearToDbfs(linear: Float): Float {
            if (linear <= 1e-5f) return -96f
            return (20f * log10(linear)).coerceIn(-96f, 0f)
        }

        /**
         * Perceptual dBFS waveform amplitude mapping so normal -24 dB speech fills
         * the live waveform naturally instead of looking flat.
         * Maps -54..0 dBFS -> 0..1 with a gentle 0.95 power curve.
         */
        fun perceptualWaveformAmp(peakLinear: Float, rmsLinear: Float): Float {
            val blended = (0.65f * peakLinear + 0.35f * rmsLinear).coerceAtLeast(0f)
            val dbfs = linearToDbfs(blended)
            val normalized = ((dbfs + 54f) / 54f).coerceIn(0f, 1f)
            return normalized.toDouble().pow(0.95).toFloat().coerceIn(0f, 1f)
        }
    }
}
