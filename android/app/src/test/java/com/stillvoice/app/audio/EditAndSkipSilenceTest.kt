package com.stillvoice.app.audio

import com.stillvoice.app.storage.WavCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class EditAndSkipSilenceTest {

    @Test
    fun skipSilenceNeverCutsNaturalShortPauses() {
        // 0..1000ms voice, 1000..1500ms natural pause (500ms), 1500..2500ms voice
        val bins = FloatArray(50) { i ->
            val ms = i * 50L
            if (ms in 1000L until 1500L) 0.001f else 0.35f
        }
        val thresh = SilenceSkipPlanner.computeAdaptiveThreshold(bins, 0.008f)
        assertNotNull(thresh)
        // Checking inside the 500 ms pause should NOT trigger a jump
        for (pos in 1000L..1450L step 50L) {
            val jump = SilenceSkipPlanner.findNextJumpTargetMs(
                bins = bins,
                binMs = 50L,
                currentPosMs = pos,
                durationMs = 2500L,
                thresholdLinear = thresh!!
            )
            assertNull("Expected no jump inside 500ms pause at $pos ms", jump)
        }
    }

    @Test
    fun skipSilenceKeepsComfortableGapAroundLongPause() {
        // 0..1000ms voice, 1000..3000ms dead air (2000ms), 3000..4000ms voice
        val bins = FloatArray(80) { i ->
            val ms = i * 50L
            if (ms in 1000L until 3000L) 0.0002f else 0.40f
        }
        val thresh = SilenceSkipPlanner.computeAdaptiveThreshold(bins, 0.008f)!!

        // At 1050ms (only 50ms after speech ended): MUST wait to protect word tail!
        assertNull(
            SilenceSkipPlanner.findNextJumpTargetMs(
                bins = bins, binMs = 50L, currentPosMs = 1050L, durationMs = 4000L, thresholdLinear = thresh
            )
        )
        // At 1200ms (200ms after speech ended): jump lands at 3000 - 220 = 2780ms!
        val target = SilenceSkipPlanner.findNextJumpTargetMs(
            bins = bins, binMs = 50L, currentPosMs = 1200L, durationMs = 4000L, thresholdLinear = thresh
        )
        assertEquals(2780L, target)
    }

    @Test
    fun skipSilenceProtectsSoftVoiceOnQuietRecordings() {
        // Soft voice peak = 0.04 (~ -28 dBFS), pauses = 0.0001
        val bins = FloatArray(80) { i ->
            val ms = i * 50L
            if (ms in 1000L until 3000L) 0.0001f else 0.04f
        }
        val configuredHigh = 0.05f // user threshold higher than soft voice!
        val adaptive = SilenceSkipPlanner.computeAdaptiveThreshold(bins, configuredHigh)
        assertNotNull(adaptive)
        assertTrue("Adaptive threshold ($adaptive) must stay well below soft voice (0.04)", adaptive!! < 0.015f)
    }

    @Test
    fun skipSilenceIgnoresTrailingSilenceAtEndOfFile() {
        val bins = FloatArray(80) { i ->
            if (i * 50L < 1000L) 0.4f else 0.0001f
        }
        val thresh = SilenceSkipPlanner.computeAdaptiveThreshold(bins, 0.008f)!!
        assertNull(
            SilenceSkipPlanner.findNextJumpTargetMs(
                bins = bins, binMs = 50L, currentPosMs = 1500L, durationMs = 4000L, thresholdLinear = thresh
            )
        )
    }

    @Test
    fun cutRangesMergeAndComputeKeptSegmentsCorrectly() {
        val cuts = EditRangeMath.addAndMergeCut(
            existing = listOf(CutRangeMs(2000L, 4000L)),
            newCut = CutRangeMs(3500L, 5000L),
            durationMs = 10_000L
        )
        assertEquals(listOf(CutRangeMs(2000L, 5000L)), cuts)

        val kept = EditRangeMath.computeKeptRangesMs(
            durationMs = 10_000L,
            trimStartFrac = 0.1f,  // 1000ms
            trimEndFrac = 0.9f,    // 9000ms
            cutRanges = cuts
        )
        assertEquals(
            listOf(CutRangeMs(1000L, 2000L), CutRangeMs(5000L, 9000L)),
            kept
        )
        assertEquals(5000L, EditRangeMath.totalKeptDurationMs(kept))
    }

    @Test
    fun editHistoryUndoRedoWorksAndClearsRedoOnNewCommit() {
        var h = EditHistoryState()
        assertFalse(h.canUndo)
        assertFalse(h.canRedo)

        val cut1 = EditSnapshot(cutRanges = listOf(CutRangeMs(1000L, 2000L)))
        val cut2 = EditSnapshot(cutRanges = listOf(CutRangeMs(1000L, 2000L), CutRangeMs(4000L, 5000L)))
        h = h.commit(cut1).commit(cut2)
        assertTrue(h.canUndo)
        assertEquals(2, h.current.cutRanges.size)

        h = h.undo()
        assertEquals(1, h.current.cutRanges.size)
        assertTrue(h.canRedo)

        h = h.redo()
        assertEquals(2, h.current.cutRanges.size)

        // Undo then new edit clears redo stack
        h = h.undo().commit(EditSnapshot(trimStartFrac = 0.2f, trimEndFrac = 0.8f))
        assertFalse(h.canRedo)
        assertEquals(0.2f, h.current.trimStartFrac, 0.001f)
    }

    @Test
    fun exportKeptRangesStitchesSegmentsWithSmoothJoinFade() {
        val sr = 16_000
        val src = File.createTempFile("sv_cut_src_", ".wav")
        val dst = File.createTempFile("sv_cut_dst_", ".wav")
        try {
            val totalSamples = sr * 3 // 3 seconds of loud 440 Hz tone
            val samples = FloatArray(totalSamples) { i ->
                (0.5 * sin(2.0 * PI * 440.0 * i / sr)).toFloat()
            }
            WavCodec.writePcm16MonoAtomic(src, samples, sr)

            // Keep 0..1000ms and 2000..3000ms (cut middle 1s out)
            val meta = WavCodec.exportKeptRangesWavAtomic(
                sourceWav = src,
                targetWav = dst,
                keptRangesMs = listOf(CutRangeMs(0L, 1000L), CutRangeMs(2000L, 3000L)),
                joinFadeMs = 20L
            )
            assertTrue("Expected ~2000ms output, got ${meta.durationMs}ms", meta.durationMs in 1980L..2020L)

            val (outSamples, _) = WavCodec.readAsMonoFloat(dst)
            val joinIdx = sr // right around 1.0s seam
            val seamAmp = abs(outSamples[joinIdx])
            assertTrue("Expected smooth cosine fade at join seam, got amplitude $seamAmp", seamAmp < 0.05f)
        } finally {
            src.delete()
            dst.delete()
        }
    }
}
