package com.stillvoice.app.audio

import kotlin.math.max
import kotlin.math.min

/**
 * Pure non-destructive edit timeline model supporting:
 * - Outer Trim window (`trimStartFrac..trimEndFrac`)
 * - Arbitrary Cut / Delete clip segments (`cutRangesMs`, sorted & non-overlapping)
 * - Remove Long Pauses toggle
 * - Full Undo / Redo snapshot stacks
 */
data class CutRangeMs(
    val startMs: Long,
    val endMs: Long
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

data class EditSnapshot(
    val trimStartFrac: Float = 0f,
    val trimEndFrac: Float = 1f,
    val cutRanges: List<CutRangeMs> = emptyList(),
    val removeLongPauses: Boolean = false
) {
    fun hasEdits(): Boolean =
        trimStartFrac > 0.005f || trimEndFrac < 0.995f || cutRanges.isNotEmpty() || removeLongPauses
}

data class EditHistoryState(
    val current: EditSnapshot = EditSnapshot(),
    val undoStack: List<EditSnapshot> = emptyList(),
    val redoStack: List<EditSnapshot> = emptyList()
) {
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun commit(next: EditSnapshot): EditHistoryState {
        if (next == current) return this
        val newUndo = (undoStack + current).takeLast(MAX_UNDO_STEPS)
        return EditHistoryState(current = next, undoStack = newUndo, redoStack = emptyList())
    }

    fun undo(): EditHistoryState {
        if (undoStack.isEmpty()) return this
        val prev = undoStack.last()
        return EditHistoryState(
            current = prev,
            undoStack = undoStack.dropLast(1),
            redoStack = redoStack + current
        )
    }

    fun redo(): EditHistoryState {
        if (redoStack.isEmpty()) return this
        val next = redoStack.last()
        return EditHistoryState(
            current = next,
            undoStack = undoStack + current,
            redoStack = redoStack.dropLast(1)
        )
    }

    companion object {
        const val MAX_UNDO_STEPS = 40
    }
}

object EditRangeMath {

    /**
     * Adds [newCut] to [existing], merging any overlapping or adjacent ranges.
     */
    fun addAndMergeCut(
        existing: List<CutRangeMs>,
        newCut: CutRangeMs,
        durationMs: Long,
        minCutMs: Long = 100L
    ): List<CutRangeMs> {
        if (durationMs <= 0L) return existing
        val safeStart = newCut.startMs.coerceIn(0L, durationMs)
        val safeEnd = newCut.endMs.coerceIn(safeStart, durationMs)
        if (safeEnd - safeStart < minCutMs) return existing
        return mergeRanges(existing + CutRangeMs(safeStart, safeEnd))
    }

    fun mergeRanges(ranges: List<CutRangeMs>): List<CutRangeMs> {
        if (ranges.size <= 1) return ranges.filter { it.endMs > it.startMs }
        val sorted = ranges.filter { it.endMs > it.startMs }.sortedBy { it.startMs }
        val out = mutableListOf<CutRangeMs>()
        for (r in sorted) {
            val prev = out.lastOrNull()
            if (prev != null && r.startMs <= prev.endMs + 20L) {
                out[out.lastIndex] = CutRangeMs(prev.startMs, max(prev.endMs, r.endMs))
            } else {
                out.add(r)
            }
        }
        return out
    }

    /**
     * Computes the exact ordered kept segments inside `[trimStartMs, trimEndMs]`
     * after subtracting every cut in [cutRanges].
     */
    fun computeKeptRangesMs(
        durationMs: Long,
        trimStartFrac: Float,
        trimEndFrac: Float,
        cutRanges: List<CutRangeMs>,
        minKeptSegmentMs: Long = 40L
    ): List<CutRangeMs> {
        if (durationMs <= 0L) return emptyList()
        val windowStart = (trimStartFrac.coerceIn(0f, 1f) * durationMs).toLong()
        val windowEnd = (trimEndFrac.coerceIn(0f, 1f) * durationMs).toLong()
        if (windowEnd - windowStart < minKeptSegmentMs) return emptyList()

        val mergedCuts = mergeRanges(cutRanges)
        val kept = mutableListOf<CutRangeMs>()
        var cursor = windowStart

        for (cut in mergedCuts) {
            val cs = max(windowStart, cut.startMs)
            val ce = min(windowEnd, cut.endMs)
            if (ce <= windowStart || cs >= windowEnd) continue
            if (cs > cursor && cs - cursor >= minKeptSegmentMs) {
                kept.add(CutRangeMs(cursor, cs))
            }
            cursor = max(cursor, ce)
        }
        if (windowEnd > cursor && windowEnd - cursor >= minKeptSegmentMs) {
            kept.add(CutRangeMs(cursor, windowEnd))
        }
        return kept
    }

    fun totalKeptDurationMs(kept: List<CutRangeMs>): Long =
        kept.sumOf { it.durationMs }
}
