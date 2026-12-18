package com.vervenest.mnc.data

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * MediaUploader implementation backed by the Python FastAPI backend.
 * Uploads images, posters, and videos to independent storage endpoints
 * (/api/images/upload, /api/posters/upload, /api/videos/upload).
 */
class FastApiMediaUploader(
    private val context: Context,
    private val apiConfig: MariaDbApiConfig,
    private val httpClient: OkHttpClient = defaultHttpClient()
) : MediaUploader {

    private val baseUrl: String
        get() = apiConfig.normalizedBaseUrl

    override suspend fun uploadImage(
        localUriString: String,
        onProgress: (Float) -> Unit
    ): Result<String> = uploadMedia(
        localUriString = localUriString,
        endpointPath = "/api/images/upload",
        filePrefix = "image",
        defaultExt = "jpg",
        mimeType = "image/jpeg",
        onProgress = onProgress
    )

    override suspend fun uploadPoster(
        localUriString: String,
        onProgress: (Float) -> Unit
    ): Result<String> = uploadMedia(
        localUriString = localUriString,
        endpointPath = "/api/posters/upload",
        filePrefix = "poster",
        defaultExt = "jpg",
        mimeType = "image/jpeg",
        onProgress = onProgress
    )

    override suspend fun uploadVideo(
        localUriString: String,
        onProgress: (Float) -> Unit
    ): Result<String> = uploadMedia(
        localUriString = localUriString,
        endpointPath = "/api/videos/upload",
        filePrefix = "video",
        defaultExt = "mp4",
        mimeType = "video/mp4",
        onProgress = onProgress
    )

    private suspend fun uploadMedia(
        localUriString: String,
        endpointPath: String,
        filePrefix: String,
        defaultExt: String,
        mimeType: String,
        onProgress: (Float) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        val trimmed = localUriString.trim()
        if (trimmed.isBlank() || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return@withContext Result.success(trimmed)
        }

        if (!apiConfig.hasApiKey && !com.vervenest.mnc.ui.components.isTestEnvironment) {
            return@withContext Result.failure(UnauthenticatedException(401, "HTTP 401: Admin authentication token is required before uploading media."))
        }

        var tempFile: File? = null
        try {
            val sourceUri = MediaUploadUtils.resolveUri(trimmed)
            if (filePrefix == "video") {
                val valErr = MediaUploadUtils.validateVideoLimits(context, sourceUri)
                if (valErr != null) {
                    return@withContext Result.failure(IllegalArgumentException(valErr))
                }
            }

            tempFile = if (filePrefix == "video") {
                getMediaFileFromUri(context, sourceUri)
            } else {
                val compressedBytes = MediaUploadUtils.compressImageToJpeg(context, sourceUri)
                val tempImageFile = File(context.cacheDir, "upload_image_${UUID.randomUUID()}.jpg")
                FileOutputStream(tempImageFile).use { it.write(compressedBytes) }
                tempImageFile
            }

            val fileToUpload = tempFile
            if (fileToUpload == null || fileToUpload.length() <= 0L) {
                return@withContext Result.failure(IllegalArgumentException("Selected media file could not be read."))
            }

            val uploadUrl = "$baseUrl$endpointPath"
            val pathExt = sourceUri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
            val ext = when {
                mimeType.contains("webm") || pathExt == "webm" -> "webm"
                mimeType.contains("quicktime") || pathExt == "mov" -> "mov"
                mimeType.contains("mkv") || pathExt == "mkv" -> "mkv"
                mimeType.contains("3gp") || pathExt == "3gp" -> "3gp"
                mimeType.contains("avi") || pathExt == "avi" -> "avi"
                else -> defaultExt
            }
            val uploadFileName = "${filePrefix}_${UUID.randomUUID()}.$ext"

            val minProgress = 0.05f
            onProgress(minProgress)

            val fileBody = MediaUploadUtils.CountingFileRequestBody(
                file = fileToUpload,
                contentType = mimeType.toMediaType()
            ) { bytesWritten, totalBytes ->
                if (totalBytes > 0L) {
                    val fraction = (minProgress + (bytesWritten.toFloat() / totalBytes.toFloat()) * 0.90f)
                        .coerceIn(minProgress, 0.95f)
                    onProgress(fraction)
                }
            }

            val multipartBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", uploadFileName, fileBody)

            val requestBuilder = Request.Builder()
                .url(uploadUrl)
                .header("Accept", "application/json")

            val token = apiConfig.apiKey.trim().ifBlank {
                com.vervenest.mnc.BuildConfig.MARIADB_API_KEY.trim()
            }
            if (token.isNotBlank() && !token.endsWith("_PLACEHOLDER", ignoreCase = true)) {
                requestBuilder.header("Authorization", "Bearer $token")
            }

            requestBuilder.post(multipartBuilder.build())

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val errorDetail = extractApiError(response.code, bodyStr)
                    Log.w(TAG, "FastAPI upload failed: $errorDetail")
                    return@withContext Result.failure(
                        if (response.code == 401) UnauthenticatedException(401, errorDetail) else IllegalStateException(errorDetail)
                    )
                }

                val json = JSONObject(bodyStr)
                val rawMediaUrl = json.optString("media_url", "").ifBlank {
                    json.optString("mediaUrl", "")
                }

                if (rawMediaUrl.isBlank()) {
                    Log.w(TAG, "FastAPI upload response missing media_url: $bodyStr")
                    return@withContext Result.failure(IllegalStateException("Response missing media URL."))
                }

                val resolvedMediaUrl = resolveAbsoluteMediaUrl(rawMediaUrl)
                onProgress(1f)
                Result.success(resolvedMediaUrl)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "FastAPI upload failed", e)
            val friendlyMsg = when (e) {
                is OutOfMemoryError ->
                    "Out of memory while preparing media file. Please try a smaller file."
                is java.net.UnknownHostException, is java.net.ConnectException ->
                    "Unable to connect to server (${apiConfig.normalizedBaseUrl}). Please check your internet connection."
                is java.net.SocketTimeoutException ->
                    "Connection to server timed out (${apiConfig.normalizedBaseUrl}). Please try again."
                else -> e.localizedMessage ?: e.message ?: "Media upload failed."
            }
            Result.failure(IllegalStateException(friendlyMsg, e))
        } finally {
            try {
                if (tempFile != null && tempFile.canonicalPath.startsWith(context.cacheDir.canonicalPath)) {
                    tempFile.delete()
                }
            } catch (_: Exception) {}
        }
    }

    private fun resolveAbsoluteMediaUrl(rawUrl: String): String {
        return MediaUploadUtils.resolveMediaUrl(rawUrl, apiConfig.normalizedBaseUrl)
    }

    private fun extractApiError(code: Int, body: String): String {
        return try {
            val trimmed = body.trim()
            if (trimmed.isBlank()) return "HTTP $code"
            val json = JSONObject(trimmed)
            val detailObj = json.opt("detail")
            val detailStr = when (detailObj) {
                is org.json.JSONArray -> {
                    val messages = mutableListOf<String>()
                    for (i in 0 until detailObj.length()) {
                        val item = detailObj.optJSONObject(i)
                        val msg = item?.optString("msg") ?: item?.toString() ?: ""
                        val loc = item?.optJSONArray("loc")?.let { locArr ->
                            (0 until locArr.length()).map { locArr.optString(it) }.joinToString(".")
                        } ?: ""
                        if (msg.isNotBlank()) {
                            if (loc.isNotBlank()) messages.add("$loc: $msg") else messages.add(msg)
                        }
                    }
                    messages.joinToString("; ")
                }
                is JSONObject -> detailObj.optString("msg", detailObj.toString())
                null -> ""
                else -> detailObj.toString()
            }
            val msg = detailStr.ifBlank {
                json.optString("error", "").ifBlank { json.optString("message", "") }
            }
            if (msg.isNotBlank()) "HTTP $code: $msg" else "HTTP $code"
        } catch (_: Exception) {
            "HTTP $code"
        }
    }

    private fun getMediaFileFromUri(context: Context, uri: android.net.Uri): File {
        if (uri.scheme == "file" || uri.scheme == null) {
            val path = uri.path ?: uri.toString().removePrefix("file://")
            val f = File(path)
            if (f.exists() && f.length() > 0L) return f
        }
        val tempOutput = File(context.cacheDir, "upload_video_${UUID.randomUUID()}.mp4")
        val inputStream = try {
            context.contentResolver.openInputStream(uri)
        } catch (_: Exception) {
            null
        } ?: (uri.path?.let { try { File(it).inputStream() } catch (_: Exception) { null } })

        inputStream?.use { input ->
            FileOutputStream(tempOutput).use { output -> input.copyTo(output) }
        }
        return tempOutput
    }

    companion object {
        private const val TAG = "FastApiMediaUploader"

        private fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(600, TimeUnit.SECONDS)
                .readTimeout(600, TimeUnit.SECONDS)
                .connectionSpecs(listOf(okhttp3.ConnectionSpec.MODERN_TLS, okhttp3.ConnectionSpec.CLEARTEXT))
                .build()
        }
    }
}
