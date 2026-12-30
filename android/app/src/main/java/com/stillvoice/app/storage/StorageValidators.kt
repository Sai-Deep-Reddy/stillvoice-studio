package com.stillvoice.app.storage

import android.net.Uri
import com.stillvoice.app.model.AudioFormat
import java.io.File

/**
 * Pure-JVM helpers for safe filename sanitization, trim range math,
 * and SAF tree URI validation (rejecting forbidden root locations).
 */
object StorageValidators {

    private val INVALID_FILENAME_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private val MULTIPLE_UNDERSCORES = Regex("_+")

    /** Forbidden SAF document tree IDs that represent broad/system roots. */
    private val FORBIDDEN_ROOT_DOCS = setOf(
        "primary:",
        "home:",
        "raw:/storage/emulated/0",
        "raw:/storage/emulated/0/"
    )

    fun sanitizeFileName(raw: String, fallback: String = "recording"): String {
        val cleaned = raw
            .replace(INVALID_FILENAME_CHARS, "_")
            .replace(MULTIPLE_UNDERSCORES, "_")
            .trim()
            .trim('.')
            .take(80)
        return if (cleaned.isBlank()) fallback else cleaned
    }

    fun buildExportFileName(
        title: String,
        suffix: String?,
        format: AudioFormat
    ): String {
        val base = sanitizeFileName(title, "stillvoice_recording")
        val full = if (suffix.isNullOrBlank()) base else "${base}_$suffix"
        return "$full.${format.extension}"
    }

    /**
     * Computes safe byte/sample bounds for non-destructive trimming.
     * Guarantees `0 <= startSample < endSample <= totalSamples`.
     */
    fun computeTrimSampleRange(
        totalSamples: Long,
        sampleRateHz: Int,
        startMs: Long,
        endMs: Long
    ): LongRange? {
        if (totalSamples <= 0L || sampleRateHz <= 0) return null
        val clampedStartMs = startMs.coerceAtLeast(0L)
        val clampedEndMs = if (endMs <= 0L) (totalSamples * 1000L) / sampleRateHz else endMs
        val startSample = ((clampedStartMs * sampleRateHz) / 1000L).coerceIn(0L, totalSamples - 1L)
        val endSample = ((clampedEndMs * sampleRateHz) / 1000L).coerceIn(startSample + 1L, totalSamples)
        return if (endSample > startSample) startSample until endSample else null
    }

    /**
     * Validates a candidate SAF document ID / URI string to prevent exporting to
     * unreadable/forbidden storage roots (e.g., Android/data, Android/obb, Downloads root on some OEMs, volume roots).
     */
    fun isAllowedSafTreeId(treeDocId: String): Boolean {
        val normalized = treeDocId.trim()
        if (normalized.isEmpty()) return false
        val lower = normalized.lowercase()
        if (FORBIDDEN_ROOT_DOCS.any { lower == it }) return false

        // Reject volume roots like "1234-5678:"
        if (lower.endsWith(":") && !lower.contains("/")) return false

        // Reject restricted Android/data or Android/obb scopes
        val pathPart = normalized.substringAfter(':', missingDelimiterValue = normalized)
            .replace('\\', '/')
            .trim('/')
            .lowercase()
        if (pathPart == "android/data" || pathPart.startsWith("android/data/")) return false
        if (pathPart == "android/obb" || pathPart.startsWith("android/obb/")) return false
        if (pathPart == "android") return false
        return true
    }

    fun formatSafDisplayPath(treeDocId: String): String {
        val volume = treeDocId.substringBefore(':', missingDelimiterValue = "")
        val relPath = treeDocId.substringAfter(':', missingDelimiterValue = treeDocId)
            .trim('/')
        return when {
            relPath.isEmpty() && volume.equals("primary", ignoreCase = true) -> "Internal Storage"
            volume.equals("primary", ignoreCase = true) -> "Internal/$relPath"
            volume.isNotEmpty() -> "$volume/$relPath"
            else -> relPath
        }
    }

    fun isAllowedSafUri(uri: Uri?): Boolean {
        if (uri == null || uri.scheme != "content") return false
        val path = uri.path.orEmpty()
        if (!path.contains("/tree/")) return false
        val treeId = Uri.decode(path.substringAfter("/tree/").substringBefore("/document/"))
        return isAllowedSafTreeId(treeId)
    }

    fun ensureParentExists(file: File) {
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
    }
}
