package com.stillvoice.app.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.stillvoice.app.model.AudioFormat
import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.Folder
import com.stillvoice.app.model.LibraryFilter
import com.stillvoice.app.model.Marker
import com.stillvoice.app.model.ProcessedVariant
import com.stillvoice.app.model.Recording
import com.stillvoice.app.model.RecordingSource
import com.stillvoice.app.model.SortOrder
import com.stillvoice.app.storage.AudioFileStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Pure filtering & sorting helper kept decoupled for JVM unit testing.
 */
object RecordingQuery {
    fun filterAndSort(
        all: List<Recording>,
        query: String = "",
        filter: LibraryFilter = LibraryFilter.ALL,
        folderId: String? = null,
        sortOrder: SortOrder = SortOrder.DATE_DESC,
        includeDeleted: Boolean = false
    ): List<Recording> {
        val trimmed = query.trim().lowercase()
        val filtered = all.asSequence()
            .filter { if (includeDeleted) it.isDeleted else !it.isDeleted }
            .filter { rec ->
                if (folderId != null && !includeDeleted) rec.folderId == folderId else true
            }
            .filter { rec ->
                if (includeDeleted) true else when (filter) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.RECORDED -> rec.source == RecordingSource.RECORDED
                    LibraryFilter.IMPORTED -> rec.source == RecordingSource.IMPORTED
                    LibraryFilter.ENHANCED -> rec.hasEnhancedVariant
                    LibraryFilter.STARRED -> rec.isStarred
                }
            }
            .filter { rec ->
                if (trimmed.isEmpty()) true
                else rec.title.lowercase().contains(trimmed) ||
                    rec.notes.lowercase().contains(trimmed) ||
                    rec.originalFileName.lowercase().contains(trimmed) ||
                    rec.tags.any { it.lowercase().contains(trimmed) }
            }

        return when (sortOrder) {
            SortOrder.DATE_DESC -> filtered.sortedByDescending { it.createdAtMs }.toList()
            SortOrder.DATE_ASC -> filtered.sortedBy { it.createdAtMs }.toList()
            SortOrder.NAME_ASC -> filtered.sortedBy { it.title.lowercase() }.toList()
            SortOrder.DURATION_DESC -> filtered.sortedByDescending { it.durationMs }.toList()
        }
    }

    fun encodePeaks(peaks: FloatArray): ByteArray {
        if (peaks.isEmpty()) return ByteArray(0)
        val bb = ByteBuffer.allocate(peaks.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (p in peaks) bb.putFloat(p)
        return bb.array()
    }

    fun decodePeaks(blob: ByteArray?): FloatArray {
        if (blob == null || blob.size < 4) return FloatArray(0)
        val count = blob.size / 4
        val bb = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(count) { bb.float }
    }
}

/**
 * Reactive SQLite-backed repository for recordings, processed variants, markers, folders,
 * and soft-delete recycle bin.
 */
