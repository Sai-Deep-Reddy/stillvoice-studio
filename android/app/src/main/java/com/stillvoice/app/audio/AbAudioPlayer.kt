package com.stillvoice.app.audio

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.PlaybackState
import com.stillvoice.app.model.PlaybackStatus
import com.stillvoice.app.model.Recording
import com.stillvoice.app.storage.WavCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.pow

/**
 * Non-destructive A/B audio player switching seamlessly between `Original` / `Natural` /
 * `Strong` / `Podcast` / `Studio Cloud` variants at the **exact same playback position**.
 *
 * Includes:
 * - `PlaybackParams` variable speed (`0.5×–2.0×`)
 * - Real energy-scan **Skip Silence** jumps across quiet spans
 * - Seek to timestamp or markers
 */
class AbAudioPlayer {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var currentRecording: Recording? = null
    private var currentFilePath: String? = null
    private var progressJob: Job? = null
    private var silenceScanJob: Job? = null

    /** Chunk peak envelope (50 ms bins) for adaptive skip-silence scanning. */
    @Volatile
    private var silenceBins: FloatArray = FloatArray(0)
    @Volatile
    private var effectiveSkipThreshold: Float? = null
    private val silenceBinMs = SilenceSkipPlanner.DEFAULT_BIN_MS
    private var silenceThresholdLinear: Float = 10.0.pow(-42.0 / 20.0).toFloat()
    private var lastSkipSeekAtMs: Long = 0L

    fun setSkipSilenceThresholdDb(thresholdDb: Float) {
        silenceThresholdLinear = 10.0.pow((thresholdDb.coerceIn(-60f, -20f) / 20.0)).toFloat()
        if (silenceBins.isNotEmpty()) {
            effectiveSkipThreshold = SilenceSkipPlanner.computeAdaptiveThreshold(
                silenceBins,
                silenceThresholdLinear
            )
        }
    }

    fun loadRecording(
        recording: Recording,
        preset: EnhancePreset = EnhancePreset.ORIGINAL,
        autoPlay: Boolean = false
    ) {
        currentRecording = recording
        val targetPath = recording.filePathFor(preset)
        val effectivePreset = if (preset != EnhancePreset.ORIGINAL && recording.variantFor(preset) != null) {
            preset
        } else {
            EnhancePreset.ORIGINAL
        }
        val activeVariantId = recording.variantFor(effectivePreset)?.id
        prepareSource(
            recordingId = recording.id,
            filePath = targetPath,
            preset = effectivePreset,
            variantId = activeVariantId,
            seekToMs = 0L,
            autoPlay = autoPlay
        )
    }

    /**
     * Switches playback source between `Original` and any processed variant while keeping
     * the exact playback position and playing/paused state.
     */
    fun switchPreset(recording: Recording, preset: EnhancePreset) {
        currentRecording = recording
        val st = _state.value
        val sameRecording = st.recordingId == recording.id
        val preservePos = if (sameRecording) st.positionMs else 0L
        val shouldPlay = sameRecording && st.status == PlaybackStatus.PLAYING

        val variant = recording.variantFor(preset)
        val effectivePreset = if (preset != EnhancePreset.ORIGINAL && variant != null) preset else EnhancePreset.ORIGINAL
        val targetPath = variant?.filePath ?: recording.originalFilePath

        if (sameRecording && targetPath == currentFilePath && mediaPlayer != null) {
            _state.update { it.copy(activePreset = effectivePreset, activeVariantId = variant?.id) }
            return
        }

        val keepRange = sameRecording && st.isPreviewingRange && st.previewEndMs > st.previewStartMs
        prepareSource(
            recordingId = recording.id,
            filePath = targetPath,
            preset = effectivePreset,
            variantId = variant?.id,
            seekToMs = preservePos,
            autoPlay = shouldPlay,
            rangeStartMs = if (keepRange) st.previewStartMs else null,
            rangeEndMs = if (keepRange) st.previewEndMs else null
        )
    }

    /**
     * Lightweight preview helper for arbitrary WAV paths (e.g. Import & Enhance screen A/B preview).
     */
    fun previewFile(
        filePath: String,
        recordingId: String,
        preset: EnhancePreset,
        preservePosition: Boolean = true,
        autoPlay: Boolean = true
    ) {
        val st = _state.value
        val pos = if (preservePosition && st.recordingId == recordingId) st.positionMs else 0L
        val play = if (preservePosition && st.recordingId == recordingId) {
            st.status == PlaybackStatus.PLAYING || autoPlay
        } else autoPlay

        prepareSource(
            recordingId = recordingId,
            filePath = filePath,
            preset = preset,
            variantId = null,
            seekToMs = pos,
            autoPlay = play
        )
    }

