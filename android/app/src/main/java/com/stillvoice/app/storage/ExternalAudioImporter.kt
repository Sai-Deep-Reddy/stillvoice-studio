package com.stillvoice.app.storage

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import com.stillvoice.app.model.AudioFormat
import com.stillvoice.app.model.Recording
import com.stillvoice.app.model.RecordingSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

data class ImportedFileInfo(
    val displayName: String,
    val title: String,
    val sizeBytes: Long,
    val mimeType: String?
)

/**
 * Decodes ANY user-picked Android audio file (WAV, M4A, MP3, FLAC, OGG/Opus, AAC, 3GP, etc.)
 * into an internal sandbox 48 kHz PCM16 WAV master using zero-GPL MediaExtractor + MediaCodec.
 */
class ExternalAudioImporter(
    private val context: Context,
    private val fileStorage: AudioFileStorage
) {
    fun queryDisplayInfo(uri: Uri): ImportedFileInfo {
        var displayName = "imported_audio"
        var sizeBytes = 0L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        val title = displayName.substringBeforeLast('.').ifBlank { "Imported Audio" }
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return ImportedFileInfo(
            displayName = displayName,
            title = title,
            sizeBytes = sizeBytes,
            mimeType = mime
        )
    }

    suspend fun importUri(
        uri: Uri,
        targetSampleRateHz: Int = 48_000,
        targetChannels: Int = 1,
        onProgress: ((Float) -> Unit)? = null
    ): Result<Recording> = withContext(Dispatchers.IO) {
        runCatching {
            val info = queryDisplayInfo(uri)
            val recordingId = UUID.randomUUID().toString()
            val masterFile = fileStorage.createMasterFile(recordingId)
            val outChannels = targetChannels.coerceIn(1, 2)

            // Fast path: copy & parse raw PCM16 WAV if already a simple WAV? Still decode cleanly
            // through MediaExtractor+MediaCodec so resampling + channel normalization are uniform,
            // with fallback to direct WavCodec reader if codec rejects unusual WAV headers.
            val decodedOk = runCatching {
                decodeWithMediaCodec(
                    uri = uri,
                    outputWav = masterFile,
                    targetSampleRate = targetSampleRateHz,
                    targetChannels = outChannels,
                    onProgress = onProgress
                )
            }.isSuccess

            if (!decodedOk || !masterFile.exists() || masterFile.length() <= WavCodec.WAV_HEADER_SIZE) {
                importWavFallback(
                    uri = uri,
                    outputWav = masterFile,
                    targetSampleRate = targetSampleRateHz
                )
            }

            onProgress?.invoke(0.92f)
            val meta = WavCodec.parseHeader(masterFile)
            val peaks = WavCodec.extractPeaks(masterFile, WavCodec.DEFAULT_WAVEFORM_BARS)
            val now = System.currentTimeMillis()
            onProgress?.invoke(1.0f)

            Recording(
                id = recordingId,
                title = info.title,
                source = RecordingSource.IMPORTED,
                originalFilePath = masterFile.absolutePath,
                originalFileName = info.displayName,
                format = AudioFormat.WAV,
                sampleRateHz = meta.sampleRateHz,
                channels = meta.channels,
                durationMs = meta.durationMs,
                fileSizeBytes = masterFile.length(),
                peaks = peaks,
                createdAtMs = now,
                updatedAtMs = now
            )
        }
    }

    private fun decodeWithMediaCodec(
        uri: Uri,
        outputWav: File,
        targetSampleRate: Int,
        targetChannels: Int,
        onProgress: ((Float) -> Unit)?
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val tmp = File(outputWav.parentFile, ".${outputWav.name}.${System.nanoTime()}.tmp")
        StorageValidators.ensureParentExists(outputWav)

        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            require(audioTrackIndex >= 0 && inputFormat != null) { "No audio track found in file" }

            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }

            var srcRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                targetSampleRate
            }
            var srcChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var totalBytesWritten = 0L

            // Resampling state (fractional phase per output frame)
            var resamplePhase = 0.0
            var prevFrame = FloatArray(targetChannels)
            val frameVals = FloatArray(targetChannels)
            var hasPrev = false

            BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { bos ->
                // Placeholder header, patched at end
                WavCodec.writeWavHeader(bos, 0L, targetSampleRate, targetChannels, 16)
                val pcmOut = ByteArray(16 * 1024)
                var pcmOutPos = 0

                fun flushPcm() {
                    if (pcmOutPos > 0) {
                        bos.write(pcmOut, 0, pcmOutPos)
                        totalBytesWritten += pcmOutPos
                        pcmOutPos = 0
                    }
                }

                fun emitSample(sample: Float) {
                    val v = (sample.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
                    if (pcmOutPos + 2 > pcmOut.size) flushPcm()
                    pcmOut[pcmOutPos++] = (v and 0xFF).toByte()
                    pcmOut[pcmOutPos++] = ((v ushr 8) and 0xFF).toByte()
                }

                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                                extractor.advance()
                                if (durationUs > 0L && onProgress != null) {
                                    onProgress((ptsUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 0.9f))
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                srcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                srcChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                val shortBuf = outBuf.asShortBuffer()
                                val totalShorts = shortBuf.remaining()
                                val frames = totalShorts / max(1, srcChannels)
                                val ratio = srcRate.toDouble() / targetSampleRate.toDouble()

                                for (f in 0 until frames) {
                                    if (targetChannels == 1) {
                                        var sum = 0f
                                        for (c in 0 until srcChannels) {
                                            sum += shortBuf.get() / 32768f
                                        }
                                        frameVals[0] = sum / max(1, srcChannels)
                                    } else {
                                        val left = shortBuf.get() / 32768f
                                        val right = if (srcChannels >= 2) {
                                            val r = shortBuf.get() / 32768f
                                            for (c in 2 until srcChannels) shortBuf.get()
                                            r
                                        } else {
                                            left
                                        }
                                        frameVals[0] = left
                                        frameVals[1] = right
                                    }

                                    if (srcRate == targetSampleRate) {
                                        for (c in 0 until targetChannels) emitSample(frameVals[c])
                                    } else {
                                        if (!hasPrev) {
                                            frameVals.copyInto(prevFrame)
                                            hasPrev = true
                                        }
                                        while (resamplePhase <= 1.0) {
                                            val t = resamplePhase.toFloat()
                                            for (c in 0 until targetChannels) {
                                                val s = prevFrame[c] + (frameVals[c] - prevFrame[c]) * t
                                                emitSample(s)
                                            }
                                            resamplePhase += ratio
                                        }
                                        resamplePhase -= 1.0
                                        frameVals.copyInto(prevFrame)
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
                flushPcm()
            }

            require(totalBytesWritten > 0L) { "Decoded audio was empty" }
            WavCodec.patchWavHeader(tmp, targetSampleRate, targetChannels, 16)
            WavCodec.atomicReplace(tmp, outputWav)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun importWavFallback(uri: Uri, outputWav: File, targetSampleRate: Int) {
        val rawTemp = File(fileStorage.exportCacheDir, "raw_import_${System.nanoTime()}.wav")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(rawTemp).use { output -> input.copyTo(output) }
            } ?: error("Could not open input stream for selected audio file")

            val (samples, srcRate) = WavCodec.readAsMonoFloat(rawTemp)
            val resampled = if (srcRate != targetSampleRate) {
                WavCodec.resampleLinear(samples, srcRate, targetSampleRate)
            } else {
                samples
            }
            WavCodec.writePcm16MonoAtomic(outputWav, resampled, targetSampleRate)
        } finally {
            rawTemp.delete()
        }
    }
}