class RecordingRepository(
    private val dbHelper: RecordingDatabaseHelper,
    private val fileStorage: AudioFileStorage
) {
    private val _recordings = MutableStateFlow<List<Recording>>(emptyList())
    val recordings: StateFlow<List<Recording>> = _recordings.asStateFlow()

    private val _folders = MutableStateFlow<List<Folder>>(emptyList())
    val folders: StateFlow<List<Folder>> = _folders.asStateFlow()

    suspend fun loadAll() = withContext(Dispatchers.IO) {
        val loadedFolders = queryFolders()
        val loadedRecordings = queryRecordings()
        _folders.value = loadedFolders
        _recordings.value = loadedRecordings
    }

    suspend fun upsertRecording(recording: Recording) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("id", recording.id)
                put("title", recording.title)
                put("source", recording.source.name)
                put("original_file_path", recording.originalFilePath)
                put("original_file_name", recording.originalFileName)
                put("format", recording.format.name)
                put("sample_rate_hz", recording.sampleRateHz)
                put("channels", recording.channels)
                put("duration_ms", recording.durationMs)
                put("file_size_bytes", recording.fileSizeBytes)
                if (recording.folderId != null) put("folder_id", recording.folderId) else putNull("folder_id")
                put("tags_csv", recording.tags.joinToString(","))
                put("is_starred", if (recording.isStarred) 1 else 0)
                put("is_deleted", if (recording.isDeleted) 1 else 0)
                if (recording.deletedAtMs != null) put("deleted_at_ms", recording.deletedAtMs) else putNull("deleted_at_ms")
                put("notes", recording.notes)
                put("peaks_blob", RecordingQuery.encodePeaks(recording.peaks))
                put("created_at_ms", recording.createdAtMs)
                put("updated_at_ms", recording.updatedAtMs)
            }
            db.insertWithOnConflict("recordings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

            recording.markers.forEach { marker -> insertMarkerInternal(db, marker) }
            recording.variants.forEach { variant -> insertVariantInternal(db, variant) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _recordings.value = queryRecordings()
    }

    suspend fun saveVariant(variant: ProcessedVariant) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            insertVariantInternal(db, variant)
            val cv = ContentValues().apply { put("updated_at_ms", System.currentTimeMillis()) }
            db.update("recordings", cv, "id = ?", arrayOf(variant.recordingId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _recordings.value = queryRecordings()
    }

    /**
     * Promotes an existing variant to be the latest/active variant (used for instant,
     * lossless Enhance Undo/Redo without deleting or re-encoding any audio files).
     */
    suspend fun promoteVariant(recordingId: String, variantId: String) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            var maxTs = now
            db.rawQuery(
                "SELECT MAX(created_at_ms) FROM processed_variants WHERE recording_id = ?",
                arrayOf(recordingId)
            ).use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    maxTs = maxOf(now, cursor.getLong(0) + 1L)
                }
            }
            val cv = ContentValues().apply { put("created_at_ms", maxTs) }
            db.update("processed_variants", cv, "id = ? AND recording_id = ?", arrayOf(variantId, recordingId))
            val recCv = ContentValues().apply { put("updated_at_ms", maxTs) }
            db.update("recordings", recCv, "id = ?", arrayOf(recordingId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _recordings.value = queryRecordings()
    }

    suspend fun deleteVariant(variant: ProcessedVariant) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.delete("processed_variants", "id = ?", arrayOf(variant.id))
        fileStorage.deleteFileSafely(variant.filePath)
        _recordings.value = queryRecordings()
    }

    suspend fun renameRecording(recordingId: String, newTitle: String) = withContext(Dispatchers.IO) {
        val clean = newTitle.trim().ifBlank { return@withContext }
        val cv = ContentValues().apply {
            put("title", clean)
            put("updated_at_ms", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.update("recordings", cv, "id = ?", arrayOf(recordingId))
        _recordings.value = queryRecordings()
    }

    suspend fun toggleStar(recordingId: String) = withContext(Dispatchers.IO) {
        val current = _recordings.value.firstOrNull { it.id == recordingId } ?: return@withContext
        val cv = ContentValues().apply {
            put("is_starred", if (current.isStarred) 0 else 1)
            put("updated_at_ms", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.update("recordings", cv, "id = ?", arrayOf(recordingId))
        _recordings.value = queryRecordings()
    }

    suspend fun moveToFolder(recordingId: String, folderId: String?) = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            if (folderId != null) put("folder_id", folderId) else putNull("folder_id")
            put("updated_at_ms", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.update("recordings", cv, "id = ?", arrayOf(recordingId))
        _recordings.value = queryRecordings()
    }

    suspend fun updateTags(recordingId: String, tags: List<String>) = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("tags_csv", tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(","))
            put("updated_at_ms", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.update("recordings", cv, "id = ?", arrayOf(recordingId))
        _recordings.value = queryRecordings()
    }

    suspend fun updateNotes(recordingId: String, notes: String) = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("notes", notes)
            put("updated_at_ms", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.update("recordings", cv, "id = ?", arrayOf(recordingId))
        _recordings.value = queryRecordings()
    }

    suspend fun addMarker(recordingId: String, timestampMs: Long, label: String): Marker =
        withContext(Dispatchers.IO) {
            val marker = Marker(
                id = UUID.randomUUID().toString(),
                recordingId = recordingId,
                timestampMs = timestampMs.coerceAtLeast(0L),
                label = label.trim().ifBlank { "Marker" },
                createdAtMs = System.currentTimeMillis()
            )
            insertMarkerInternal(dbHelper.writableDatabase, marker)
            _recordings.value = queryRecordings()
            marker
        }

    suspend fun deleteMarker(markerId: String) = withContext(Dispatchers.IO) {
        dbHelper.writableDatabase.delete("markers", "id = ?", arrayOf(markerId))
        _recordings.value = queryRecordings()
    }

    suspend fun moveToTrash(recordingId: String) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("is_deleted", 1)
            put("deleted_at_ms", now)
            put("updated_at_ms", now)
        }
        dbHelper.writableDatabase.update("recordings", cv, "id = ?", arrayOf(recordingId))
        _recordings.value = queryRecordings()
    }

    suspend fun restoreFromTrash(recordingId: String) = withContext(Dispatchers.IO) {
        val cv = ContentValues().apply {
            put("is_deleted", 0)
            putNull("deleted_at_ms")
            put("updated_at_ms", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.update("recordings", cv, "id = ?", arrayOf(recordingId))
        _recordings.value = queryRecordings()
    }

    suspend fun deleteForever(recordingId: String) = withContext(Dispatchers.IO) {
        val target = _recordings.value.firstOrNull { it.id == recordingId }
        dbHelper.writableDatabase.delete("recordings", "id = ?", arrayOf(recordingId))
        target?.let { rec ->
            fileStorage.deleteFileSafely(rec.originalFilePath)
            rec.variants.forEach { fileStorage.deleteFileSafely(it.filePath) }
        }
        _recordings.value = queryRecordings()
    }

    suspend fun moveManyToTrash(ids: Collection<String>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("is_deleted", 1)
                put("deleted_at_ms", now)
                put("updated_at_ms", now)
            }
            for (id in ids) {
                db.update("recordings", cv, "id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _recordings.value = queryRecordings()
    }

    suspend fun restoreManyFromTrash(ids: Collection<String>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("is_deleted", 0)
                putNull("deleted_at_ms")
                put("updated_at_ms", now)
            }
            for (id in ids) {
                db.update("recordings", cv, "id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _recordings.value = queryRecordings()
    }

    suspend fun deleteManyForever(ids: Collection<String>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        val targets = _recordings.value.filter { it.id in ids }
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            for (id in ids) {
                db.delete("recordings", "id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        targets.forEach { rec ->
            fileStorage.deleteFileSafely(rec.originalFilePath)
            rec.variants.forEach { fileStorage.deleteFileSafely(it.filePath) }
        }
        _recordings.value = queryRecordings()
    }

    suspend fun emptyTrash() = withContext(Dispatchers.IO) {
        val trashedIds = _recordings.value.asSequence().filter { it.isDeleted }.map { it.id }.toList()
        if (trashedIds.isNotEmpty()) {
            deleteManyForever(trashedIds)
        }
    }

    suspend fun pruneExpiredTrash(retentionDays: Int) = withContext(Dispatchers.IO) {
        if (retentionDays <= 0) return@withContext
        val cutoff = System.currentTimeMillis() - retentionDays * 24L * 60L * 60L * 1000L
        val expiredIds = _recordings.value.asSequence()
            .filter { it.isDeleted && it.deletedAtMs != null && it.deletedAtMs < cutoff }
            .map { it.id }
            .toList()
        if (expiredIds.isNotEmpty()) {
            deleteManyForever(expiredIds)
        }
    }

    suspend fun createFolder(name: String, colorHex: Long = 0xFFE6C275L): Folder =
        withContext(Dispatchers.IO) {
            val folder = Folder(
                id = UUID.randomUUID().toString(),
                name = name.trim().ifBlank { "New Folder" },
                colorHex = colorHex,
                createdAtMs = System.currentTimeMillis()
            )
            val cv = ContentValues().apply {
                put("id", folder.id)
                put("name", folder.name)
                put("color_hex", folder.colorHex)
                put("created_at_ms", folder.createdAtMs)
            }
            dbHelper.writableDatabase.insert("folders", null, cv)
            _folders.value = queryFolders()
            folder
        }

    suspend fun deleteFolder(folderId: String) = withContext(Dispatchers.IO) {
        dbHelper.writableDatabase.delete("folders", "id = ?", arrayOf(folderId))
        _folders.value = queryFolders()
        _recordings.value = queryRecordings()
    }

    fun getById(recordingId: String): Recording? =
        _recordings.value.firstOrNull { it.id == recordingId }

    private fun insertVariantInternal(db: android.database.sqlite.SQLiteDatabase, variant: ProcessedVariant) {
        val cv = ContentValues().apply {
            put("id", variant.id)
            put("recording_id", variant.recordingId)
            put("preset", variant.preset.id)
            put("file_path", variant.filePath)
            put("format", variant.format.name)
            put("sample_rate_hz", variant.sampleRateHz)
            put("channels", variant.channels)
            put("duration_ms", variant.durationMs)
            put("file_size_bytes", variant.fileSizeBytes)
            put("engine_name", variant.engineName)
            put("wet_dry_mix", variant.wetDryMix)
            if (variant.lufsIntegrated != null) put("lufs_integrated", variant.lufsIntegrated) else putNull("lufs_integrated")
            if (variant.noiseReductionDb != null) put("noise_reduction_db", variant.noiseReductionDb) else putNull("noise_reduction_db")
            if (variant.processingTimeMs != null) put("processing_time_ms", variant.processingTimeMs) else putNull("processing_time_ms")
            put("peaks_blob", RecordingQuery.encodePeaks(variant.peaks))
            put("created_at_ms", variant.createdAtMs)
        }
        db.insertWithOnConflict("processed_variants", null, cv, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun insertMarkerInternal(db: android.database.sqlite.SQLiteDatabase, marker: Marker) {
        val cv = ContentValues().apply {
            put("id", marker.id)
            put("recording_id", marker.recordingId)
            put("timestamp_ms", marker.timestampMs)
            put("label", marker.label)
            put("created_at_ms", marker.createdAtMs)
        }
        db.insertWithOnConflict("markers", null, cv, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun queryFolders(): List<Folder> {
        val list = mutableListOf<Folder>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT id, name, color_hex, created_at_ms FROM folders ORDER BY name COLLATE NOCASE ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += Folder(
                    id = c.getString(0),
                    name = c.getString(1),
                    colorHex = c.getLong(2),
                    createdAtMs = c.getLong(3)
                )
            }
        }
        return list
    }

    private fun queryRecordings(): List<Recording> {
        val db = dbHelper.readableDatabase
        val variantsByRec = mutableMapOf<String, MutableList<ProcessedVariant>>()
        db.rawQuery(
            """
            SELECT id, recording_id, preset, file_path, format, sample_rate_hz, channels,
                   duration_ms, file_size_bytes, engine_name, wet_dry_mix, lufs_integrated,
                   noise_reduction_db, processing_time_ms, peaks_blob, created_at_ms
            FROM processed_variants
            ORDER BY created_at_ms DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                val recId = c.getString(1)
                val v = ProcessedVariant(
                    id = c.getString(0),
                    recordingId = recId,
                    preset = EnhancePreset.fromId(c.getString(2)),
                    filePath = c.getString(3),
                    format = runCatching { AudioFormat.valueOf(c.getString(4)) }.getOrDefault(AudioFormat.WAV),
                    sampleRateHz = c.getInt(5),
                    channels = c.getInt(6),
                    durationMs = c.getLong(7),
                    fileSizeBytes = c.getLong(8),
                    engineName = c.getString(9),
                    wetDryMix = c.getFloat(10),
                    lufsIntegrated = if (c.isNull(11)) null else c.getFloat(11),
                    noiseReductionDb = if (c.isNull(12)) null else c.getFloat(12),
                    processingTimeMs = if (c.isNull(13)) null else c.getLong(13),
                    peaks = RecordingQuery.decodePeaks(c.getBlob(14)),
                    createdAtMs = c.getLong(15)
                )
                variantsByRec.getOrPut(recId) { mutableListOf() }.add(v)
            }
        }

        val markersByRec = mutableMapOf<String, MutableList<Marker>>()
        db.rawQuery(
            "SELECT id, recording_id, timestamp_ms, label, created_at_ms FROM markers ORDER BY timestamp_ms ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val recId = c.getString(1)
                val m = Marker(
                    id = c.getString(0),
                    recordingId = recId,
                    timestampMs = c.getLong(2),
                    label = c.getString(3),
                    createdAtMs = c.getLong(4)
                )
                markersByRec.getOrPut(recId) { mutableListOf() }.add(m)
            }
        }

        val list = mutableListOf<Recording>()
        db.rawQuery(
            """
            SELECT id, title, source, original_file_path, original_file_name, format,
                   sample_rate_hz, channels, duration_ms, file_size_bytes, folder_id,
                   tags_csv, is_starred, is_deleted, deleted_at_ms, notes, peaks_blob,
                   created_at_ms, updated_at_ms
            FROM recordings
            ORDER BY created_at_ms DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += c.toRecording(variantsByRec, markersByRec)
            }
        }
        return list
    }

    private fun Cursor.toRecording(
        variantsByRec: Map<String, List<ProcessedVariant>>,
        markersByRec: Map<String, List<Marker>>
    ): Recording {
        val id = getString(0)
        val tagsRaw = getString(11).orEmpty()
        return Recording(
            id = id,
            title = getString(1),
            source = runCatching { RecordingSource.valueOf(getString(2)) }.getOrDefault(RecordingSource.RECORDED),
            originalFilePath = getString(3),
            originalFileName = getString(4),
            format = runCatching { AudioFormat.valueOf(getString(5)) }.getOrDefault(AudioFormat.WAV),
            sampleRateHz = getInt(6),
            channels = getInt(7),
            durationMs = getLong(8),
            fileSizeBytes = getLong(9),
            folderId = if (isNull(10)) null else getString(10),
            tags = tagsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() },
            isStarred = getInt(12) == 1,
            isDeleted = getInt(13) == 1,
            deletedAtMs = if (isNull(14)) null else getLong(14),
            notes = getString(15).orEmpty(),
            peaks = RecordingQuery.decodePeaks(getBlob(16)),
            variants = variantsByRec[id].orEmpty(),
            markers = markersByRec[id].orEmpty(),
            createdAtMs = getLong(17),
            updatedAtMs = getLong(18)
        )
    }
}
