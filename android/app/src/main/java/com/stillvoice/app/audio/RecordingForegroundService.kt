package com.stillvoice.app.audio

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.stillvoice.app.MainActivity
import com.stillvoice.app.R
import com.stillvoice.app.StillVoiceApp
import com.stillvoice.app.model.RecorderStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground microphone recording service (`FOREGROUND_SERVICE_MICROPHONE`) with
 * persistent elapsed-time notification, Pause/Resume/Stop actions, and MediaSession lock-screen controls.
 */
class RecordingForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var mediaSession: MediaSession? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastPostedSecond = -1L
    private var lastStatus: RecorderStatus? = null

    override fun onCreate() {
        super.onCreate()
        mediaSession = MediaSession(this, "StillVoiceRecorder").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPause() {
                    appContainer().recorderEngine.pauseRecording()
                }

                override fun onPlay() {
                    appContainer().recorderEngine.resumeRecording()
                }

                override fun onStop() {
                    stopRecordingAndSave()
                }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                acquireWakeLock()
                startForegroundSafe(buildNotification(RecorderStatus.RECORDING, 0L))
                observeRecorderState()
            }
            ACTION_PAUSE -> {
                appContainer().recorderEngine.pauseRecording()
            }
            ACTION_RESUME -> {
                acquireWakeLock()
                appContainer().recorderEngine.resumeRecording()
            }
            ACTION_STOP -> {
                stopRecordingAndSave()
            }
            ACTION_STOP_SERVICE_ONLY -> {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        observerJob?.cancel()
        releaseWakeLock()
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        runCatching {
            val wl = wakeLock ?: (getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StillVoice::LiveRecording")
                ?.apply { setReferenceCounted(false) })
            wakeLock = wl
            if (wl != null && !wl.isHeld) {
                // 2-hour safety timeout prevents accidental battery drain if app is killed
                wl.acquire(2L * 60L * 60L * 1000L)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        wakeLock = null
    }

    private fun appContainer() = (application as StillVoiceApp).container

    private fun startForegroundSafe(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun observeRecorderState() {
        observerJob?.cancel()
        observerJob = serviceScope.launch {
            appContainer().recorderEngine.state.collectLatest { st ->
                val sec = st.elapsedMs / 1000L
                if (st.status == RecorderStatus.IDLE || st.status == RecorderStatus.ERROR) {
                    releaseWakeLock()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collectLatest
                }
                if (sec != lastPostedSecond || st.status != lastStatus) {
                    lastPostedSecond = sec
                    lastStatus = st.status
                    updateMediaSession(st.status, st.elapsedMs)
                    val nm = getSystemService(NotificationManager::class.java)
                    nm?.notify(NOTIFICATION_ID, buildNotification(st.status, st.elapsedMs))
                }
            }
        }
    }

    private fun stopRecordingAndSave() {
        serviceScope.launch {
            val container = appContainer()
            val result = container.recorderEngine.stopAndSave()
            val liveCleanPath = container.recorderEngine.lastLiveDenoisedPath
            val liveEngineName = container.recorderEngine.lastLiveDenoiseEngine ?: "Live Denoise"
            result.onSuccess { rec ->
                container.recordingRepository.upsertRecording(rec)
                val liveFile = liveCleanPath?.let { java.io.File(it) }
                    ?.takeIf { it.exists() && it.length() > com.stillvoice.app.storage.WavCodec.WAV_HEADER_SIZE }
                if (liveFile != null) {
                    val meta = runCatching { com.stillvoice.app.storage.WavCodec.parseHeader(liveFile) }.getOrNull()
                    val peaks = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.stillvoice.app.storage.WavCodec.extractPeaks(
                            liveFile,
                            com.stillvoice.app.storage.WavCodec.DEFAULT_WAVEFORM_BARS
                        )
                    }
                    val variant = com.stillvoice.app.model.ProcessedVariant(
                        id = java.util.UUID.randomUUID().toString(),
                        recordingId = rec.id,
                        preset = com.stillvoice.app.model.EnhancePreset.NATURAL,
                        filePath = liveFile.absolutePath,
                        format = com.stillvoice.app.model.AudioFormat.WAV,
                        sampleRateHz = meta?.sampleRateHz ?: rec.sampleRateHz,
                        channels = meta?.channels ?: rec.channels,
                        durationMs = meta?.durationMs ?: rec.durationMs,
                        fileSizeBytes = liveFile.length(),
                        engineName = liveEngineName,
                        wetDryMix = 1.0f,
                        peaks = peaks,
                        createdAtMs = System.currentTimeMillis()
                    )
                    container.recordingRepository.saveVariant(variant)
                }
            }
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun updateMediaSession(status: RecorderStatus, elapsedMs: Long) {
        val pbState = when (status) {
            RecorderStatus.RECORDING -> PlaybackState.STATE_PLAYING
            RecorderStatus.PAUSED -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        val state = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_STOP
            )
            .setState(pbState, elapsedMs, if (status == RecorderStatus.RECORDING) 1f else 0f)
            .build()
        mediaSession?.setPlaybackState(state)
    }

    private fun buildNotification(status: RecorderStatus, elapsedMs: Long): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val isPaused = status == RecorderStatus.PAUSED
        val toggleAction = if (isPaused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = getString(if (isPaused) R.string.action_resume else R.string.action_pause)
        val toggleIcon = if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause

        val togglePending = PendingIntent.getService(
            this,
            1,
            Intent(this, RecordingForegroundService::class.java).setAction(toggleAction),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPending = PendingIntent.getService(
            this,
            2,
            Intent(this, RecordingForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = getString(if (isPaused) R.string.notification_paused_title else R.string.notification_recording_title)
        val formattedTime = formatElapsed(elapsedMs)

        return NotificationCompat.Builder(this, StillVoiceApp.CHANNEL_RECORDING)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(formattedTime)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(toggleIcon, toggleLabel, togglePending)
            .addAction(android.R.drawable.ic_menu_save, getString(R.string.action_stop), stopPending)
            .build()
    }

    private fun formatElapsed(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hrs = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hrs > 0) "%d:%02d:%02d".format(hrs, mins, secs)
        else "%02d:%02d".format(mins, secs)
    }

    companion object {
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.stillvoice.app.action.REC_START"
        const val ACTION_PAUSE = "com.stillvoice.app.action.REC_PAUSE"
        const val ACTION_RESUME = "com.stillvoice.app.action.REC_RESUME"
        const val ACTION_STOP = "com.stillvoice.app.action.REC_STOP"
        const val ACTION_STOP_SERVICE_ONLY = "com.stillvoice.app.action.REC_STOP_ONLY"

        fun start(context: Context) {
            val intent = Intent(context, RecordingForegroundService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, RecordingForegroundService::class.java).setAction(action)
            context.startService(intent)
        }
    }
}
