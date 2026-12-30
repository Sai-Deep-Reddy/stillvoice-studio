package com.stillvoice.app.storage

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.stillvoice.app.model.EnhancePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * WAV header metadata parsed safely without loading audio samples into RAM.
 */
data class WavMetadata(
    val sampleRateHz: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val dataOffsetBytes: Long,
    val dataSizeBytes: Long
) {
    val bytesPerFrame: Int
        get() = channels * (bitsPerSample / 8).coerceAtLeast(1)

    val totalFrames: Long
        get() = if (bytesPerFrame > 0) dataSizeBytes / bytesPerFrame else 0L

    val durationMs: Long
        get() = if (sampleRateHz > 0) (totalFrames * 1000L) / sampleRateHz else 0L
}

/**
 * Pure PCM16 WAV read/write/peak/trim operations decoupled from Android Context
 * so unit tests run directly on the JVM.
 */
object WavCodec {

    const val WAV_HEADER_SIZE = 44
    const val DEFAULT_WAVEFORM_BARS = 200

    fun parseHeader(file: File): WavMetadata {
        RandomAccessFile(file, "r").use { raf ->
            require(raf.length() >= 44L) { "File too small to be a valid WAV: ${file.name}" }
            val header = ByteArray(12)
            raf.readFully(header)
            val riff = String(header, 0, 4, Charsets.US_ASCII)
            val wave = String(header, 8, 4, Charsets.US_ASCII)
            require(riff == "RIFF" && wave == "WAVE") { "Invalid WAV container in ${file.name}" }

            var audioFormat = 1
            var channels = 1
            var sampleRate = 48_000
            var bitsPerSample = 16
            var dataOffset = -1L
            var dataSize = 0L

            val chunkHeader = ByteArray(8)
            while (raf.filePointer + 8 <= raf.length()) {
                raf.readFully(chunkHeader)
                val id = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(chunkHeader, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                val payloadStart = raf.filePointer

                when (id) {
                    "fmt " -> {
                        require(size >= 16L) { "Truncated fmt chunk in ${file.name}" }
                        val fmtBytes = ByteArray(16)
                        raf.readFully(fmtBytes)
                        val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                        audioFormat = bb.short.toInt() and 0xFFFF
                        channels = bb.short.toInt() and 0xFFFF
                        sampleRate = bb.int
                        bb.int // byteRate
                        bb.short // blockAlign
                        bitsPerSample = bb.short.toInt() and 0xFFFF
                    }
                    "data" -> {
                        dataOffset = payloadStart
                        dataSize = min(size, (raf.length() - payloadStart).coerceAtLeast(0L))
                        break
                    }
                }
                val nextPos = payloadStart + size + (size and 1L)
                if (nextPos > raf.length()) break
                raf.seek(nextPos)
            }

            require(dataOffset >= 0L) { "WAV missing data chunk: ${file.name}" }
            require(audioFormat == 1 || audioFormat == 3) { "Unsupported WAV audio format code: $audioFormat" }
            require(bitsPerSample == 16 || bitsPerSample == 32) { "Unsupported WAV bit depth: $bitsPerSample" }

            return WavMetadata(
                sampleRateHz = sampleRate,
                channels = channels.coerceAtLeast(1),
                bitsPerSample = bitsPerSample,
                dataOffsetBytes = dataOffset,
                dataSizeBytes = dataSize
            )
        }
    }

    /** Writes a 44-byte PCM16 WAV header at the start of [stream]. */
    fun writeWavHeader(
        out: java.io.OutputStream,
        dataSizeBytes: Long,
        sampleRateHz: Int,
        channels: Int,
        bitsPerSample: Int = 16
    ) {
        val byteRate = sampleRateHz.toLong() * channels * (bitsPerSample / 8)
        val blockAlign = (channels * (bitsPerSample / 8)).toShort()
        val totalSize = (dataSizeBytes + 36L).coerceAtMost(0xFFFFFFFFL).toInt()
        val clampedDataSize = dataSizeBytes.coerceAtMost(0xFFFFFFFFL).toInt()

        val bb = ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(totalSize)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16) // PCM fmt chunk size
        bb.putShort(1) // PCM format = 1
        bb.putShort(channels.toShort())
        bb.putInt(sampleRateHz)
        bb.putInt(byteRate.toInt())
        bb.putShort(blockAlign)
        bb.putShort(bitsPerSample.toShort())
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(clampedDataSize)
        out.write(bb.array())
    }

