package com.stillvoice.app.cloud

import com.stillvoice.app.model.CloudClientContract
import com.stillvoice.app.model.CloudConfig
import com.stillvoice.app.model.CloudEnhanceMetadata
import com.stillvoice.app.model.CloudHealthResult
import com.stillvoice.app.model.CloudProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure `HttpURLConnection` client for the optional Modal serverless "Studio Silence" backend.
 *
 * Security & privacy guarantees:
 * - Enforces [CloudConfig.privacyConsentGranted] BEFORE reading or uploading any audio bytes.
 * - Sends `X-API-Key` header on `/health` and `/enhance`.
 * - Streams uploads & downloads in 32 KB buffers with progress callbacks and cancellation support.
 * - Writes downloads to a temp `.part` file and atomically renames; deletes temp files on failure/cancel.
 */
class StudioCloudClient : CloudClientContract {

    companion object {
        const val DEFAULT_FREE_HF_SPACE_URL = "https://drewthomasson-deepfilternet2-no-limit.hf.space"
    }

    private val cancelled = AtomicBoolean(false)
    @Volatile
    private var activeConnection: HttpURLConnection? = null

    override fun cancel() {
        cancelled.set(true)
        try {
            activeConnection?.disconnect()
        } catch (_: Throwable) {
            // Safe ignore on concurrent abort
        }
    }

