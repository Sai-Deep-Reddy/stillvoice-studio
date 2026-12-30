package com.stillvoice.app.storage

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import com.stillvoice.app.model.AudioFormat
import com.stillvoice.app.model.EnhancePreset
import com.stillvoice.app.model.ExportResult
import com.stillvoice.app.model.ExportTarget
import com.stillvoice.app.model.Recording
import com.stillvoice.app.model.SaveDestination
import com.stillvoice.app.model.SaveDestinationType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * Exports Original / Clean / Both audio files to:
 * - Default public `Recordings/StillVoice/` via MediaStore.Audio.Media (`RELATIVE_PATH`), OR
 * - User-selected SAF folder (`ACTION_OPEN_DOCUMENT_TREE` + persisted URI permission)
 *
 * Also validates SAF trees against forbidden roots, recovers cleanly from Android 15/16
 * revoked grants (`SecurityException`), and builds `FileProvider` Share Sheet intents.
 */
class UserFolderExporter(
    private val context: Context,
    private val fileStorage: AudioFileStorage
) {
    /**
     * Takes persistable read/write permission on a user-selected SAF tree URI and validates it.
     */
    fun persistAndBuildDestination(treeUri: Uri): Result<SaveDestination> {
        return runCatching {
            require(StorageValidators.isAllowedSafUri(treeUri)) {
                "Please choose a specific subfolder instead of a storage root or restricted Android directory."
            }
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            SaveDestination(
                type = SaveDestinationType.SAF_TREE,
                treeUriString = treeUri.toString(),
                displayPath = StorageValidators.formatSafDisplayPath(docId)
            )
        }
    }

    /**
     * Exports a recording's original, clean variant, or both to [destination].
     */
    suspend fun exportRecording(
        recording: Recording,
        target: ExportTarget,
        format: AudioFormat,
        destination: SaveDestination,
        preferredPreset: EnhancePreset? = null,
        bitrateKbps: Int = 192
    ): ExportResult = withContext(Dispatchers.IO) {
        val items = mutableListOf<Pair<File, String>>() // (sourceWav, fileName)

        if (target == ExportTarget.ORIGINAL || target == ExportTarget.BOTH) {
            val origFile = File(recording.originalFilePath)
            if (origFile.exists()) {
                val suffix = if (target == ExportTarget.BOTH) "original" else null
                items += origFile to StorageValidators.buildExportFileName(recording.title, suffix, format)
            }
        }

        if (target == ExportTarget.CLEAN || target == ExportTarget.BOTH) {
            val variant = if (preferredPreset != null && preferredPreset != EnhancePreset.ORIGINAL) {
                recording.variantFor(preferredPreset) ?: recording.latestVariant
            } else {
                recording.latestVariant
            }
            if (variant != null && File(variant.filePath).exists()) {
                val suffix = variant.preset.id
                items += File(variant.filePath) to StorageValidators.buildExportFileName(recording.title, suffix, format)
            } else if (target == ExportTarget.CLEAN) {
                return@withContext ExportResult(
                    success = false,
                    errorMessage = "No denoised version exists yet. Clean the recording first."
                )
            }
        }

        if (items.isEmpty()) {
            return@withContext ExportResult(
                success = false,
                errorMessage = "Source audio file could not be found."
            )
        }

        val savedUris = mutableListOf<String>()
        val displayPaths = mutableListOf<String>()
        val tempFiles = mutableListOf<File>()

        try {
            for ((srcWav, targetName) in items) {
                val fileToWrite = if (format == AudioFormat.M4A) {
                    val tempM4a = fileStorage.createTempExportFile("tmp_${System.nanoTime()}_$targetName")
                    tempFiles += tempM4a
                    fileStorage.encodeWavToM4a(srcWav, tempM4a, bitrateKbps)
                } else {
                    srcWav
                }

                when (destination.type) {
                    SaveDestinationType.SAF_TREE -> {
                        val treeUriStr = destination.treeUriString
                            ?: return@withContext ExportResult(
                                success = false,
                                errorMessage = "Selected folder is unavailable. Please pick a folder again.",
                                permissionRevoked = true
                            )
                        val treeUri = Uri.parse(treeUriStr)
                        val uri = writeToSafTree(treeUri, fileToWrite, targetName, format.mimeType)
                        savedUris += uri.toString()
                        displayPaths += "${destination.displayPath}/$targetName"
                    }
                    SaveDestinationType.DEFAULT_PUBLIC -> {
                        val uri = writeToMediaStore(fileToWrite, targetName, format.mimeType)
                        savedUris += uri.toString()
                        displayPaths += "${SaveDestination.DEFAULT_PUBLIC_DISPLAY_PATH}/$targetName"
                    }
                }
            }
            ExportResult(
                success = true,
                savedUris = savedUris,
                displayPaths = displayPaths
            )
        } catch (_: SecurityException) {
            ExportResult(
                success = false,
                errorMessage = "Folder permission expired. Please re-select your save folder or switch to Recordings/StillVoice.",
                permissionRevoked = true
            )
        } catch (t: Throwable) {
            ExportResult(
                success = false,
                errorMessage = t.message ?: "Export failed"
            )
        } finally {
            tempFiles.forEach { it.delete() }
        }
    }

    /**
     * Builds an Android Share Sheet intent pointing to a `FileProvider` URI for [audioFile].
     * Automatically converts to M4A if [format] is M4A.
     */
    suspend fun buildShareIntent(
        recording: Recording,
        preset: EnhancePreset,
        format: AudioFormat = AudioFormat.WAV,
        bitrateKbps: Int = 192
    ): Result<Intent> = withContext(Dispatchers.IO) {
        runCatching {
            val sourcePath = recording.filePathFor(preset)
            val srcFile = File(sourcePath)
            require(srcFile.exists()) { "Audio file missing" }

            val suffix = if (preset == EnhancePreset.ORIGINAL) null else preset.id
            val fileName = StorageValidators.buildExportFileName(recording.title, suffix, format)
            val shareFile = fileStorage.createTempExportFile(fileName)
            if (format == AudioFormat.M4A) {
                fileStorage.encodeWavToM4a(srcFile, shareFile, bitrateKbps)
            } else {
                srcFile.copyTo(shareFile, overwrite = true)
            }

            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                shareFile
            )

            Intent(Intent.ACTION_SEND).apply {
                type = format.mimeType
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, recording.title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    /**
     * Builds an Android Share Sheet intent (`ACTION_SEND_MULTIPLE`) sharing multiple
     * selected recordings at once via `FileProvider` URIs. Uses each recording's latest
     * enhanced variant if available, otherwise its original master.
     */
    suspend fun buildShareMultipleIntent(
        recordings: List<Recording>,
        format: AudioFormat = AudioFormat.WAV,
        bitrateKbps: Int = 192
    ): Result<Intent> = withContext(Dispatchers.IO) {
        runCatching {
            require(recordings.isNotEmpty()) { "No recordings selected" }
            if (recordings.size == 1) {
                val rec = recordings.first()
                val preset = rec.latestVariant?.preset ?: EnhancePreset.ORIGINAL
                return@runCatching buildShareIntent(rec, preset, format, bitrateKbps).getOrThrow()
            }

            val uris = ArrayList<Uri>(recordings.size)
            recordings.forEachIndexed { idx, rec ->
                val preset = rec.latestVariant?.preset ?: EnhancePreset.ORIGINAL
                val srcFile = File(rec.filePathFor(preset))
                if (!srcFile.exists()) return@forEachIndexed
                val suffix = if (preset == EnhancePreset.ORIGINAL) "${idx + 1}" else "${preset.id}_${idx + 1}"
                val fileName = StorageValidators.buildExportFileName(rec.title, suffix, format)
                val shareFile = fileStorage.createTempExportFile(fileName)
                if (format == AudioFormat.M4A) {
                    fileStorage.encodeWavToM4a(srcFile, shareFile, bitrateKbps)
                } else {
                    srcFile.copyTo(shareFile, overwrite = true)
                }
                uris.add(
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        shareFile
                    )
                )
            }
            require(uris.isNotEmpty()) { "Selected audio files are missing" }

            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = format.mimeType
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                putExtra(Intent.EXTRA_SUBJECT, "${uris.size} StillVoice Recordings")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun writeToSafTree(
        treeUri: Uri,
        sourceFile: File,
        displayName: String,
        mimeType: String
    ): Uri {
        val treeDoc = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw SecurityException("Folder access lost")
        if (!treeDoc.canWrite()) {
            throw SecurityException("Folder is no longer writable")
        }
        val uniqueName = resolveUniqueSafName(treeDoc, displayName)
        val created = DocumentsContract.createDocument(
            context.contentResolver,
            treeDoc.uri,
            mimeType,
            uniqueName
        ) ?: error("Could not create file in selected folder")

        context.contentResolver.openOutputStream(created, "w")?.use { out ->
            FileInputStream(sourceFile).use { input ->
                input.copyTo(out, bufferSize = 64 * 1024)
            }
        } ?: error("Could not open output stream for $uniqueName")
        return created
    }

    private fun resolveUniqueSafName(treeDoc: DocumentFile, desiredName: String): String {
        if (treeDoc.findFile(desiredName) == null) return desiredName
        val base = desiredName.substringBeforeLast('.')
        val ext = desiredName.substringAfterLast('.', missingDelimiterValue = "")
        for (i in 1..99) {
            val candidate = if (ext.isNotEmpty()) "${base}_$i.$ext" else "${base}_$i"
            if (treeDoc.findFile(candidate) == null) return candidate
        }
        return "${base}_${System.currentTimeMillis()}.$ext"
    }

    private fun writeToMediaStore(
        sourceFile: File,
        displayName: String,
        mimeType: String
    ): Uri {
        val relativePath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            "${Environment.DIRECTORY_RECORDINGS}/StillVoice/"
        } else {
            "${Environment.DIRECTORY_MUSIC}/StillVoice/"
        }

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        }

        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val uri = context.contentResolver.insert(collection, values)
            ?: error("Could not create MediaStore entry for $displayName")

        try {
            context.contentResolver.openOutputStream(uri, "w")?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            } ?: error("Failed writing to MediaStore URI")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                context.contentResolver.update(uri, doneValues, null, null)
            }
            return uri
        } catch (t: Throwable) {
            context.contentResolver.delete(uri, null, null)
            throw t
        }
    }
}
