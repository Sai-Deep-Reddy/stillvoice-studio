package com.stillvoice.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RecorderMathTest {

    @Test
    fun softLimiterPassesNormalLevelsUnchangedAndCapsPeaks() {
        assertEquals(0.0f, VoiceRecorderEngine.softLimit(0.0f), 1e-6f)
        assertEquals(0.5f, VoiceRecorderEngine.softLimit(0.5f), 1e-6f)
        assertEquals(-0.8f, VoiceRecorderEngine.softLimit(-0.8f), 1e-6f)

        val hotPos = VoiceRecorderEngine.softLimit(2.5f)
        val hotNeg = VoiceRecorderEngine.softLimit(-2.5f)
        assertTrue("expected positive limited < 1.0, got $hotPos", hotPos in 0.85f..0.999f)
        assertTrue("expected negative limited > -1.0, got $hotNeg", hotNeg in -0.999f..-0.85f)
        assertEquals(hotPos, abs(hotNeg), 1e-5f)
    }

    @Test
    fun dbConversionIsAccurate() {
        assertEquals(0f, VoiceRecorderEngine.linearToDbfs(1f), 0.01f)
        assertEquals(-6.02f, VoiceRecorderEngine.linearToDbfs(0.5f), 0.05f)
        assertEquals(-96f, VoiceRecorderEngine.linearToDbfs(0f), 0.01f)
        assertEquals(2.0f, VoiceRecorderEngine.dbToLinear(6.0206f), 0.01f)
        assertEquals(1.0f, VoiceRecorderEngine.dbToLinear(0f), 1e-5f)
    }

    @Test
    fun perceptualWaveformScalesSpeechNaturally() {
        val silent = VoiceRecorderEngine.perceptualWaveformAmp(0f, 0f)
        val speech = VoiceRecorderEngine.perceptualWaveformAmp(0.063f, 0.045f) // ~ -25 dBFS
        val loud = VoiceRecorderEngine.perceptualWaveformAmp(0.9f, 0.6f)

        assertEquals(0f, silent, 1e-4f)
        assertTrue("expected -25 dBFS speech > 0.45 visually, got $speech", speech > 0.45f)
        assertTrue("expected loud > speech, got loud=$loud speech=$speech", loud > speech)
        assertTrue("expected <= 1.0, got $loud", loud <= 1f)
    }

    @Test
    fun coalesceLiveBatchMerges20msChunksInto240msContiguousBlock() {
        val queue = java.util.concurrent.ArrayBlockingQueue<FloatArray>(64)
        for (i in 1..15) {
            queue.offer(FloatArray(960) { i.toFloat() })
        }
        val first = FloatArray(960) { 0f }
        val batch = VoiceRecorderEngine.coalesceLiveBatch(
            queue = queue,
            firstChunk = first,
            targetBatchSamples = 11_520, // 240 ms @ 48 kHz = 12 chunks
            stopping = true
        )
        assertEquals(11_520, batch.size)
        assertEquals(0f, batch[0], 1e-5f)
        assertEquals(11f, batch[11_519], 1e-5f)
        assertEquals(4, queue.size) // 15 - 11 = 4 chunks remaining in queue
    }
}