    /**
     * Plays and smoothly loops the selected `[startMs, endMs]` range so the user can
     * audition trims before saving a non-destructive copy.
     */
    fun previewRange(
        recording: Recording,
        preset: EnhancePreset,
        startMs: Long,
        endMs: Long
    ) {
        currentRecording = recording
        val variant = recording.variantFor(preset)
        val effectivePreset = if (preset != EnhancePreset.ORIGINAL && variant != null) preset else EnhancePreset.ORIGINAL
        val targetPath = variant?.filePath ?: recording.originalFilePath
        val safeStart = startMs.coerceAtLeast(0L)
        val maxDur = recording.durationMs.coerceAtLeast(safeStart + 100L)
        val safeEnd = endMs.coerceIn(safeStart + 100L, maxDur)

        val sameLoaded = _state.value.recordingId == recording.id &&
            targetPath == currentFilePath &&
            mediaPlayer != null

        _state.update {
            it.copy(
                isPreviewingRange = true,
                previewStartMs = safeStart,
                previewEndMs = safeEnd
            )
        }

        if (sameLoaded) {
            val mp = mediaPlayer!!
            runCatching {
                mp.seekTo(safeStart.coerceAtMost(mp.duration.toLong().coerceAtLeast(0L)).toInt())
                applySpeedInternal(mp, _state.value.playbackSpeed)
                if (!mp.isPlaying) mp.start()
                _state.update {
                    it.copy(
                        status = PlaybackStatus.PLAYING,
                        activePreset = effectivePreset,
                        activeVariantId = variant?.id,
                        positionMs = safeStart,
                        isPreviewingRange = true,
                        previewStartMs = safeStart,
                        previewEndMs = safeEnd
                    )
                }
                startProgressTicker()
            }
        } else {
            prepareSource(
                recordingId = recording.id,
                filePath = targetPath,
                preset = effectivePreset,
                variantId = variant?.id,
                seekToMs = safeStart,
                autoPlay = true,
                rangeStartMs = safeStart,
                rangeEndMs = safeEnd
            )
        }
    }

    fun stopRangePreview() {
        val st = _state.value
        if (!st.isPreviewingRange) return
        pause()
        _state.update {
            it.copy(
                isPreviewingRange = false,
                previewStartMs = 0L,
                previewEndMs = 0L
            )
        }
    }

    fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            pause()
        } else {
            play()
        }
    }

    fun play() {
        val mp = mediaPlayer ?: return
        runCatching {
            applySpeedInternal(mp, _state.value.playbackSpeed)
            if (_state.value.status == PlaybackStatus.COMPLETED) {
                mp.seekTo(0)
            }
            mp.start()
            _state.update { it.copy(status = PlaybackStatus.PLAYING) }
            startProgressTicker()
        }
    }

    fun pause() {
        val mp = mediaPlayer ?: return
        runCatching {
            if (mp.isPlaying) mp.pause()
            _state.update {
                it.copy(
                    status = PlaybackStatus.PAUSED,
                    positionMs = mp.currentPosition.toLong().coerceAtLeast(0L),
                    isPreviewingRange = false
                )
            }
        }
        stopProgressTicker()
    }

    fun seekTo(positionMs: Long) {
        val mp = mediaPlayer ?: return
        val dur = _state.value.durationMs.coerceAtLeast(mp.duration.toLong().coerceAtLeast(0L))
        val target = positionMs.coerceIn(0L, dur)
        runCatching { mp.seekTo(target.toInt()) }
        _state.update { st ->
            val outOfRange = st.isPreviewingRange && (target < st.previewStartMs || target > st.previewEndMs)
            st.copy(
                positionMs = target,
                isPreviewingRange = if (outOfRange) false else st.isPreviewingRange
            )
        }
    }

    fun skipBy(deltaMs: Long) {
        seekTo(_state.value.positionMs + deltaMs)
    }

    fun setSpeed(speed: Float) {
        val safe = speed.coerceIn(0.5f, 2.0f)
        _state.update { it.copy(playbackSpeed = safe) }
        mediaPlayer?.let { mp ->
            if (mp.isPlaying) applySpeedInternal(mp, safe)
        }
    }

    fun setSkipSilence(enabled: Boolean) {
        _state.update { it.copy(skipSilenceEnabled = enabled) }
    }

    fun stop() {
        stopProgressTicker()
        silenceScanJob?.cancel()
        silenceScanJob = null
        releasePlayer()
        currentFilePath = null
        currentRecording = null
        silenceBins = FloatArray(0)
        _state.value = PlaybackState(
            playbackSpeed = _state.value.playbackSpeed,
            skipSilenceEnabled = _state.value.skipSilenceEnabled
        )
    }

    private fun prepareSource(
        recordingId: String,
        filePath: String,
        preset: EnhancePreset,
        variantId: String?,
        seekToMs: Long,
        autoPlay: Boolean,
        rangeStartMs: Long? = null,
        rangeEndMs: Long? = null
    ) {
        val file = File(filePath)
        if (!file.exists()) {
            _state.update {
                it.copy(
                    status = PlaybackStatus.ERROR,
                    recordingId = recordingId,
                    isPreviewingRange = false,
                    errorMessage = "Audio file not found."
                )
            }
            return
        }

        stopProgressTicker()
        silenceScanJob?.cancel()
        silenceScanJob = null
        releasePlayer()

        runCatching {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    val cur = _state.value
                    if (cur.isPreviewingRange && cur.previewEndMs > cur.previewStartMs) {
                        runCatching {
                            seekTo(cur.previewStartMs.toInt())
                            start()
                        }
                        _state.update { it.copy(positionMs = cur.previewStartMs, status = PlaybackStatus.PLAYING) }
                    } else {
                        stopProgressTicker()
                        _state.update {
                            it.copy(
                                status = PlaybackStatus.COMPLETED,
                                positionMs = it.durationMs,
                                isPreviewingRange = false
                            )
                        }
                    }
                }
                prepare()
            }

            val dur = mp.duration.toLong().coerceAtLeast(0L)
            val safeSeek = seekToMs.coerceIn(0L, dur)
            if (safeSeek > 0L) mp.seekTo(safeSeek.toInt())

            mediaPlayer = mp
            currentFilePath = filePath

            val isRange = rangeStartMs != null && rangeEndMs != null && rangeEndMs > rangeStartMs
            _state.update {
                it.copy(
                    status = if (autoPlay) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED,
                    recordingId = recordingId,
                    activePreset = preset,
                    activeVariantId = variantId,
                    positionMs = safeSeek,
                    durationMs = dur,
                    isPreviewingRange = isRange,
                    previewStartMs = if (isRange) rangeStartMs!!.coerceIn(0L, dur) else 0L,
                    previewEndMs = if (isRange) rangeEndMs!!.coerceIn(0L, dur) else 0L,
                    errorMessage = null
                )
            }

            // Pre-scan silence energy envelope asynchronously (cancelling any stale scan)
            silenceBins = FloatArray(0)
            effectiveSkipThreshold = null
            silenceScanJob = scope.launch(Dispatchers.IO) {
                val bins = computeSilenceBins(file, dur)
                val adaptive = SilenceSkipPlanner.computeAdaptiveThreshold(bins, silenceThresholdLinear)
                if (currentFilePath == file.absolutePath) {
                    silenceBins = bins
                    effectiveSkipThreshold = adaptive
                }
            }

            if (autoPlay) {
                applySpeedInternal(mp, _state.value.playbackSpeed)
                mp.start()
                startProgressTicker()
            }
        }.onFailure { err ->
            _state.update {
                it.copy(
                    status = PlaybackStatus.ERROR,
                    errorMessage = err.message ?: "Unable to play audio"
                )
            }
        }
    }

    private fun startProgressTicker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (true) {
                val mp = mediaPlayer ?: break
                if (!mp.isPlaying) break
                val pos = mp.currentPosition.toLong().coerceAtLeast(0L)
                val st = _state.value

                if (st.isPreviewingRange && st.previewEndMs > st.previewStartMs) {
                    if (pos >= st.previewEndMs - 40L) {
                        val loopStart = st.previewStartMs.coerceAtLeast(0L)
                        runCatching { mp.seekTo(loopStart.toInt()) }
                        _state.update { it.copy(positionMs = loopStart) }
                        delay(35L)
                        continue
                    }
                } else if (st.skipSilenceEnabled && silenceBins.isNotEmpty()) {
                    val nowMs = System.currentTimeMillis()
                    val activeThresh = effectiveSkipThreshold
                    if (activeThresh != null && nowMs - lastSkipSeekAtMs >= 500L) {
                        val jumpTarget = SilenceSkipPlanner.findNextJumpTargetMs(
                            bins = silenceBins,
                            binMs = silenceBinMs,
                            currentPosMs = pos,
                            durationMs = st.durationMs,
                            thresholdLinear = activeThresh
                        )
                        if (jumpTarget != null) {
                            lastSkipSeekAtMs = nowMs
                            // Soft mute across MediaPlayer seek avoids click/pop when joining clips
                            runCatching {
                                mp.setVolume(0f, 0f)
                                mp.seekTo(jumpTarget.toInt())
                            }
                            _state.update { it.copy(positionMs = jumpTarget) }
                            delay(28L)
                            runCatching { mp.setVolume(1f, 1f) }
                            delay(22L)
                            continue
                        }
                    }
                }

                _state.update { it.copy(positionMs = pos) }
                delay(35L)
            }
        }
    }

    private fun stopProgressTicker() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun applySpeedInternal(mp: MediaPlayer, speed: Float) {
        runCatching {
            val params = PlaybackParams().setSpeed(speed).setPitch(1.0f)
            mp.playbackParams = params
        }
    }

    private fun releasePlayer() {
        mediaPlayer?.let { mp ->
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
    }

    private fun computeSilenceBins(file: File, durationMs: Long): FloatArray {
        if (durationMs <= 0L) return FloatArray(0)
        val count = ((durationMs / silenceBinMs) + 1L).toInt().coerceIn(1, 24_000)
        return runCatching { WavCodec.extractPeaks(file, count) }.getOrDefault(FloatArray(0))
    }
}
