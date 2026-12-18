package com.vervenest.mnc.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

const val MAX_VIDEO_BYTES: Long = 100_000_000L
const val MAX_VIDEO_DURATION_MS: Long = 600_000L

interface MediaUploader {
    suspend fun uploadImage(
        localUriString: String,
        onProgress: (Float) -> Unit = {}
    ): Result<String>

    suspend fun uploadPoster(
        localUriString: String,
        onProgress: (Float) -> Unit = {}
    ): Result<String>

    suspend fun uploadVideo(
        localUriString: String,
        onProgress: (Float) -> Unit = {}
    ): Result<String>
}

object MediaUploadUtils {
    private const val TAG = "MediaUploadUtils"

    fun resolveMediaUrl(rawUrl: String, activeBaseUrl: String = "https://missionocaste.vervenest.in"): String {
        val clean = rawUrl.trim()
        if (clean.isBlank()) return ""
        val activeBase = activeBaseUrl.trim().trimEnd('/')
        return if (clean.startsWith("/")) {
            "$activeBase$clean"
        } else if (clean.contains("/api/")) {
            val apiIndex = clean.indexOf("/api/")
            "$activeBase${clean.substring(apiIndex)}"
        } else {
            clean
        }
    }

    fun resolveUri(rawUriOrPath: String): Uri {
        val trimmed = rawUriOrPath.trim()
        return if (trimmed.startsWith("content://") || trimmed.startsWith("file://")) {
            Uri.parse(trimmed)
        } else {
            Uri.fromFile(File(trimmed))
        }
    }

    fun compressImageToJpeg(
        context: Context,
        imageUri: Uri,
        maxBytes: Long = 4_500_000L,
        maxDimensionPx: Int = 1920
    ): ByteArray {
        val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(imageUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOptions)
        } ?: throw IllegalArgumentException("Cannot open image stream from URI: $imageUri")

        val origW = boundsOptions.outWidth
        val origH = boundsOptions.outHeight
        if (origW <= 0 || origH <= 0) {
            throw IllegalArgumentException("Invalid image dimensions.")
        }

        var sampleSize = 1
        while ((origW / sampleSize) > maxDimensionPx || (origH / sampleSize) > maxDimensionPx) {
            sampleSize *= 2
        }

        val scaledOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val decodedBitmap = try {
            context.contentResolver.openInputStream(imageUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, scaledOptions)
            }
        } catch (e: OutOfMemoryError) {
            System.gc()
            val emergencyOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize * 2
            }
            context.contentResolver.openInputStream(imageUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, emergencyOptions)
            }
        } ?: throw IllegalStateException("Failed to decode image bitmap")

        try {
            var quality = 88
            val stream = ByteArrayOutputStream()
            decodedBitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
            var resultBytes = stream.toByteArray()

            while (resultBytes.size > maxBytes && quality > 30) {
                quality -= 10
                stream.reset()
                decodedBitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
                resultBytes = stream.toByteArray()
            }
            return resultBytes
        } finally {
            decodedBitmap.recycle()
        }
    }

    fun validateVideoLimits(
        context: Context,
        videoUri: Uri,
        maxBytes: Long = 100_000_000L,
        maxDurationMs: Long = 600_000L
    ): String? {
        val fileSize = try {
            context.contentResolver.openAssetFileDescriptor(videoUri, "r")?.use { it.length } ?: -1L
        } catch (_: Exception) {
            -1L
        }

        if (fileSize > maxBytes) {
            val mb = maxBytes / (1024 * 1024)
            return "Video size exceeds $mb MB limit."
        }

        val durationMs = extractVideoDurationMs(context, videoUri)
        if (durationMs > maxDurationMs) {
            val minutes = maxDurationMs / 60_000L
            return "Video duration exceeds $minutes minutes limit."
        }

        return null
    }

    fun extractVideoDurationMs(context: Context, videoUri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            if (videoUri.scheme == "content") {
                retriever.setDataSource(context, videoUri)
            } else {
                retriever.setDataSource(videoUri.path)
            }
            val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            durStr?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            Log.w(TAG, "Failed to extract video duration: ${e.message}")
            0L
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {}
        }
    }

    class CountingFileRequestBody(
        private val file: File,
        private val contentType: MediaType?,
        private val onProgress: (bytesWritten: Long, totalBytes: Long) -> Unit
    ) : RequestBody() {
        override fun contentType(): MediaType? = contentType

        override fun contentLength(): Long = file.length()

        override fun writeTo(sink: BufferedSink) {
            val total = contentLength()
            var uploaded = 0L
            val buffer = ByteArray(65536)
            var lastReportedMs = 0L
            file.inputStream().use { inputStream ->
                var read: Int
                while (inputStream.read(buffer).also { read = it } != -1) {
                    sink.write(buffer, 0, read)
                    uploaded += read
                    val now = System.currentTimeMillis()
                    if (now - lastReportedMs >= 100L || uploaded == total) {
                        lastReportedMs = now
                        onProgress(uploaded, total)
                    }
                }
                sink.flush()
            }
        }
    }
}