    /** Updates RIFF and data chunk sizes after streaming PCM16 bytes. */
    fun patchWavHeader(file: File, sampleRateHz: Int, channels: Int, bitsPerSample: Int = 16) {
        val totalLength = file.length()
        if (totalLength < WAV_HEADER_SIZE) return
        val dataSize = (totalLength - WAV_HEADER_SIZE).coerceAtLeast(0L)
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            val baos = java.io.ByteArrayOutputStream(WAV_HEADER_SIZE)
            writeWavHeader(baos, dataSize, sampleRateHz, channels, bitsPerSample)
            raf.write(baos.toByteArray())
        }
    }

    /** Writes float samples [-1f, 1f] atomically as PCM16 WAV (temp file then rename). */
    fun writePcm16MonoAtomic(targetFile: File, samples: FloatArray, sampleRateHz: Int) {
        StorageValidators.ensureParentExists(targetFile)
        val tmp = File(targetFile.parentFile, ".${targetFile.name}.${System.nanoTime()}.tmp")
        try {
            val dataBytes = samples.size.toLong() * 2L
            BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { bos ->
                writeWavHeader(bos, dataBytes, sampleRateHz, channels = 1, bitsPerSample = 16)
                val pcmBytes = ByteArray(8192)
                var offset = 0
                while (offset < samples.size) {
                    val count = min(samples.size - offset, pcmBytes.size / 2)
                    var b = 0
                    for (i in 0 until count) {
                        val s = samples[offset + i].coerceIn(-1f, 1f)
                        val v = (s * 32767f).roundToInt().coerceIn(-32768, 32767)
                        pcmBytes[b++] = (v and 0xFF).toByte()
                        pcmBytes[b++] = ((v ushr 8) and 0xFF).toByte()
                    }
                    bos.write(pcmBytes, 0, count * 2)
                    offset += count
                }
                bos.flush()
            }
            atomicReplace(tmp, targetFile)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /** Writes interleaved PCM16 shorts atomically to [targetFile]. */
    fun writePcm16InterleavedAtomic(
        targetFile: File,
        samples: ShortArray,
        sampleRateHz: Int,
        channels: Int
    ) {
        StorageValidators.ensureParentExists(targetFile)
        val tmp = File(targetFile.parentFile, ".${targetFile.name}.${System.nanoTime()}.tmp")
        try {
            val dataBytes = samples.size.toLong() * 2L
            BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { bos ->
                writeWavHeader(bos, dataBytes, sampleRateHz, channels = channels, bitsPerSample = 16)
                val pcmBytes = ByteArray(8192)
                var offset = 0
                while (offset < samples.size) {
                    val count = min(samples.size - offset, pcmBytes.size / 2)
                    var b = 0
                    for (i in 0 until count) {
                        val v = samples[offset + i].toInt()
                        pcmBytes[b++] = (v and 0xFF).toByte()
                        pcmBytes[b++] = ((v ushr 8) and 0xFF).toByte()
                    }
                    bos.write(pcmBytes, 0, count * 2)
                    offset += count
                }
                bos.flush()
            }
            atomicReplace(tmp, targetFile)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /** Reads a WAV file into mono float samples in [-1f, 1f]. Stereo is averaged to mono. */
    fun readAsMonoFloat(file: File): Pair<FloatArray, Int> {
        val meta = parseHeader(file)
        val totalFrames = meta.totalFrames.toInt()
        val out = FloatArray(totalFrames)
        BufferedInputStream(FileInputStream(file), 64 * 1024).use { bis ->
            var skipped = 0L
            while (skipped < meta.dataOffsetBytes) {
                val s = bis.skip(meta.dataOffsetBytes - skipped)
                if (s <= 0) break
                skipped += s
            }
            val dis = DataInputStream(bis)
            val frameBuf = ByteArray(4096 * meta.bytesPerFrame)
            var frameIndex = 0
            while (frameIndex < totalFrames) {
                val wantFrames = min(4096, totalFrames - frameIndex)
                val wantBytes = wantFrames * meta.bytesPerFrame
                val read = readFullyUpTo(dis, frameBuf, wantBytes)
                if (read <= 0) break
                val gotFrames = read / meta.bytesPerFrame
                val bb = ByteBuffer.wrap(frameBuf, 0, gotFrames * meta.bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
                for (f in 0 until gotFrames) {
                    var sum = 0f
                    for (c in 0 until meta.channels) {
                        sum += if (meta.bitsPerSample == 16) {
                            bb.short / 32768f
                        } else {
                            bb.float.coerceIn(-1f, 1f)
                        }
                    }
                    out[frameIndex++] = sum / meta.channels
                }
            }
        }
        return out to meta.sampleRateHz
    }

    /**
     * Streams a WAV file chunk-by-chunk to downsample peak envelope into [barCount] bars in [0f, 1f].
     * Constant memory — safe for multi-hour recordings.
     */
    fun extractPeaks(file: File, barCount: Int = DEFAULT_WAVEFORM_BARS): FloatArray {
        if (!file.exists() || file.length() < WAV_HEADER_SIZE || barCount <= 0) {
            return FloatArray(0)
        }
        val meta = runCatching { parseHeader(file) }.getOrNull() ?: return FloatArray(0)
        if (meta.totalFrames <= 0L) return FloatArray(barCount)

        val peaks = FloatArray(barCount)
        val framesPerBar = max(1.0, meta.totalFrames.toDouble() / barCount.toDouble())
        val chunkFrames = 4096
        val buf = ByteArray(chunkFrames * meta.bytesPerFrame)

        BufferedInputStream(FileInputStream(file), 64 * 1024).use { bis ->
            var skipped = 0L
            while (skipped < meta.dataOffsetBytes) {
                val s = bis.skip(meta.dataOffsetBytes - skipped)
                if (s <= 0) break
                skipped += s
            }
            var framePos = 0L
            while (framePos < meta.totalFrames) {
                val toRead = min(chunkFrames.toLong(), meta.totalFrames - framePos).toInt() * meta.bytesPerFrame
                val read = readFullyUpTo(bis, buf, toRead)
                if (read <= 0) break
                val gotFrames = read / meta.bytesPerFrame
                val bb = ByteBuffer.wrap(buf, 0, gotFrames * meta.bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
                for (f in 0 until gotFrames) {
                    var frameMax = 0f
                    for (c in 0 until meta.channels) {
                        val v = if (meta.bitsPerSample == 16) {
                            abs(bb.short.toInt()) / 32768f
                        } else {
                            abs(bb.float).coerceIn(0f, 1f)
                        }
                        if (v > frameMax) frameMax = v
                    }
                    val idx = ((framePos + f) / framesPerBar).toInt().coerceIn(0, barCount - 1)
                    if (frameMax > peaks[idx]) peaks[idx] = frameMax
                }
                framePos += gotFrames
            }
        }
        return peaks
    }

    /**
     * Non-destructive streaming trim: copies `[startMs, endMs]` from [sourceWav] into [targetWav].
     * Optional raised-cosine [fadeInMs] and [fadeOutMs] prevent clicks at cut edges.
     * Never modifies [sourceWav].
     */
    fun trimWavAtomic(
        sourceWav: File,
        targetWav: File,
        startMs: Long,
        endMs: Long,
        fadeInMs: Long = 0L,
        fadeOutMs: Long = 0L
    ): WavMetadata {
        val meta = parseHeader(sourceWav)
        val range = StorageValidators.computeTrimSampleRange(
            totalSamples = meta.totalFrames,
            sampleRateHz = meta.sampleRateHz,
            startMs = startMs,
            endMs = endMs
        ) ?: error("Invalid trim range for ${sourceWav.name}")

        val frameCount = range.last - range.first + 1L
        val dataBytes = frameCount * meta.bytesPerFrame
        val startByteOffset = meta.dataOffsetBytes + range.first * meta.bytesPerFrame
        val maxFadeFrames = (frameCount / 2L).toInt().coerceAtLeast(0)
        val fadeInFrames = ((fadeInMs.coerceAtLeast(0L) * meta.sampleRateHz) / 1000L).toInt().coerceAtMost(maxFadeFrames)
        val fadeOutFrames = ((fadeOutMs.coerceAtLeast(0L) * meta.sampleRateHz) / 1000L).toInt().coerceAtMost(maxFadeFrames)

        StorageValidators.ensureParentExists(targetWav)
        val tmp = File(targetWav.parentFile, ".${targetWav.name}.${System.nanoTime()}.tmp")
        try {
            RandomAccessFile(sourceWav, "r").use { raf ->
                raf.seek(startByteOffset)
                BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { bos ->
                    writeWavHeader(bos, dataBytes, meta.sampleRateHz, meta.channels, meta.bitsPerSample)
                    val buffer = ByteArray(4096 * meta.bytesPerFrame)
                    var remaining = dataBytes
                    var frameCursor = 0L
                    val applyFades = meta.bitsPerSample == 16 && (fadeInFrames > 0 || fadeOutFrames > 0)

                    while (remaining > 0L) {
                        val want = min(buffer.size.toLong(), remaining).toInt()
                        val read = raf.read(buffer, 0, want)
                        if (read <= 0) break

                        if (applyFades) {
                            val framesRead = read / meta.bytesPerFrame
                            val bb = ByteBuffer.wrap(buffer, 0, framesRead * meta.bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
                            for (f in 0 until framesRead) {
                                val globalIdx = frameCursor + f
                                var gain = 1.0f
                                if (fadeInFrames > 0 && globalIdx < fadeInFrames) {
                                    val t = globalIdx.toDouble() / fadeInFrames.toDouble()
                                    gain *= (0.5 * (1.0 - cos(PI * t))).toFloat()
                                }
                                val remFrames = frameCount - 1L - globalIdx
                                if (fadeOutFrames > 0 && remFrames < fadeOutFrames) {
                                    val t = remFrames.toDouble() / fadeOutFrames.toDouble()
                                    gain *= (0.5 * (1.0 - cos(PI * t))).toFloat()
                                }
                                if (gain < 0.9999f) {
                                    val basePos = f * meta.bytesPerFrame
                                    for (c in 0 until meta.channels) {
                                        val off = basePos + c * 2
                                        val s = bb.getShort(off).toInt()
                                        val scaled = (s * gain).roundToInt().coerceIn(-32768, 32767).toShort()
                                        bb.putShort(off, scaled)
                                    }
                                }
                            }
                            frameCursor += framesRead
                        }

                        bos.write(buffer, 0, read)
                        remaining -= read
                    }
                    bos.flush()
                }
            }
            atomicReplace(tmp, targetWav)
            return parseHeader(targetWav)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /**
     * Streaming multi-segment cut/trim exporter. Copies only [keptRangesMs] in order,
     * applying a smooth raised-cosine fade (`joinFadeMs`) at every internal cut join
     * (plus optional `outerFadeInMs` / `outerFadeOutMs`) so deleted clips never click or pop.
     * Never modifies [sourceWav].
     */
    fun exportKeptRangesWavAtomic(
        sourceWav: File,
        targetWav: File,
        keptRangesMs: List<com.stillvoice.app.audio.CutRangeMs>,
        joinFadeMs: Long = 22L,
        outerFadeInMs: Long = 0L,
        outerFadeOutMs: Long = 0L
    ): WavMetadata {
        val meta = parseHeader(sourceWav)
        val frameRanges = keptRangesMs.mapNotNull { seg ->
            StorageValidators.computeTrimSampleRange(
                totalSamples = meta.totalFrames,
                sampleRateHz = meta.sampleRateHz,
                startMs = seg.startMs,
                endMs = seg.endMs
            )
        }
        require(frameRanges.isNotEmpty()) { "Cannot save an empty edit (all audio was cut)." }

        val totalKeptFrames = frameRanges.sumOf { it.last - it.first + 1L }
        val totalDataBytes = totalKeptFrames * meta.bytesPerFrame
        val joinFadeFrames = ((joinFadeMs.coerceAtLeast(0L) * meta.sampleRateHz) / 1000L).toInt()
        val outerInFrames = ((outerFadeInMs.coerceAtLeast(0L) * meta.sampleRateHz) / 1000L).toInt()
        val outerOutFrames = ((outerFadeOutMs.coerceAtLeast(0L) * meta.sampleRateHz) / 1000L).toInt()

        StorageValidators.ensureParentExists(targetWav)
        val tmp = File(targetWav.parentFile, ".${targetWav.name}.${System.nanoTime()}.tmp")
        try {
            RandomAccessFile(sourceWav, "r").use { raf ->
                BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { bos ->
                    writeWavHeader(bos, totalDataBytes, meta.sampleRateHz, meta.channels, meta.bitsPerSample)
                    val buffer = ByteArray(4096 * meta.bytesPerFrame)

                    for (segIdx in frameRanges.indices) {
                        val range = frameRanges[segIdx]
                        val segFrames = range.last - range.first + 1L
                        val maxSegFade = (segFrames / 2L).toInt().coerceAtLeast(0)
                        val fIn = (if (segIdx == 0) outerInFrames else joinFadeFrames).coerceAtMost(maxSegFade)
                        val fOut = (if (segIdx == frameRanges.lastIndex) outerOutFrames else joinFadeFrames).coerceAtMost(maxSegFade)
                        val applyFades = meta.bitsPerSample == 16 && (fIn > 0 || fOut > 0)

                        raf.seek(meta.dataOffsetBytes + range.first * meta.bytesPerFrame)
                        var remaining = segFrames * meta.bytesPerFrame
                        var cursor = 0L

                        while (remaining > 0L) {
                            val want = min(buffer.size.toLong(), remaining).toInt()
                            val read = raf.read(buffer, 0, want)
                            if (read <= 0) break

                            if (applyFades) {
                                val framesRead = read / meta.bytesPerFrame
                                val bb = ByteBuffer.wrap(buffer, 0, framesRead * meta.bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
                                for (f in 0 until framesRead) {
                                    val idx = cursor + f
                                    var g = 1.0f
                                    if (fIn > 0 && idx < fIn) {
                                        g *= (0.5 * (1.0 - cos(PI * idx / fIn))).toFloat()
                                    }
                                    val rem = segFrames - 1L - idx
                                    if (fOut > 0 && rem < fOut) {
                                        g *= (0.5 * (1.0 - cos(PI * rem / fOut))).toFloat()
                                    }
                                    if (g < 0.9999f) {
                                        val basePos = f * meta.bytesPerFrame
                                        for (c in 0 until meta.channels) {
                                            val off = basePos + c * 2
                                            val s = bb.getShort(off).toInt()
                                            bb.putShort(off, (s * g).roundToInt().coerceIn(-32768, 32767).toShort())
                                        }
                                    }
                                }
                                cursor += framesRead
                            }

                            bos.write(buffer, 0, read)
                            remaining -= read
                        }
                    }
                    bos.flush()
                }
            }
            atomicReplace(tmp, targetWav)
            return parseHeader(targetWav)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /**
     * Streaming dead-air silence remover. Cuts spans quieter than [thresholdDb] lasting
     * at least [minSilenceMs], retaining [padKeepMs] padding on both sides with a smooth
     * cosine crossfade at cut boundaries so edits never clip speech or click.
     * Never modifies [sourceWav].
     */
    fun removeSilenceWavAtomic(
        sourceWav: File,
        targetWav: File,
        thresholdDb: Float = -46f,
        minSilenceMs: Long = 700L,
        padKeepMs: Long = 160L
    ): WavMetadata {
        val meta = parseHeader(sourceWav)
        val totalFrames = meta.totalFrames
        if (totalFrames <= 0L) {
            return trimWavAtomic(sourceWav, targetWav, 0L, 100L)
        }

        val thresholdLinear = 10.0.pow((thresholdDb.coerceIn(-70f, -15f) / 20.0)).toFloat()
        val windowMs = 20L
        val framesPerWin = max(1, ((meta.sampleRateHz * windowMs) / 1000L).toInt())
        val totalWins = ((totalFrames + framesPerWin - 1L) / framesPerWin).toInt()
        val isLoud = BooleanArray(totalWins)

        // Pass 1: RMS energy scan per 20 ms window (streaming, tiny memory footprint)
        val winBytes = framesPerWin * meta.bytesPerFrame
        val buf = ByteArray(winBytes)
        BufferedInputStream(FileInputStream(sourceWav), 64 * 1024).use { bis ->
            var skipped = 0L
            while (skipped < meta.dataOffsetBytes) {
                val s = bis.skip(meta.dataOffsetBytes - skipped)
                if (s <= 0) break
                skipped += s
            }
            for (w in 0 until totalWins) {
                val read = readFullyUpTo(bis, buf, winBytes)
                if (read <= 0) break
                val framesRead = read / meta.bytesPerFrame
                val bb = ByteBuffer.wrap(buf, 0, framesRead * meta.bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
                var sumSq = 0.0
                var count = 0
                for (f in 0 until framesRead) {
                    for (c in 0 until meta.channels) {
                        val s = if (meta.bitsPerSample == 16) bb.short / 32768f else bb.float
                        sumSq += s * s
                        count++
                    }
                }
                val rms = if (count > 0) sqrt(sumSq / count).toFloat() else 0f
                isLoud[w] = rms >= thresholdLinear
            }
        }

        // Convert to keep mask: remove only contiguous silent runs >= minSilenceMs, preserving padKeepMs edges
        val keepWin = BooleanArray(totalWins) { true }
        val minSilWins = max(1, (minSilenceMs / windowMs).toInt())
        val padWins = max(0, (padKeepMs / windowMs).toInt())

        var idx = 0
        while (idx < totalWins) {
            if (!isLoud[idx]) {
                val start = idx
                while (idx < totalWins && !isLoud[idx]) idx++
                val len = idx - start
                if (len >= minSilWins) {
                    val cutStart = (start + padWins).coerceAtMost(idx)
                    val cutEnd = (idx - padWins).coerceAtLeast(cutStart)
                    for (k in cutStart until cutEnd) keepWin[k] = false
                }
            } else {
                idx++
            }
        }

        // Safety: if entire file is silent, keep original copy unchanged
        if (keepWin.none { it }) {
            keepWin.fill(true)
        }

        // Pass 2: stream kept windows with 12 ms cosine fade at cut boundaries
        val fadeFrames = ((meta.sampleRateHz * 12L) / 1000L).toInt().coerceAtMost(framesPerWin / 2)
        var keptFramesTotal = 0L
        for (w in 0 until totalWins) {
            if (keepWin[w]) {
                val wStart = w.toLong() * framesPerWin
                val wEnd = min(totalFrames, wStart + framesPerWin)
                keptFramesTotal += (wEnd - wStart)
            }
        }
        val outDataBytes = keptFramesTotal * meta.bytesPerFrame

        StorageValidators.ensureParentExists(targetWav)
        val tmp = File(targetWav.parentFile, ".${targetWav.name}.${System.nanoTime()}.tmp")
        try {
            BufferedInputStream(FileInputStream(sourceWav), 64 * 1024).use { bis ->
                var skipped = 0L
                while (skipped < meta.dataOffsetBytes) {
                    val s = bis.skip(meta.dataOffsetBytes - skipped)
                    if (s <= 0) break
                    skipped += s
                }
                BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { bos ->
                    writeWavHeader(bos, outDataBytes, meta.sampleRateHz, meta.channels, meta.bitsPerSample)
                    for (w in 0 until totalWins) {
                        val read = readFullyUpTo(bis, buf, winBytes)
                        if (read <= 0) break
                        if (!keepWin[w]) continue

                        val framesRead = read / meta.bytesPerFrame
                        if (meta.bitsPerSample == 16 && fadeFrames > 0) {
                            val fadeInEdge = w > 0 && !keepWin[w - 1]
                            val fadeOutEdge = w < totalWins - 1 && !keepWin[w + 1]
                            if (fadeInEdge || fadeOutEdge) {
                                val bb = ByteBuffer.wrap(buf, 0, framesRead * meta.bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
                                for (f in 0 until framesRead) {
                                    var g = 1.0f
                                    if (fadeInEdge && f < fadeFrames) {
                                        g *= (0.5 * (1.0 - cos(PI * f / fadeFrames))).toFloat()
                                    }
                                    val rem = framesRead - 1 - f
                                    if (fadeOutEdge && rem < fadeFrames) {
                                        g *= (0.5 * (1.0 - cos(PI * rem / fadeFrames))).toFloat()
                                    }
                                    if (g < 0.9999f) {
                                        val basePos = f * meta.bytesPerFrame
                                        for (c in 0 until meta.channels) {
                                            val off = basePos + c * 2
                                            val s = bb.getShort(off).toInt()
                                            bb.putShort(off, (s * g).roundToInt().coerceIn(-32768, 32767).toShort())
                                        }
                                    }
                                }
                            }
                        }
                        bos.write(buf, 0, framesRead * meta.bytesPerFrame)
                    }
                    bos.flush()
                }
            }
            atomicReplace(tmp, targetWav)
            return parseHeader(targetWav)
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /**
     * Linearly resamples a mono float buffer from [srcRate] to [dstRate].
     */
    fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) return input
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = max(1, (input.size / ratio).roundToInt())
        val out = FloatArray(outLen)
        val lastIdx = input.size - 1
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, lastIdx)
            val idx1 = (idx0 + 1).coerceIn(0, lastIdx)
            val frac = (srcPos - idx0).toFloat()
            out[i] = input[idx0] + (input[idx1] - input[idx0]) * frac
        }
        return out
    }

    fun atomicReplace(tempFile: File, targetFile: File) {
        if (targetFile.exists() && !targetFile.delete()) {
            // Fallback on filesystems where rename overwrites directly
        }
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
    }

    private fun readFullyUpTo(input: java.io.InputStream, buffer: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val n = input.read(buffer, total, length - total)
            if (n <= 0) break
            total += n
        }
        return total
    }
}

/**
 * Manages sandbox storage directories (`masters/`, `processed/`, `cache/exports/`),
 * atomic writes, non-destructive trims, peak extraction, and MediaCodec+MediaMuxer M4A encoding.
 */
class AudioFileStorage(private val context: Context) {

    val mastersDir: File
        get() = File(context.filesDir, "masters").apply { if (!exists()) mkdirs() }

    val processedDir: File
        get() = File(context.filesDir, "processed").apply { if (!exists()) mkdirs() }

    val exportCacheDir: File
        get() = File(context.cacheDir, "exports").apply { if (!exists()) mkdirs() }

    fun createMasterFile(recordingId: String): File =
        File(mastersDir, "${StorageValidators.sanitizeFileName(recordingId)}_master.wav")

    fun createVariantFile(recordingId: String, preset: EnhancePreset, variantId: String): File =
        File(
            processedDir,
            "${StorageValidators.sanitizeFileName(recordingId)}_${preset.id}_${variantId.take(8)}.wav"
        )

    fun createTempExportFile(fileName: String): File =
        File(exportCacheDir, StorageValidators.sanitizeFileName(fileName, "export"))

    fun deleteFileSafely(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val f = File(path)
            if (f.exists()) f.delete()
        }
    }

    /**
     * Removes orphaned `.tmp` / `.part` artifacts in `masters/` and `processed/`
     * and expired shared export files in `cache/exports/` so disk usage stays bounded.
     */
    fun cleanStaleTempFiles(maxExportCacheAgeMs: Long = 6L * 3600_000L) {
        val now = System.currentTimeMillis()
        val stalePartCutoff = now - 3600_000L
        runCatching {
            listOf(mastersDir, processedDir).forEach { dir ->
                dir.listFiles()?.forEach { f ->
                    val name = f.name
                    if ((name.endsWith(".tmp") || name.endsWith(".part")) && f.lastModified() < stalePartCutoff) {
                        f.delete()
                    }
                }
            }
            exportCacheDir.listFiles()?.forEach { f ->
                if (f.lastModified() < now - maxExportCacheAgeMs) {
                    f.delete()
                }
            }
        }
    }

    suspend fun extractPeaks(file: File, barCount: Int = WavCodec.DEFAULT_WAVEFORM_BARS): FloatArray =
        withContext(Dispatchers.IO) {
            WavCodec.extractPeaks(file, barCount)
        }

    suspend fun trimToNewMaster(
        sourceWav: File,
        newRecordingId: String,
        startMs: Long,
        endMs: Long,
        fadeInMs: Long = 0L,
        fadeOutMs: Long = 0L
    ): Pair<File, WavMetadata> = withContext(Dispatchers.IO) {
        val target = createMasterFile(newRecordingId)
        val meta = WavCodec.trimWavAtomic(sourceWav, target, startMs, endMs, fadeInMs, fadeOutMs)
        target to meta
    }

    suspend fun exportKeptRangesToNewMaster(
        sourceWav: File,
        newRecordingId: String,
        keptRangesMs: List<com.stillvoice.app.audio.CutRangeMs>,
        joinFadeMs: Long = 22L,
        outerFadeInMs: Long = 0L,
        outerFadeOutMs: Long = 0L
    ): Pair<File, WavMetadata> = withContext(Dispatchers.IO) {
        val target = createMasterFile(newRecordingId)
        val meta = WavCodec.exportKeptRangesWavAtomic(
            sourceWav = sourceWav,
            targetWav = target,
            keptRangesMs = keptRangesMs,
            joinFadeMs = joinFadeMs,
            outerFadeInMs = outerFadeInMs,
            outerFadeOutMs = outerFadeOutMs
        )
        target to meta
    }

    suspend fun removeSilenceToNewMaster(
        sourceWav: File,
        newRecordingId: String,
        thresholdDb: Float = -46f,
        minSilenceMs: Long = 700L,
        padKeepMs: Long = 160L
    ): Pair<File, WavMetadata> = withContext(Dispatchers.IO) {
        val target = createMasterFile(newRecordingId)
        val meta = WavCodec.removeSilenceWavAtomic(sourceWav, target, thresholdDb, minSilenceMs, padKeepMs)
        target to meta
    }

    /**
     * Encodes a PCM16 WAV file into AAC/M4A using Android's native MediaCodec + MediaMuxer.
     */
    suspend fun encodeWavToM4a(
        wavFile: File,
        outputM4aFile: File,
        bitrateKbps: Int = 192
    ): File = withContext(Dispatchers.IO) {
        val meta = WavCodec.parseHeader(wavFile)
        StorageValidators.ensureParentExists(outputM4aFile)
        val tmp = File(outputM4aFile.parentFile, ".${outputM4aFile.name}.${System.nanoTime()}.tmp")

        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                meta.sampleRateHz,
                meta.channels
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateKbps.coerceIn(64, 320) * 1000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }

            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var totalFramesSent = 0L
            val chunkBytes = ByteArray(16 * 1024)

            BufferedInputStream(FileInputStream(wavFile), 64 * 1024).use { bis ->
                var skipped = 0L
                while (skipped < meta.dataOffsetBytes) {
                    val s = bis.skip(meta.dataOffsetBytes - skipped)
                    if (s <= 0) break
                    skipped += s
                }
                var remainingBytes = meta.dataSizeBytes

                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            val maxRead = min(min(inBuf.capacity(), chunkBytes.size).toLong(), remainingBytes).toInt()
                            val bytesRead = if (maxRead > 0) bis.read(chunkBytes, 0, maxRead) else -1
                            if (bytesRead <= 0) {
                                val ptsUs = (totalFramesSent * 1_000_000L) / meta.sampleRateHz
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    ptsUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                inBuf.put(chunkBytes, 0, bytesRead)
                                val ptsUs = (totalFramesSent * 1_000_000L) / meta.sampleRateHz
                                codec.queueInputBuffer(inIdx, 0, bytesRead, ptsUs, 0)
                                totalFramesSent += bytesRead / meta.bytesPerFrame
                                remainingBytes -= bytesRead
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            check(!muxerStarted) { "Output format changed twice" }
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)!!
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                bufferInfo.size = 0
                            }
                            if (bufferInfo.size > 0 && muxerStarted) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            }

            WavCodec.atomicReplace(tmp, outputM4aFile)
            outputM4aFile
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }
}
