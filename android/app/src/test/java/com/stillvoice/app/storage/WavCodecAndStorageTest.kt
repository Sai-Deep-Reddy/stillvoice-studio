package com.stillvoice.app.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class WavCodecAndStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun wavRoundTripMono48kHzPreservesHeaderAndSamples() {
        val sampleRate = 48_000
        val count = 4800 // 100 ms
        val input = FloatArray(count) { i ->
            (0.5 * sin(2.0 * PI * 440.0 * i / sampleRate)).toFloat()
        }
        val file = tempFolder.newFile("roundtrip.wav")
        WavCodec.writePcm16MonoAtomic(file, input, sampleRate)

        val meta = WavCodec.parseHeader(file)
        assertEquals(sampleRate, meta.sampleRateHz)
        assertEquals(1, meta.channels)
        assertEquals(16, meta.bitsPerSample)
        assertEquals(count.toLong(), meta.totalFrames)
        assertEquals(100L, meta.durationMs)

        val (decoded, decodedRate) = WavCodec.readAsMonoFloat(file)
        assertEquals(sampleRate, decodedRate)
        assertEquals(count, decoded.size)
        for (i in 0 until count) {
            assertEquals("sample $i", input[i], decoded[i], 0.001f)
        }
    }

    @Test
    fun peakExtractionMatchesSilentAndLoudHalves() {
        val sampleRate = 48_000
        val count = 9600 // 200 ms
        val samples = FloatArray(count) { i ->
            if (i < count / 2) 0f
            else (0.8 * sin(2.0 * PI * 1000.0 * i / sampleRate)).toFloat()
        }
        val file = tempFolder.newFile("peaks.wav")
        WavCodec.writePcm16MonoAtomic(file, samples, sampleRate)

        val peaks = WavCodec.extractPeaks(file, 40)
        assertEquals(40, peaks.size)
        for (i in 0 until 18) {
            assertTrue("expected silent bar $i, got ${peaks[i]}", peaks[i] < 0.02f)
        }
        for (i in 22 until 39) {
            assertTrue("expected loud bar $i, got ${peaks[i]}", peaks[i] > 0.7f)
        }
    }

    @Test
    fun nonDestructiveTrimProducesExactDurationAndLeavesSourceIntact() {
        val sampleRate = 48_000
        val count = 48_000 // 1 second
        val samples = FloatArray(count) { i ->
            if (i in 12_000 until 36_000) 0.6f else 0.0f
        }
        val src = tempFolder.newFile("source.wav")
        val dst = tempFolder.newFile("trimmed.wav")
        WavCodec.writePcm16MonoAtomic(src, samples, sampleRate)
        val originalLen = src.length()

        val meta = WavCodec.trimWavAtomic(src, dst, startMs = 250L, endMs = 750L)
        assertEquals(originalLen, src.length())
        assertEquals(500L, meta.durationMs)
        assertEquals(24_000L, meta.totalFrames)

        val (trimmedSamples, _) = WavCodec.readAsMonoFloat(dst)
        assertTrue(trimmedSamples.all { abs(it - 0.6f) < 0.002f })
    }

    @Test
    fun trimRangeClampsInvalidBoundsSafely() {
        assertNull(StorageValidators.computeTrimSampleRange(0L, 48_000, 0L, 1000L))
        val clamped = StorageValidators.computeTrimSampleRange(48_000L, 48_000, -50L, 5000L)
        assertNotNull(clamped)
        assertEquals(0L, clamped!!.first)
        assertEquals(47_999L, clamped.last)
    }

    @Test
    fun safTreeValidatorRejectsForbiddenRootsAndAllowsSubfolders() {
        assertFalse(StorageValidators.isAllowedSafTreeId("primary:"))
        assertFalse(StorageValidators.isAllowedSafTreeId("home:"))
        assertFalse(StorageValidators.isAllowedSafTreeId("1234-5678:"))
        assertFalse(StorageValidators.isAllowedSafTreeId("primary:Android/data"))
        assertFalse(StorageValidators.isAllowedSafTreeId("primary:Android/data/com.foo"))
        assertFalse(StorageValidators.isAllowedSafTreeId("primary:Android/obb"))
        assertFalse(StorageValidators.isAllowedSafTreeId("primary:Android"))

        assertTrue(StorageValidators.isAllowedSafTreeId("primary:Recordings/StillVoice"))
        assertTrue(StorageValidators.isAllowedSafTreeId("primary:Documents/Podcasts"))
        assertTrue(StorageValidators.isAllowedSafTreeId("primary:Music/VoiceMemos"))
    }

    @Test
    fun fileNameSanitizationRemovesIllegalCharacters() {
        val cleaned = StorageValidators.sanitizeFileName("My: Interview / *2026*?")
        assertFalse(cleaned.contains(':'))
        assertFalse(cleaned.contains('/'))
        assertFalse(cleaned.contains('*'))
        assertFalse(cleaned.contains('?'))
        assertTrue(cleaned.isNotBlank())
    }

    @Test
    fun trimWithCosineFadesSmoothsStartAndEndEdges() {
        val sampleRate = 48_000
        val count = 48_000 // 1 s constant amplitude
        val samples = FloatArray(count) { 0.8f }
        val src = tempFolder.newFile("fade_src.wav")
        val dst = tempFolder.newFile("fade_dst.wav")
        WavCodec.writePcm16MonoAtomic(src, samples, sampleRate)

        val meta = WavCodec.trimWavAtomic(src, dst, 0L, 1000L, fadeInMs = 100L, fadeOutMs = 100L)
        assertEquals(1000L, meta.durationMs)
        val (out, _) = WavCodec.readAsMonoFloat(dst)
        assertTrue("expected faded start near 0, got ${out.first()}", abs(out.first()) < 0.01f)
        assertTrue("expected faded end near 0, got ${out.last()}", abs(out.last()) < 0.01f)
        assertTrue("expected middle intact, got ${out[24_000]}", abs(out[24_000] - 0.8f) < 0.01f)
    }

    @Test
    fun removeSilenceCutsLongPauseAndKeepsSpeech() {
        val sampleRate = 48_000
        val count = 48_000 * 2 // 2 s: 0.4s tone + 1.2s silence + 0.4s tone
        val samples = FloatArray(count) { i ->
            when {
                i < 19_200 || i >= 76_800 -> (0.5 * sin(2.0 * PI * 440.0 * i / sampleRate)).toFloat()
                else -> 0f
            }
        }
        val src = tempFolder.newFile("sil_src.wav")
        val dst = tempFolder.newFile("sil_dst.wav")
        WavCodec.writePcm16MonoAtomic(src, samples, sampleRate)

        val meta = WavCodec.removeSilenceWavAtomic(
            sourceWav = src,
            targetWav = dst,
            thresholdDb = -40f,
            minSilenceMs = 450L,
            padKeepMs = 80L
        )
        // Expected ~ 400 + 80 + 80 + 400 = ~960 ms (well under original 2000 ms)
        assertTrue("expected trimmed duration < 1200ms, got ${meta.durationMs}", meta.durationMs in 820L..1200L)
        assertEquals(count.toLong(), WavCodec.parseHeader(src).totalFrames) // source untouched
    }
}
