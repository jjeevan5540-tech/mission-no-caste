package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.example.BuildConfig
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject

const val IMAGEKIT_ID: String = "e4ospls4j"
const val IMAGEKIT_URL_ENDPOINT: String = "https://ik.imagekit.io/e4ospls4j"
const val IMAGEKIT_UPLOAD_ENDPOINT: String = "https://upload.imagekit.io/api/v1/files/upload"

const val IMAGEKIT_IMAGES_FOLDER: String = "/mission_no_caste/images"
const val IMAGEKIT_VIDEOS_FOLDER: String = "/mission_no_caste/videos"

const val MAX_VIDEO_BYTES: Long = 30L * 1024L * 1024L // 30 MB
const val MAX_VIDEO_DURATION_MS: Long = 60_000L // 60 seconds
const val MAX_IMAGE_DIMENSION: Int = 1280
const val IMAGE_JPEG_QUALITY: Int = 80

interface MediaUploader {
    suspend fun uploadImage(localUriString: String, onProgress: (Float) -> Unit = {}): Result<String>
    suspend fun uploadPoster(localUriString: String, onProgress: (Float) -> Unit = {}): Result<String> {
        return uploadImage(localUriString, onProgress)
    }
    suspend fun uploadVideo(localUriString: String, onProgress: (Float) -> Unit = {}): Result<String>
}

private data class ImageKitSignedAuth(
    val token: String,
    val expire: String,
    val signature: String,
    val publicKey: String
)

/**
 * Uploads compressed images and validated videos to ImageKit (ID: e4ospls4j,
 * URL endpoint: https://ik.imagekit.io/e4ospls4j) via Upload API v1 and returns
 * the public HTTPS CDN URL.
 *
 * Authentication priority:
 * 1. Production signed client-side upload: when IMAGEKIT_AUTH_ENDPOINT is configured,
 *    fetches one-time { token, expire, signature } from the auth endpoint and uploads
 *    with publicKey (never placing a private key in the request).
 * 2. Prototype/dev direct upload fallback: when IMAGEKIT_AUTH_ENDPOINT is unset and
 *    IMAGEKIT_PRIVATE_KEY is configured via BuildConfig (AI Studio Secrets panel),
 *    authenticates with HTTP Basic Auth (username = privateKey, password = "").
 */
