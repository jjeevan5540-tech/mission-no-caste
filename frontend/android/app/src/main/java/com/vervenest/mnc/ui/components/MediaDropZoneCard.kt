package com.vervenest.mnc.ui.components

import android.app.Activity
import android.content.ClipDescription
import android.content.Context
import android.content.ContextWrapper
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import com.vervenest.mnc.data.AdminOperationType
import com.vervenest.mnc.data.AdminPublishingCoordinator
import com.vervenest.mnc.data.MediaUploadUtils
import com.vervenest.mnc.data.MAX_VIDEO_BYTES
import com.vervenest.mnc.data.MAX_VIDEO_DURATION_MS
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MediaPersistResult(
    val uriString: String,
    val sha256: String = "",
    val sizeBytes: Long = 0L,
    val mimeType: String = "",
    val durationFormatted: String = "",
    val isValid: Boolean = false,
    val errorMessage: String? = null
)

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

fun getDisplayFileName(context: Context, uri: Uri, fallback: String): String {
    if (uri.scheme == "file") {
        return uri.lastPathSegment ?: fallback
    }
    return try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            } ?: uri.lastPathSegment ?: fallback
    } catch (_: Exception) {
        uri.lastPathSegment ?: fallback
    }
}

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${(bytes / 1024.0).toInt().coerceAtLeast(1)} KB"
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

/**
 * Persists a picked or dropped image/video URI into app-private storage with a deterministic
 * SHA-256 content-addressed filename so duplicate posters/videos resolve identically and survive
 * beyond transient Photo Picker URI permissions.
 */
suspend fun persistMediaToAppStorage(
    context: Context,
    uri: Uri,
    prefix: String,
    defaultExt: String
): MediaPersistResult = withContext(Dispatchers.IO) {
    if (uri.scheme == "http" || uri.scheme == "https") {
        return@withContext MediaPersistResult(
            uriString = uri.toString(),
            isValid = true
        )
    }

    val opType = when (prefix) {
        "poster" -> AdminOperationType.ADD_POSTER
        "video" -> AdminOperationType.ADD_VIDEO
        else -> AdminOperationType.ADD_IMAGE
    }

    val acquired = AdminPublishingCoordinator.tryAcquire(opType)
    if (!acquired) {
        return@withContext MediaPersistResult(
            uriString = "",
            mimeType = "",
            isValid = false,
            errorMessage = "Another Add or Publish operation is active. Please wait."
        )
    }

    val mediaDir = File(context.filesDir, "composer_media").apply { mkdirs() }
    val tempFile = File(mediaDir, "tmp_${prefix}_${System.nanoTime()}")

    try {
        val mime = try {
            context.contentResolver.getType(uri).orEmpty()
        } catch (_: Exception) {
            ""
        }
        val pathExt = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val ext = when {
            mime.contains("png") || pathExt == "png" -> "png"
            mime.contains("webp") || pathExt == "webp" -> "webp"
            mime.contains("gif") || pathExt == "gif" -> "gif"
            mime.contains("jpeg") || mime.contains("jpg") || pathExt == "jpg" || pathExt == "jpeg" -> "jpg"
            mime.contains("mp4") || pathExt == "mp4" -> "mp4"
            mime.contains("webm") || pathExt == "webm" -> "webm"
            mime.contains("quicktime") || mime.contains("mov") || pathExt == "mov" -> "mov"
            mime.contains("x-matroska") || mime.contains("mkv") || pathExt == "mkv" -> "mkv"
            else -> defaultExt
        }

        val inputStream = when (uri.scheme) {
            "file" -> {
                val path = uri.path
                if (path.isNullOrBlank()) null else FileInputStream(File(path))
            }
            null -> {
                val raw = uri.toString()
                if (raw.startsWith("/")) FileInputStream(File(raw)) else null
            }
            else -> context.contentResolver.openInputStream(uri)
        } ?: return@withContext MediaPersistResult(
            uriString = "",
            mimeType = mime,
            isValid = false,
            errorMessage = "Unable to read the selected file."
        )

        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
        val buffer = ByteArray(65536)

        inputStream.use { input ->
            FileOutputStream(tempFile).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    totalBytes += read
                }
            }
        }

        if (totalBytes <= 0L) {
            tempFile.delete()
            return@withContext MediaPersistResult(
                uriString = "",
                mimeType = mime,
                isValid = false,
                errorMessage = "Selected file is empty (0 bytes)."
            )
        }

        var durationFormatted = ""
        if (prefix == "video") {
            if (totalBytes > MAX_VIDEO_BYTES) {
                tempFile.delete()
                val mb = MAX_VIDEO_BYTES / (1024 * 1024)
                return@withContext MediaPersistResult(
                    uriString = "",
                    mimeType = mime,
                    isValid = false,
                    errorMessage = "Video file size exceeds $mb MB limit."
                )
            }
            val durationMs = MediaUploadUtils.extractVideoDurationMs(context, Uri.fromFile(tempFile))
            if (durationMs > MAX_VIDEO_DURATION_MS) {
                tempFile.delete()
                val mins = MAX_VIDEO_DURATION_MS / 60_000L
                return@withContext MediaPersistResult(
                    uriString = "",
                    mimeType = mime,
                    isValid = false,
                    errorMessage = "Video duration exceeds $mins minutes limit."
                )
            }
            if (durationMs > 0L) {
                val totalSec = (durationMs / 1000L).toInt()
                val min = totalSec / 60
                val sec = totalSec % 60
                durationFormatted = String.format(Locale.US, "%02d:%02d", min, sec)
            }
        }

        val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
        val targetFile = File(mediaDir, "${prefix}_${shaHex.take(16)}.$ext")
        if (targetFile.exists() && targetFile.length() == totalBytes) {
            tempFile.delete()
        } else {
            if (targetFile.exists()) targetFile.delete()
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
        }

        MediaPersistResult(
            uriString = Uri.fromFile(targetFile).toString(),
            sha256 = shaHex,
            sizeBytes = totalBytes,
            mimeType = mime,
            durationFormatted = durationFormatted,
            isValid = true
        )
    } catch (e: Exception) {
        tempFile.delete()
        MediaPersistResult(
            uriString = "",
            isValid = false,
            errorMessage = e.localizedMessage ?: "Failed to upload selected file."
        )
    } finally {
        AdminPublishingCoordinator.release(opType)
    }
}