    override suspend fun checkHealth(config: CloudConfig): CloudHealthResult =
        withContext(Dispatchers.IO) {
            if (config.provider == CloudProvider.FREE_HF_SPACE) {
                return@withContext checkFreeHfSpaceHealth(config)
            }
            val base = normalizeBaseUrl(config.baseUrl)
            if (base.isBlank()) {
                return@withContext CloudHealthResult(
                    ok = false,
                    message = "Server URL is empty"
                )
            }
            if (config.provider == CloudProvider.AI_COUSTICS && config.aiCousticsLicenseKey.isBlank()) {
                return@withContext CloudHealthResult(
                    ok = false,
                    message = "ai-coustics License Key is empty"
                )
            }
            val startMs = System.currentTimeMillis()
            var conn: HttpURLConnection? = null
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    try {
                        conn?.disconnect()
                    } catch (_: Throwable) {
                    }
                }
            }
            try {
                conn = (URL("$base/health").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    val trimmedKey = config.apiKey.trim()
                    if (trimmedKey.isNotEmpty()) {
                        setRequestProperty("X-API-Key", trimmedKey)
                    }
                    setRequestProperty("User-Agent", "StillVoice-Android/1.0")
                }
                val code = conn.responseCode
                val latency = System.currentTimeMillis() - startMs
                val body = try {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                } catch (_: Throwable) {
                    ""
                }

                if (code in 200..299) {
                    val retentionHint = if (body.contains("zero-retention", ignoreCase = true)) {
                        "zero-retention"
                    } else {
                        "online"
                    }
                    CloudHealthResult(
                        ok = true,
                        message = "Connected (${latency} ms · $retentionHint)",
                        latencyMs = latency,
                        engineInfo = body.take(240)
                    )
                } else {
                    val detail = extractErrorDetail(body).ifBlank { "HTTP $code" }
                    CloudHealthResult(
                        ok = false,
                        message = "Server error ($detail)",
                        latencyMs = latency,
                        engineInfo = body.take(240)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SocketTimeoutException) {
                CloudHealthResult(
                    ok = false,
                    message = "Connection timed out (cold start or unreachable URL)",
                    latencyMs = System.currentTimeMillis() - startMs
                )
            } catch (e: Exception) {
                CloudHealthResult(
                    ok = false,
                    message = e.message ?: "Connection failed",
                    latencyMs = System.currentTimeMillis() - startMs
                )
            } finally {
                cancelHandle?.dispose()
                conn?.disconnect()
            }
        }

    override suspend fun enhanceAudio(
        inputFile: File,
        outputFile: File,
        config: CloudConfig,
        onProgress: ((fraction: Float, message: String) -> Unit)?
    ): Result<CloudEnhanceMetadata> {
        val effectiveMode = when (config.provider) {
            CloudProvider.AI_COUSTICS -> "aicoustics"
            CloudProvider.FREE_HF_SPACE -> "free_hf_space"
            CloudProvider.MODAL -> config.cloudModelMode.ifBlank { "resemble" }
        }
        return enhanceAudioWithOptions(
            inputFile = inputFile,
            outputFile = outputFile,
            config = config,
            mode = effectiveMode,
            wetDry = 1.0f,
            denoiseOnly = false,
            dereverb = false,
            broadcastDsp = true,
            outputFormat = if (outputFile.extension.equals("m4a", ignoreCase = true)) "m4a" else "wav",
            aicModel = config.aiCousticsModel.ifBlank { "quail-voice-focus" },
            onProgress = onProgress
        )
    }

    suspend fun enhanceAudioWithOptions(
        inputFile: File,
        outputFile: File,
        config: CloudConfig,
        mode: String = "resemble",
        wetDry: Float = 1.0f,
        denoiseOnly: Boolean = false,
        dereverb: Boolean = false,
        broadcastDsp: Boolean = true,
        outputFormat: String = "wav",
        lambd: Float = 0.5f,
        tau: Float = 0.5f,
        aicModel: String = "quail-voice-focus",
        onProgress: ((fraction: Float, message: String) -> Unit)? = null
    ): Result<CloudEnhanceMetadata> = withContext(Dispatchers.IO) {
        // Strict privacy consent guard — never touch or transmit user audio without explicit consent
        if (!config.privacyConsentGranted) {
            return@withContext Result.failure(
                SecurityException("Cloud enhancement requires explicit privacy consent in Settings.")
            )
        }
        if (!inputFile.exists() || inputFile.length() <= 0L) {
            return@withContext Result.failure(
                IllegalArgumentException("Input audio file is missing or empty.")
            )
        }
        if (config.provider == CloudProvider.FREE_HF_SPACE ||
            mode.equals("free_hf_space", ignoreCase = true)
        ) {
            return@withContext enhanceViaFreeHfSpace(
                inputFile = inputFile,
                outputFile = outputFile,
                config = config,
                onProgress = onProgress
            )
        }
        val base = normalizeBaseUrl(config.baseUrl)
        if (base.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("Cloud Studio URL is not configured in Settings.")
            )
        }
        if (mode.equals("aicoustics", ignoreCase = true) && config.aiCousticsLicenseKey.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("ai-coustics License Key is required in Settings -> Cloud Studio.")
            )
        }

        cancelled.set(false)
        val parentDir = outputFile.parentFile
        parentDir?.mkdirs()
        cleanupStalePartFiles(parentDir)
        val tempFile = File(parentDir, "${outputFile.name}.cloud-${UUID.randomUUID()}.part")
        val boundary = "----StillVoiceBoundary${UUID.randomUUID().toString().replace("-", "")}"
        val timeoutMs = (config.timeoutSeconds.coerceIn(30, 600)) * 1000

        var conn: HttpURLConnection? = null
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                cancel()
            }
        }
        try {
            coroutineContext.ensureActive()
            onProgress?.invoke(0.05f, "Connecting to Studio Cloud…")
            conn = (URL("$base/enhance").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                doInput = true
                useCaches = false
                connectTimeout = 20_000
                readTimeout = timeoutMs
                setChunkedStreamingMode(64 * 1024)
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty("User-Agent", "StillVoice-Android/1.0")
                val trimmedApiKey = config.apiKey.trim()
                if (trimmedApiKey.isNotEmpty()) {
                    setRequestProperty("X-API-Key", trimmedApiKey)
                }
                // Pass-through per-request ONLY — never logged, cached, or persisted server-side.
                val trimmedAicKey = config.aiCousticsLicenseKey.trim()
                if (mode.equals("aicoustics", ignoreCase = true) && trimmedAicKey.isNotEmpty()) {
                    setRequestProperty("X-AIC-License-Key", trimmedAicKey)
                }
            }
            activeConnection = conn

            val fields = mutableListOf(
                "mode" to mode.trim().lowercase(Locale.US),
                "denoise_only" to denoiseOnly.toString(),
                "wet_dry" to String.format(Locale.US, "%.3f", wetDry.coerceIn(0f, 1f)),
                "dereverb" to dereverb.toString(),
                "broadcast_dsp" to broadcastDsp.toString(),
                "output_format" to outputFormat.trim().lowercase(Locale.US),
                "lambd" to String.format(Locale.US, "%.3f", lambd.coerceIn(0f, 1f)),
                "tau" to String.format(Locale.US, "%.3f", tau.coerceIn(0f, 1f))
            )
            if (mode.equals("aicoustics", ignoreCase = true)) {
                fields += "aic_model" to aicModel.trim().ifBlank { "quail-voice-focus" }
            }

            BufferedOutputStream(conn.outputStream, 32 * 1024).use { out ->
                // Write form fields
                for ((name, value) in fields) {
                    val part = buildString {
                        append("--").append(boundary).append("\r\n")
                        append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
                        append(value).append("\r\n")
                    }
                    out.write(part.toByteArray(Charsets.UTF_8))
                }

                // Write file header
                val safeName = inputFile.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val mime = if (inputFile.extension.equals("m4a", true)) "audio/mp4" else "audio/wav"
                val fileHeader = buildString {
                    append("--").append(boundary).append("\r\n")
                    append("Content-Disposition: form-data; name=\"file\"; filename=\"").append(safeName).append("\"\r\n")
                    append("Content-Type: ").append(mime).append("\r\n\r\n")
                }
                out.write(fileHeader.toByteArray(Charsets.UTF_8))

                // Stream audio bytes with upload progress (0.05 -> 0.45)
                val totalBytes = inputFile.length().coerceAtLeast(1L)
                var uploaded = 0L
                val buf = ByteArray(32 * 1024)
                BufferedInputStream(FileInputStream(inputFile), 32 * 1024).use { input ->
                    while (true) {
                        if (cancelled.get()) throw CancellationException("Upload cancelled")
                        coroutineContext.ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        uploaded += read
                        val frac = 0.05f + 0.40f * (uploaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        onProgress?.invoke(frac, "Uploading audio…")
                    }
                }

                out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }

            if (cancelled.get()) throw CancellationException("Cancelled")
            coroutineContext.ensureActive()
            onProgress?.invoke(0.55f, "Restoring on Studio Cloud…")

            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = try {
                    conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                } catch (_: Throwable) {
                    ""
                }
                val cleanDetail = extractErrorDetail(errBody).ifBlank { conn.responseMessage ?: "HTTP $code" }
                throw IllegalStateException("Studio Cloud error (HTTP $code): $cleanDetail")
            }

            val expectedBytes = conn.contentLengthLong
            var downloaded = 0L
            onProgress?.invoke(0.75f, "Downloading enhanced audio…")

            BufferedInputStream(conn.inputStream, 32 * 1024).use { input ->
                FileOutputStream(tempFile).use { fileOut ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        if (cancelled.get()) throw CancellationException("Download cancelled")
                        coroutineContext.ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        fileOut.write(buf, 0, read)
                        downloaded += read
                        if (expectedBytes > 0L) {
                            val frac = 0.75f + 0.22f * (downloaded.toFloat() / expectedBytes.toFloat()).coerceIn(0f, 1f)
                            onProgress?.invoke(frac, "Downloading enhanced audio…")
                        }
                    }
                    fileOut.fd.sync()
                }
            }

            if (tempFile.length() <= 44L) {
                throw IllegalStateException("Received empty or invalid audio from Studio Cloud.")
            }
            if (outputFile.exists()) outputFile.delete()
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }

            val headerMode = conn.getHeaderField("X-StillVoice-Mode")?.takeIf { it.isNotBlank() }
            val headerSr = conn.getHeaderField("X-StillVoice-Sample-Rate")?.toIntOrNull()
            val headerEngine = conn.getHeaderField("X-StillVoice-Engine")
                ?.takeIf { it.isNotBlank() }
                ?: if (headerMode != null) {
                    val srLabel = headerSr?.let { " ${it / 1000}kHz" }.orEmpty()
                    "Studio Cloud (${headerMode.replaceFirstChar { it.uppercase() }}$srLabel)"
                } else {
                    "Studio Cloud (${mode.replaceFirstChar { it.uppercase() }})"
                }
            val headerLufs = conn.getHeaderField("X-StillVoice-Lufs")?.toFloatOrNull()
            val headerDurationMs = conn.getHeaderField("X-StillVoice-Duration-Ms")?.toLongOrNull() ?: 0L

            onProgress?.invoke(1.0f, "Studio enhancement complete")
            Result.success(
                CloudEnhanceMetadata(
                    engineName = headerEngine,
                    durationMs = headerDurationMs,
                    lufsIntegrated = headerLufs
                )
            )
        } catch (e: SocketTimeoutException) {
            Result.failure(
                IllegalStateException("Studio Cloud timed out after ${timeoutMs / 1000}s (GPU cold start or slow network).", e)
            )
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            cancelHandle?.dispose()
            activeConnection = null
            if (tempFile.exists()) {
                tempFile.delete()
            }
            conn?.disconnect()
        }
    }

    private suspend fun checkFreeHfSpaceHealth(config: CloudConfig): CloudHealthResult {
        val spaceBase = resolveFreeHfSpaceUrl(config.baseUrl)
        val startMs = System.currentTimeMillis()
        val endpoints = listOf("$spaceBase/info", "$spaceBase/config")
        var lastError = "Connection failed"
        for (urlStr in endpoints) {
            var conn: HttpURLConnection? = null
            val cancelHandle = kotlin.coroutines.coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    try {
                        conn?.disconnect()
                    } catch (_: Throwable) {
                    }
                }
            }
            try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    setRequestProperty("User-Agent", "StillVoice-Android/1.0")
                }
                val code = conn.responseCode
                val latency = System.currentTimeMillis() - startMs
                if (code in 200..299) {
                    val body = try {
                        conn.inputStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    } catch (_: Throwable) {
                        ""
                    }
                    return CloudHealthResult(
                        ok = true,
                        message = "Connected (Free HF Space · No API Key needed)",
                        latencyMs = latency,
                        engineInfo = body.take(240).ifBlank { spaceBase }
                    )
                }
                lastError = "HTTP $code"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message ?: "Connection failed"
            } finally {
                cancelHandle?.dispose()
                conn?.disconnect()
            }
        }
        return CloudHealthResult(
            ok = false,
            message = "Free HF Space unreachable ($lastError)",
            latencyMs = System.currentTimeMillis() - startMs
        )
    }

    private suspend fun enhanceViaFreeHfSpace(
        inputFile: File,
        outputFile: File,
        config: CloudConfig,
        onProgress: ((fraction: Float, message: String) -> Unit)?
    ): Result<CloudEnhanceMetadata> {
        val spaceBase = resolveFreeHfSpaceUrl(config.baseUrl)
        cancelled.set(false)
        val parentDir = outputFile.parentFile
        parentDir?.mkdirs()
        cleanupStalePartFiles(parentDir)
        val tempFile = File(parentDir, "${outputFile.name}.cloud-${UUID.randomUUID()}.part")
        val boundary = "----StillVoiceHfBoundary${UUID.randomUUID().toString().replace("-", "")}"
        val timeoutMs = (config.timeoutSeconds.coerceIn(30, 600)) * 1000

        var conn: HttpURLConnection? = null
        val cancelHandle = kotlin.coroutines.coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                cancel()
            }
        }
        return try {
            kotlin.coroutines.coroutineContext.ensureActive()
            onProgress?.invoke(0.05f, "Uploading to Free HF Space…")

            // Step 1: POST /upload (multipart field "files")
            val uploadedPath = run {
                val uploadConn = (URL("$spaceBase/upload").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    doInput = true
                    useCaches = false
                    connectTimeout = 20_000
                    readTimeout = timeoutMs
                    setChunkedStreamingMode(64 * 1024)
                    setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                    setRequestProperty("User-Agent", "StillVoice-Android/1.0")
                }
                conn = uploadConn
                activeConnection = uploadConn

                val safeName = inputFile.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val mime = if (inputFile.extension.equals("m4a", true)) "audio/mp4" else "audio/wav"
                BufferedOutputStream(uploadConn.outputStream, 32 * 1024).use { out ->
                    val fileHeader = buildString {
                        append("--").append(boundary).append("\r\n")
                        append("Content-Disposition: form-data; name=\"files\"; filename=\"").append(safeName).append("\"\r\n")
                        append("Content-Type: ").append(mime).append("\r\n\r\n")
                    }
                    out.write(fileHeader.toByteArray(Charsets.UTF_8))

                    val totalBytes = inputFile.length().coerceAtLeast(1L)
                    var uploaded = 0L
                    val buf = ByteArray(32 * 1024)
                    BufferedInputStream(FileInputStream(inputFile), 32 * 1024).use { input ->
                        while (true) {
                            if (cancelled.get()) throw CancellationException("Upload cancelled")
                            kotlin.coroutines.coroutineContext.ensureActive()
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            uploaded += read
                            val frac = 0.05f + 0.35f * (uploaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            onProgress?.invoke(frac, "Uploading to Free HF Space…")
                        }
                    }
                    out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                    out.flush()
                }

                val uploadCode = uploadConn.responseCode
                val uploadBody = try {
                    val stream = if (uploadCode in 200..299) uploadConn.inputStream else uploadConn.errorStream
                    stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                } catch (_: Throwable) {
                    ""
                } finally {
                    uploadConn.disconnect()
                }
                if (uploadCode !in 200..299) {
                    throw IllegalStateException("Free HF Space upload failed (HTTP $uploadCode): ${extractErrorDetail(uploadBody)}")
                }
                parseFirstJsonArrayString(uploadBody)
                    ?: throw IllegalStateException("Free HF Space did not return an uploaded file path.")
            }

            if (cancelled.get()) throw CancellationException("Cancelled")
            kotlin.coroutines.coroutineContext.ensureActive()
            onProgress?.invoke(0.45f, "Queueing on Free HF Space…")

            // Step 2: POST /call/predict -> {"event_id": "..."}
            val eventId = run {
                val predictConn = (URL("$spaceBase/call/predict").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    doInput = true
                    useCaches = false
                    connectTimeout = 20_000
                    readTimeout = timeoutMs
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("User-Agent", "StillVoice-Android/1.0")
                }
                conn = predictConn
                activeConnection = predictConn

                val escapedPath = escapeJsonString(uploadedPath)
                val payload = """{"data":[{"path":"$escapedPath","meta":{"_type":"gradio.FileData"}}]}"""
                predictConn.outputStream.use { out ->
                    out.write(payload.toByteArray(Charsets.UTF_8))
                    out.flush()
                }

                val predictCode = predictConn.responseCode
                val predictBody = try {
                    val stream = if (predictCode in 200..299) predictConn.inputStream else predictConn.errorStream
                    stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                } catch (_: Throwable) {
                    ""
                } finally {
                    predictConn.disconnect()
                }
                if (predictCode !in 200..299) {
                    throw IllegalStateException("Free HF Space predict call failed (HTTP $predictCode): ${extractErrorDetail(predictBody)}")
                }
                Regex("\"event_id\"\\s*:\\s*\"([^\"]+)\"").find(predictBody)?.groupValues?.get(1)
                    ?: throw IllegalStateException("Free HF Space did not return an event_id.")
            }

            if (cancelled.get()) throw CancellationException("Cancelled")
            kotlin.coroutines.coroutineContext.ensureActive()
            onProgress?.invoke(0.58f, "Enhancing on Free HF Space…")

            // Step 3: GET /call/predict/{event_id} SSE stream -> extract output download URL
            // Cap public HF Space SSE queue wait at 25s so congested queues trigger fast local fallback.
            val sseTimeoutMs = minOf(timeoutMs, 25_000)
            val downloadUrl = run {
                val sseConn = (URL("$spaceBase/call/predict/$eventId").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = sseTimeoutMs
                    setRequestProperty("Accept", "text/event-stream")
                    setRequestProperty("User-Agent", "StillVoice-Android/1.0")
                }
                conn = sseConn
                activeConnection = sseConn

                val sseCode = sseConn.responseCode
                if (sseCode !in 200..299) {
                    val err = try {
                        sseConn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    } catch (_: Throwable) {
                        ""
                    } finally {
                        sseConn.disconnect()
                    }
                    throw IllegalStateException("Free HF Space stream failed (HTTP $sseCode): ${extractErrorDetail(err)}")
                }

                var currentEvent = ""
                var resolvedUrl: String? = null
                try {
                    sseConn.inputStream.bufferedReader().useLines { lines ->
                        for (rawLine in lines) {
                            if (cancelled.get()) throw CancellationException("Cancelled")
                            kotlin.coroutines.coroutineContext.ensureActive()
                            val line = rawLine.trim()
                            if (line.startsWith("event:")) {
                                currentEvent = line.removePrefix("event:").trim()
                            } else if (line.startsWith("data:")) {
                                val dataPayload = line.removePrefix("data:").trim()
                                if (currentEvent.equals("error", ignoreCase = true)) {
                                    throw IllegalStateException(
                                        "Free HF Space error: ${extractErrorDetail(dataPayload).ifBlank { "processing failed" }}"
                                    )
                                }
                                if (currentEvent.equals("complete", ignoreCase = true)) {
                                    resolvedUrl = extractGradioFileUrl(spaceBase, dataPayload)
                                    if (!resolvedUrl.isNullOrBlank()) break
                                }
                            }
                        }
                    }
                } finally {
                    sseConn.disconnect()
                }
                resolvedUrl ?: throw IllegalStateException("Free HF Space stream ended without an enhanced audio URL.")
            }

            if (cancelled.get()) throw CancellationException("Cancelled")
            kotlin.coroutines.coroutineContext.ensureActive()
            onProgress?.invoke(0.75f, "Downloading enhanced audio…")

            // Step 4: Download the enhanced WAV to tempFile and atomically rename to outputFile
            val dlConn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "StillVoice-Android/1.0")
            }
            conn = dlConn
            activeConnection = dlConn

            val dlCode = dlConn.responseCode
            if (dlCode !in 200..299) {
                throw IllegalStateException("Failed to download enhanced audio from Free HF Space (HTTP $dlCode).")
            }
            val expectedBytes = dlConn.contentLengthLong
            var downloaded = 0L
            BufferedInputStream(dlConn.inputStream, 32 * 1024).use { input ->
                FileOutputStream(tempFile).use { fileOut ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        if (cancelled.get()) throw CancellationException("Download cancelled")
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        fileOut.write(buf, 0, read)
                        downloaded += read
                        if (expectedBytes > 0L) {
                            val frac = 0.75f + 0.22f * (downloaded.toFloat() / expectedBytes.toFloat()).coerceIn(0f, 1f)
                            onProgress?.invoke(frac, "Downloading enhanced audio…")
                        }
                    }
                    fileOut.fd.sync()
                }
            }

            if (tempFile.length() <= 44L) {
                throw IllegalStateException("Received empty or invalid audio from Free HF Space.")
            }
            if (outputFile.exists()) outputFile.delete()
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }

            onProgress?.invoke(1.0f, "Free Cloud enhancement complete")
            Result.success(
                CloudEnhanceMetadata(
                    engineName = "Free Cloud (HF Space DeepFilterNet)",
                    durationMs = 0L,
                    lufsIntegrated = null
                )
            )
        } catch (e: SocketTimeoutException) {
            Result.failure(
                IllegalStateException("Free HF Space timed out after ${timeoutMs / 1000}s (Space may be waking up).", e)
            )
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            cancelHandle?.dispose()
            activeConnection = null
            if (tempFile.exists()) {
                tempFile.delete()
            }
            conn?.disconnect()
        }
    }

    private fun resolveFreeHfSpaceUrl(rawBaseUrl: String): String {
        val normalized = normalizeBaseUrl(rawBaseUrl)
        if (normalized.isBlank() || normalized.contains("modal.run", ignoreCase = true)) {
            return DEFAULT_FREE_HF_SPACE_URL
        }
        return normalized
    }

    private fun parseFirstJsonArrayString(json: String): String? {
        val m = Regex("""\[\s*"((?:\\.|[^"\\])+)"""").find(json) ?: return null
        return unescapeJsonString(m.groupValues[1])
    }

    private fun extractGradioFileUrl(spaceBase: String, dataJson: String): String? {
        val urlMatch = Regex(""""url"\s*:\s*"((?:\\.|[^"\\])+)"""").find(dataJson)
        if (urlMatch != null) {
            val rawUrl = unescapeJsonString(urlMatch.groupValues[1])
            if (rawUrl.startsWith("http://", ignoreCase = true) ||
                rawUrl.startsWith("https://", ignoreCase = true)
            ) {
                return rawUrl
            }
            if (rawUrl.isNotBlank()) {
                return "$spaceBase/${rawUrl.trimStart('/')}"
            }
        }
        val pathMatch = Regex(""""path"\s*:\s*"((?:\\.|[^"\\])+)"""").find(dataJson)
        if (pathMatch != null) {
            val rawPath = unescapeJsonString(pathMatch.groupValues[1])
            if (rawPath.isNotBlank()) {
                return "$spaceBase/file=$rawPath"
            }
        }
        return null
    }

    private fun escapeJsonString(raw: String): String =
        raw.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun unescapeJsonString(escaped: String): String =
        escaped.replace("\\/", "/").replace("\\\"", "\"").replace("\\\\", "\\")

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    private fun extractErrorDetail(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        val detailMatch = Regex("\"detail\"\\s*:\\s*\"([^\"]+)\"").find(trimmed)
        if (detailMatch != null) {
            return detailMatch.groupValues[1].take(200)
        }
        return trimmed.replace(Regex("\\s+"), " ").take(200)
    }

    private fun cleanupStalePartFiles(dir: File?) {
        if (dir == null || !dir.isDirectory) return
        val cutoffMs = System.currentTimeMillis() - 15 * 60 * 1000L
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.contains(".cloud-") && f.name.endsWith(".part") && f.lastModified() < cutoffMs) {
                try {
                    f.delete()
                } catch (_: Throwable) {
                }
            }
        }
    }
}