class ImageKitMediaUploader(
    private val context: Context,
    private val urlEndpoint: String = IMAGEKIT_URL_ENDPOINT,
    private val uploadEndpoint: String = IMAGEKIT_UPLOAD_ENDPOINT,
    private val publicKey: String = BuildConfig.IMAGEKIT_PUBLIC_KEY,
    private val authEndpoint: String = BuildConfig.IMAGEKIT_AUTH_ENDPOINT,
    private val privateKey: String = BuildConfig.IMAGEKIT_PRIVATE_KEY,
    private val httpClient: OkHttpClient = defaultHttpClient()
) : MediaUploader {

    override suspend fun uploadImage(
        localUriString: String,
        onProgress: (Float) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        val trimmed = localUriString.trim()
        if (trimmed.isBlank() || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return@withContext Result.success(trimmed)
        }

        var compressedFile: File? = null
        try {
            val sourceUri = resolveUri(trimmed)
            compressedFile = compressImageToJpeg(context, sourceUri)
            val fileToUpload = compressedFile
            if (fileToUpload.length() <= 0L) {
                return@withContext Result.failure(IllegalArgumentException("Selected image could not be read."))
            }
            if (fileToUpload.length() > MAX_VIDEO_BYTES) {
                return@withContext Result.failure(IllegalArgumentException("Image exceeds maximum upload size."))
            }

            val uploadFileName = buildUploadFileName(
                context = context,
                sourceUri = sourceUri,
                prefix = "poster",
                extension = "jpg"
            )
            uploadFileToImageKit(
                file = fileToUpload,
                fileName = uploadFileName,
                mimeType = "image/jpeg",
                folder = IMAGEKIT_IMAGES_FOLDER,
                onProgress = onProgress
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Image upload failed", e)
            Result.failure(e)
        } finally {
            try {
                compressedFile?.delete()
            } catch (_: Exception) {}
        }
    }

    override suspend fun uploadVideo(
        localUriString: String,
        onProgress: (Float) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        val trimmed = localUriString.trim()
        if (trimmed.isBlank() || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return@withContext Result.success(trimmed)
        }

        var tempCopy: File? = null
        try {
            val sourceUri = resolveUri(trimmed)
            val validationError = validateVideoLimits(context, sourceUri)
            if (validationError != null) {
                return@withContext Result.failure(IllegalArgumentException(validationError))
            }

            val ext = detectVideoExtension(context, sourceUri)
            val mimeType = when (ext) {
                "webm" -> "video/webm"
                "mov" -> "video/quicktime"
                "mkv" -> "video/x-matroska"
                else -> "video/mp4"
            }

            val uploadFile = when (sourceUri.scheme) {
                "file" -> sourceUri.path?.let { File(it) }
                null -> File(sourceUri.toString())
                else -> {
                    val out = File(context.cacheDir, "upload_vid_${UUID.randomUUID()}.$ext")
                    context.contentResolver.openInputStream(sourceUri)?.use { input ->
                        FileOutputStream(out).use { output -> input.copyTo(output) }
                    }
                    tempCopy = out
                    out
                }
            }

            if (uploadFile == null || !uploadFile.exists() || uploadFile.length() <= 0L) {
                return@withContext Result.failure(IllegalArgumentException("Selected video could not be read."))
            }
            if (uploadFile.length() > MAX_VIDEO_BYTES) {
                return@withContext Result.failure(IllegalArgumentException("Video must be under 60 sec and 30 MB"))
            }

            val uploadFileName = buildUploadFileName(
                context = context,
                sourceUri = sourceUri,
                prefix = "video",
                extension = ext
            )
            uploadFileToImageKit(
                file = uploadFile,
                fileName = uploadFileName,
                mimeType = mimeType,
                folder = IMAGEKIT_VIDEOS_FOLDER,
                onProgress = onProgress
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Video upload failed", e)
            Result.failure(e)
        } finally {
            try {
                tempCopy?.delete()
            } catch (_: Exception) {}
        }
    }

    private fun uploadFileToImageKit(
        file: File,
        fileName: String,
        mimeType: String,
        folder: String,
        onProgress: (Float) -> Unit
    ): Result<String> {
        val cleanAuthEndpoint = authEndpoint.trim()
        val hasCustomAuthEndpoint = isValidAuthEndpoint(cleanAuthEndpoint)
        val cleanPrivateKey = privateKey.trim()
        val hasPrivateKey = isConfigured(cleanPrivateKey)

        if (!hasCustomAuthEndpoint && !hasPrivateKey) {
            Log.e(
                TAG,
                "Media upload credentials missing. Configure IMAGEKIT_AUTH_ENDPOINT + IMAGEKIT_PUBLIC_KEY " +
                    "(recommended) or IMAGEKIT_PRIVATE_KEY (prototype only) in AI Studio Secrets."
            )
            return Result.failure(IllegalStateException("Media upload is not configured."))
        }

        onProgress(0.05f)

        val signedAuth = if (hasCustomAuthEndpoint) {
            val authRes = fetchSignedAuthParams(cleanAuthEndpoint)
            if (authRes.isSuccess) {
                authRes.getOrNull()
            } else if (hasPrivateKey) {
                Log.w(TAG, "Auth endpoint failed; falling back to direct key authentication.", authRes.exceptionOrNull())
                null
            } else {
                return Result.failure(
                    authRes.exceptionOrNull() ?: IllegalStateException("Unable to authorize media upload.")
                )
            }
        } else {
            null
        }

        val minProgress = if (signedAuth != null) 0.12f else 0.05f
        onProgress(minProgress)

        val fileBody = CountingFileRequestBody(
            file = file,
            contentType = mimeType.toMediaType()
        ) { bytesWritten, totalBytes ->
            if (totalBytes > 0L) {
                val fraction = (minProgress + (bytesWritten.toFloat() / totalBytes.toFloat()) * (0.95f - minProgress))
                    .coerceIn(minProgress, 0.95f)
                onProgress(fraction)
            }
        }

        val multipartBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, fileBody)
            .addFormDataPart("fileName", fileName)
            .addFormDataPart("useUniqueFileName", "true")
            .addFormDataPart("folder", folder)

        if (signedAuth != null) {
            multipartBuilder
                .addFormDataPart("publicKey", signedAuth.publicKey)
                .addFormDataPart("token", signedAuth.token)
                .addFormDataPart("expire", signedAuth.expire)
                .addFormDataPart("signature", signedAuth.signature)
        }

        val requestBuilder = Request.Builder()
            .url(uploadEndpoint)
            .header("Accept", "application/json")
            .post(multipartBuilder.build())

        // ImageKit rejects requests that include both an Authorization header and signed client params.
        if (signedAuth == null) {
            requestBuilder.header("Authorization", Credentials.basic(cleanPrivateKey, ""))
        }

        httpClient.newCall(requestBuilder.build()).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detailedErr = extractUploadError(response.code, bodyStr)
                Log.w(TAG, "Media upload rejected: $detailedErr")
                return Result.failure(IllegalStateException("Upload failed (HTTP ${response.code})"))
            }

            val json = JSONObject(bodyStr)
            val resolvedUrl = resolveUploadedUrl(json)
            if (resolvedUrl.isBlank()) {
                Log.w(TAG, "Upload response missing url/filePath: $bodyStr")
                return Result.failure(IllegalStateException("Upload response did not contain a media URL."))
            }

            onProgress(1f)
            return Result.success(resolvedUrl)
        }
    }

    private fun fetchSignedAuthParams(endpoint: String): Result<ImageKitSignedAuth> {
        val authRequest = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/json")
            .get()
            .build()

        httpClient.newCall(authRequest).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                Log.w(TAG, "Auth endpoint failed (HTTP ${response.code}): $bodyStr")
                return Result.failure(IllegalStateException("Unable to authorize media upload."))
            }

            return try {
                val json = JSONObject(bodyStr)
                val token = json.optString("token", "").trim()
                val expire = json.opt("expire")?.toString()?.trim().orEmpty()
                val signature = json.optString("signature", "").trim()
                val responsePublicKey = json.optString("publicKey", "").trim()
                val resolvedPublicKey = when {
                    isConfigured(publicKey) -> publicKey.trim()
                    isConfigured(responsePublicKey) -> responsePublicKey
                    else -> ""
                }

                if (token.isBlank() || expire.isBlank() || signature.isBlank() || resolvedPublicKey.isBlank()) {
                    Log.w(TAG, "Auth endpoint response missing token/expire/signature/publicKey.")
                    Result.failure(IllegalStateException("Invalid media upload authorization response."))
                } else {
                    Result.success(
                        ImageKitSignedAuth(
                            token = token,
                            expire = expire,
                            signature = signature,
                            publicKey = resolvedPublicKey
                        )
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse auth endpoint JSON", e)
                Result.failure(IllegalStateException("Invalid media upload authorization response."))
            }
        }
    }

    private fun resolveUploadedUrl(json: JSONObject): String {
        val directUrl = json.optString("url", "").trim()
        if (directUrl.startsWith("https://") || directUrl.startsWith("http://")) {
            return directUrl
        }
        val filePath = json.optString("filePath", "").trim()
        if (filePath.isNotBlank()) {
            val base = urlEndpoint.trimEnd('/')
            val normalizedPath = filePath.trimStart('/')
            return "$base/$normalizedPath"
        }
        return ""
    }

    private fun extractUploadError(httpCode: Int, body: String): String {
        return try {
            val json = JSONObject(body)
            val message = json.optString("message", "")
                .ifBlank { json.optJSONObject("error")?.optString("message", "").orEmpty() }
            if (message.isNotBlank()) "HTTP $httpCode: $message" else "HTTP $httpCode"
        } catch (_: Exception) {
            "HTTP $httpCode"
        }
    }

    private fun isConfigured(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.isNotBlank() &&
            !trimmed.endsWith("_PLACEHOLDER", ignoreCase = true) &&
            !trimmed.endsWith("_DEFAULT_VALUE", ignoreCase = true)
    }

    private fun isValidAuthEndpoint(value: String): Boolean {
        val trimmed = value.trim()
        if (!isConfigured(trimmed)) return false
        val lower = trimmed.lowercase()
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) return false
        // ImageKit CDN delivery endpoints (ik.imagekit.io) and the upload API host itself
        // are not client-side signing servers.
        if (lower.contains("://ik.imagekit.io") || lower.contains("://upload.imagekit.io")) {
            return false
        }
        return true
    }

    internal class CountingFileRequestBody(
        private val file: File,
        private val contentType: MediaType,
        private val onBytesWritten: (Long, Long) -> Unit
    ) : RequestBody() {
        override fun contentType(): MediaType = contentType
        override fun contentLength(): Long = file.length()
        override fun writeTo(sink: BufferedSink) {
            val total = file.length().coerceAtLeast(1L)
            val buffer = ByteArray(16 * 1024)
            var uploaded = 0L
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    sink.write(buffer, 0, read)
                    uploaded += read
                    onBytesWritten(uploaded, total)
                }
            }
        }
    }

    companion object {
        private const val TAG = "ImageKitMediaUploader"

        private fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .build()
        }

        fun resolveUri(uriString: String): Uri {
            return if (uriString.startsWith("/")) {
                Uri.fromFile(File(uriString))
            } else {
                Uri.parse(uriString)
            }
        }

        /**
         * Validates that a picked video is at most 30 MB and at most 60 seconds long.
         * Returns an error message if invalid, or null if valid.
         */
        fun validateVideoLimits(context: Context, uri: Uri): String? {
            val sizeBytes = resolveFileSizeBytes(context, uri)
            if (sizeBytes > MAX_VIDEO_BYTES) {
                return "Video must be under 60 sec and 30 MB"
            }
            val durationMs = extractVideoDurationMs(context, uri)
            if (durationMs > MAX_VIDEO_DURATION_MS) {
                return "Video must be under 60 sec and 30 MB"
            }
            return null
        }

        fun resolveFileSizeBytes(context: Context, uri: Uri): Long {
            return try {
                when (uri.scheme) {
                    "file" -> uri.path?.let { File(it).length() } ?: 0L
                    null -> File(uri.toString()).length()
                    else -> context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
                }
            } catch (_: Exception) {
                0L
            }
        }

        fun extractVideoDurationMs(context: Context, uri: Uri): Long {
            val retriever = MediaMetadataRetriever()
            return try {
                if (uri.scheme == "content") {
                    retriever.setDataSource(context, uri)
                } else {
                    val path = if (uri.scheme == "file") uri.path ?: uri.toString() else uri.toString()
                    retriever.setDataSource(path)
                }
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
            } catch (_: Exception) {
                0L
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {}
            }
        }

        /**
         * Compresses an image to fit within 1280x1280 at JPEG quality 80.
         */
        fun compressImageToJpeg(context: Context, sourceUri: Uri): File {
            val tempOutput = File(context.cacheDir, "upload_${UUID.randomUUID()}.jpg")

            fun openStream() = when (sourceUri.scheme) {
                "file" -> sourceUri.path?.let { File(it).inputStream() }
                null -> File(sourceUri.toString()).inputStream()
                else -> context.contentResolver.openInputStream(sourceUri)
            }

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openStream()?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }

            val srcWidth = boundsOpts.outWidth
            val srcHeight = boundsOpts.outHeight
            if (srcWidth <= 0 || srcHeight <= 0) {
                openStream()?.use { input ->
                    FileOutputStream(tempOutput).use { output -> input.copyTo(output) }
                }
                return tempOutput
            }

            var inSampleSize = 1
            while ((srcWidth / inSampleSize) > MAX_IMAGE_DIMENSION * 2 ||
                (srcHeight / inSampleSize) > MAX_IMAGE_DIMENSION * 2
            ) {
                inSampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
            val decoded = openStream()?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
                ?: run {
                    openStream()?.use { input ->
                        FileOutputStream(tempOutput).use { output -> input.copyTo(output) }
                    }
                    return tempOutput
                }

            val finalBitmap = try {
                val width = decoded.width
                val height = decoded.height
                val maxSide = maxOf(width, height)
                if (maxSide > MAX_IMAGE_DIMENSION) {
                    val scale = MAX_IMAGE_DIMENSION.toFloat() / maxSide.toFloat()
                    val targetW = (width * scale).toInt().coerceAtLeast(1)
                    val targetH = (height * scale).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also { scaled ->
                        if (scaled !== decoded) decoded.recycle()
                    }
                } else {
                    decoded
                }
            } catch (_: Exception) {
                decoded
            }

            try {
                FileOutputStream(tempOutput).use { out ->
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, IMAGE_JPEG_QUALITY, out)
                }
            } finally {
                if (!finalBitmap.isRecycled) {
                    finalBitmap.recycle()
                }
            }
            return tempOutput
        }

        private fun buildUploadFileName(
            context: Context,
            sourceUri: Uri,
            prefix: String,
            extension: String
        ): String {
            val existingSegment = sourceUri.lastPathSegment?.lowercase().orEmpty()
            val existingMatch = Regex("^${prefix}_[0-9a-f]{16}").find(existingSegment)
            if (existingMatch != null) {
                return "${existingMatch.value}.$extension"
            }
            val sha16 = computeUriSha256Hex(context, sourceUri)?.take(16)
            return if (!sha16.isNullOrBlank()) {
                "${prefix}_${sha16}.$extension"
            } else {
                "${prefix}_${UUID.randomUUID()}.$extension"
            }
        }

        private fun computeUriSha256Hex(context: Context, sourceUri: Uri): String? {
            return try {
                val stream = when (sourceUri.scheme) {
                    "file" -> sourceUri.path?.let { File(it).inputStream() }
                    null -> File(sourceUri.toString()).inputStream()
                    else -> context.contentResolver.openInputStream(sourceUri)
                } ?: return null
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(8192)
                stream.use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        digest.update(buffer, 0, read)
                    }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            } catch (_: Exception) {
                null
            }
        }

        private fun detectVideoExtension(context: Context, uri: Uri): String {
            val mime = try {
                context.contentResolver.getType(uri).orEmpty().lowercase()
            } catch (_: Exception) {
                ""
            }
            val pathExt = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
            return when {
                mime.contains("webm") || pathExt == "webm" -> "webm"
                mime.contains("quicktime") || pathExt == "mov" -> "mov"
                mime.contains("matroska") || pathExt == "mkv" -> "mkv"
                else -> "mp4"
            }
        }
    }
}