suspend fun persistUriToAppStorage(
    context: Context,
    uri: Uri,
    prefix: String,
    defaultExt: String
): String {
    val result = persistMediaToAppStorage(context, uri, prefix, defaultExt)
    return if (result.isValid && result.uriString.isNotBlank()) result.uriString else uri.toString()
}

suspend fun extractVideoDurationFormatted(context: Context, videoUriString: String): String =
    withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            if (videoUriString.startsWith("content://")) {
                retriever.setDataSource(context, Uri.parse(videoUriString))
            } else {
                val path = if (videoUriString.startsWith("file://")) {
                    Uri.parse(videoUriString).path ?: videoUriString
                } else {
                    videoUriString
                }
                retriever.setDataSource(path)
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            if (durationMs > 0L) {
                val totalSeconds = (durationMs / 1000L).toInt()
                val minutes = totalSeconds / 60
                val seconds = totalSeconds % 60
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {}
        }
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaDropZoneCard(
    label: String,
    buttonText: String,
    hintText: String,
    icon: ImageVector,
    acceptedMimePrefix: String, // "image/" or "video/"
    selectedUri: String,
    selectedFileName: String,
    selectedBadgeText: String,
    isImagePreview: Boolean,
    pickerButtonTestTag: String,
    dropZoneTestTag: String,
    onPickClick: () -> Unit,
    onUriDropped: (Uri, String, MediaPersistResult) -> Unit,
    onClearClick: () -> Unit,
    modifier: Modifier = Modifier,
    isProcessing: Boolean = false,
    errorMessage: String? = null,
    onProcessingChange: (Boolean) -> Unit = {},
    onDropError: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()
    var isDragOver by remember { mutableStateOf(false) }

    val borderColor by animateColorAsState(
        targetValue = when {
            !errorMessage.isNullOrBlank() -> MaterialTheme.colorScheme.error
            isDragOver -> MaterialTheme.colorScheme.primary
            selectedUri.isNotBlank() -> MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
            else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
        },
        label = "dropZoneBorder"
    )
    val containerColor by animateColorAsState(
        targetValue = when {
            !errorMessage.isNullOrBlank() -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.2f)
            isDragOver -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
            selectedUri.isNotBlank() -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)
        },
        label = "dropZoneContainer"
    )

    val dragAndDropCallback = remember(acceptedMimePrefix, context, activity) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) {
                isDragOver = true
            }

            override fun onExited(event: DragAndDropEvent) {
                isDragOver = false
            }

            override fun onEnded(event: DragAndDropEvent) {
                isDragOver = false
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                isDragOver = false
                val androidEvent = event.toAndroidDragEvent()
                val clipData = androidEvent.clipData ?: return false
                if (clipData.itemCount == 0) return false

                val item = clipData.getItemAt(0)
                val droppedUri = item.uri ?: item.text?.toString()?.trim()?.let { text ->
                    if (text.startsWith("http://") || text.startsWith("https://") ||
                        text.startsWith("content://") || text.startsWith("file://")
                    ) {
                        Uri.parse(text)
                    } else null
                } ?: return false

                val dragPermissions = try {
                    activity?.requestDragAndDropPermissions(androidEvent)
                } catch (_: Exception) {
                    null
                }

                val mime = try {
                    context.contentResolver.getType(droppedUri)
                } catch (_: Exception) {
                    null
                }

                val isAcceptable = mime == null ||
                    mime.startsWith(acceptedMimePrefix, ignoreCase = true) ||
                    mime == "application/octet-stream" ||
                    droppedUri.scheme == "http" ||
                    droppedUri.scheme == "https"

                if (!isAcceptable) {
                    dragPermissions?.release()
                    onDropError("Unsupported file type (${mime.orEmpty()}).")
                    return false
                }

                val fileName = getDisplayFileName(
                    context,
                    droppedUri,
                    if (isImagePreview) "Dropped poster" else "Dropped video"
                )
                val defaultExt = if (isImagePreview) "jpg" else "mp4"
                val prefix = if (isImagePreview) "poster" else "video"

                onProcessingChange(true)
                scope.launch {
                    try {
                        val result = persistMediaToAppStorage(context, droppedUri, prefix, defaultExt)
                        if (result.isValid && result.uriString.isNotBlank()) {
                            onUriDropped(Uri.parse(result.uriString), fileName, result)
                        } else {
                            onDropError(result.errorMessage ?: "Unable to upload dropped file.")
                        }
                    } finally {
                        onProcessingChange(false)
                        dragPermissions?.release()
                    }
                }
                return true
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(containerColor)
            .drawBehind {
                val stroke = Stroke(
                    width = if (isDragOver) 2.5.dp.toPx() else 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
                )
                drawRoundRect(
                    color = borderColor,
                    cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                    style = stroke
                )
            }
            .dragAndDropTarget(
                shouldStartDragAndDrop = { event ->
                    val mimes = event.mimeTypes()
                    mimes.any {
                        it.startsWith(acceptedMimePrefix, ignoreCase = true) ||
                            it == ClipDescription.MIMETYPE_TEXT_URILIST ||
                            it == ClipDescription.MIMETYPE_TEXT_PLAIN ||
                            it == "*/*" ||
                            it == "application/octet-stream"
                    }
                },
                target = dragAndDropCallback
            )
            .padding(12.dp)
            .testTag(dropZoneTestTag)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    )
                    Text(
                        text = when {
                            isProcessing -> "Uploading & verifying file..."
                            isDragOver -> "Drop file here to attach"
                            else -> hintText
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = if (isDragOver || isProcessing) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            fontSize = 11.sp
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            FilledTonalButton(
                onClick = onPickClick,
                enabled = !isProcessing,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(pickerButtonTestTag),
                shape = RoundedCornerShape(10.dp)
            ) {
                if (isProcessing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.UploadFile,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isProcessing) "Uploading..." else buttonText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (!errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = MaterialTheme.colorScheme.error
                    )
                )
            }
        }

        if (selectedUri.isNotBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isImagePreview) {
                        SubcomposeAsyncImage(
                            model = selectedUri,
                            contentDescription = "Selected poster preview",
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop,
                            loading = {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                }
                            },
                            error = {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .background(MaterialTheme.colorScheme.errorContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.BrokenImage,
                                        contentDescription = "Invalid poster image",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedFileName.ifBlank { "Attached media" },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (selectedBadgeText.isNotBlank()) {
                            Text(
                                text = selectedBadgeText,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = MaterialTheme.colorScheme.primary,
                                    fontSize = 11.sp
                                )
                            )
                        }
                    }

                    IconButton(
                        onClick = onClearClick,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Remove $label",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
