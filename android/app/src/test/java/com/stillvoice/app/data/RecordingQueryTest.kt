package com.stillvoice.app.data

import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.LibraryFilter
import com.stillvoice.app.model.ProcessedVariant
import com.stillvoice.app.model.Recording
import com.stillvoice.app.model.RecordingSource
import com.stillvoice.app.model.SortOrder
import com.stillvoice.app.model.AudioFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingQueryTest {

    private val sampleRecordings = listOf(
        Recording(
            id = "1",
            title = "Client Interview",
            source = RecordingSource.RECORDED,
            originalFilePath = "/m/1.wav",
            originalFileName = "1.wav",
            durationMs = 60_000L,
            folderId = "f1",
            tags = listOf("work", "interview"),
            isStarred = true,
            createdAtMs = 3000L,
            variants = listOf(
                ProcessedVariant(
                    id = "v1",
                    recordingId = "1",
                    preset = EnhancePreset.NATURAL,
                    filePath = "/p/1.wav",
                    format = AudioFormat.WAV,
                    sampleRateHz = 48_000,
                    channels = 1,
                    durationMs = 60_000L,
                    fileSizeBytes = 1000L,
                    engineName = "Broadcast DSP"
                )
            )
        ),
        Recording(
            id = "2",
            title = "Cafe Voice Note",
            source = RecordingSource.IMPORTED,
            originalFilePath = "/m/2.wav",
            originalFileName = "memo.m4a",
            durationMs = 120_000L,
            folderId = "f2",
            tags = listOf("personal"),
            isStarred = false,
            createdAtMs = 5000L
        ),
        Recording(
            id = "3",
            title = "Old Deleted Take",
            source = RecordingSource.RECORDED,
            originalFilePath = "/m/3.wav",
            originalFileName = "3.wav",
            durationMs = 15_000L,
            isDeleted = true,
            deletedAtMs = 4000L,
            createdAtMs = 1000L
        )
    )

    @Test
    fun filtersExcludeDeletedByDefaultAndIncludeOnlyInTrash() {
        val active = RecordingQuery.filterAndSort(sampleRecordings)
        assertEquals(listOf("2", "1"), active.map { it.id })

        val trashed = RecordingQuery.filterAndSort(sampleRecordings, includeDeleted = true)
        assertEquals(listOf("3"), trashed.map { it.id })
    }

    @Test
    fun filterBySourceEnhancedStarredAndFolder() {
        assertEquals(listOf("1"), RecordingQuery.filterAndSort(sampleRecordings, filter = LibraryFilter.RECORDED).map { it.id })
        assertEquals(listOf("2"), RecordingQuery.filterAndSort(sampleRecordings, filter = LibraryFilter.IMPORTED).map { it.id })
        assertEquals(listOf("1"), RecordingQuery.filterAndSort(sampleRecordings, filter = LibraryFilter.ENHANCED).map { it.id })
        assertEquals(listOf("1"), RecordingQuery.filterAndSort(sampleRecordings, filter = LibraryFilter.STARRED).map { it.id })
        assertEquals(listOf("2"), RecordingQuery.filterAndSort(sampleRecordings, folderId = "f2").map { it.id })
    }

    @Test
    fun searchMatchesTitleFilenameAndTags() {
        assertEquals(listOf("1"), RecordingQuery.filterAndSort(sampleRecordings, query = "interview").map { it.id })
        assertEquals(listOf("2"), RecordingQuery.filterAndSort(sampleRecordings, query = "memo.m4a").map { it.id })
        assertEquals(listOf("1"), RecordingQuery.filterAndSort(sampleRecordings, query = "work").map { it.id })
    }

    @Test
    fun sortingOrdersWorkCorrectly() {
        assertEquals(listOf("1", "2"), RecordingQuery.filterAndSort(sampleRecordings, sortOrder = SortOrder.DATE_ASC).map { it.id })
        assertEquals(listOf("2", "1"), RecordingQuery.filterAndSort(sampleRecordings, sortOrder = SortOrder.NAME_ASC).map { it.id })
        assertEquals(listOf("2", "1"), RecordingQuery.filterAndSort(sampleRecordings, sortOrder = SortOrder.DURATION_DESC).map { it.id })
    }

    @Test
    fun peaksBlobEncodeDecodeRoundTrip() {
        val original = floatArrayOf(0.0f, 0.25f, 0.5f, 0.99f, 0.12f)
        val blob = RecordingQuery.encodePeaks(original)
        val decoded = RecordingQuery.decodePeaks(blob)
        assertArrayEquals(original, decoded, 1e-6f)
        assertTrue(RecordingQuery.decodePeaks(null).isEmpty())
    }
}
