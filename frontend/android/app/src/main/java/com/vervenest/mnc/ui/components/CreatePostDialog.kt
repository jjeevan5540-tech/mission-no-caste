package com.vervenest.mnc.ui.components

import android.annotation.SuppressLint
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vervenest.mnc.data.ComposerDraftManager
import com.vervenest.mnc.data.DuplicateMatch
import com.vervenest.mnc.data.DuplicatePostChecker
import com.vervenest.mnc.data.PostEntity
import com.vervenest.mnc.data.UserSessionEntity
import com.vervenest.mnc.ui.theme.BrandBluePrimary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MAX_CONTENT_CHARS = 1000

@SuppressLint("UnusedBoxWithConstraintsScope")
@Composable
fun CreatePostDialog(
    userSession: UserSessionEntity? = null,
    existingPosts: List<PostEntity> = emptyList(),
    isPublishing: Boolean = false,
    isAdminOperationLocked: Boolean = false,
    uploadProgress: Float? = null,
    publishError: String? = null,
    onDismiss: () -> Unit,
    onSubmitPost: (
        title: String,
        content: String,
        category: String,
        imageUrl: String,
        videoUrl: String,
        duration: String,
        allowDuplicate: Boolean
    ) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val initialDraft = remember { ComposerDraftManager.getDraft(context) }
    var title by remember { mutableStateOf(initialDraft.title) }
    var content by remember { mutableStateOf(initialDraft.content) }
    var category by remember { mutableStateOf(initialDraft.category) }
    var imageUrl by remember { mutableStateOf(initialDraft.imageUrl) }
    var imageFileName by remember { mutableStateOf(if (initialDraft.imageUrl.isNotBlank()) "Saved Image" else "") }
    var imageSizeLabel by remember { mutableStateOf("") }
    var isProcessingImage by remember { mutableStateOf(false) }
    var imageError by remember { mutableStateOf<String?>(null) }

    var videoUrl by remember { mutableStateOf(initialDraft.videoUrl) }
    var videoFileName by remember { mutableStateOf(if (initialDraft.videoUrl.isNotBlank()) "Saved Video" else "") }
    var videoDuration by remember { mutableStateOf(initialDraft.videoDuration) }
    var videoSizeLabel by remember { mutableStateOf("") }
    var isProcessingVideo by remember { mutableStateOf(false) }
    var videoError by remember { mutableStateOf<String?>(null) }

    var allowDuplicateOverride by remember { mutableStateOf(false) }

    LaunchedEffect(title, content, category, imageUrl, videoUrl, videoDuration) {
        allowDuplicateOverride = false
        if (title.isNotBlank() || content.isNotBlank() || imageUrl.isNotBlank() || videoUrl.isNotBlank()) {
            ComposerDraftManager.saveDraft(
                context = context,
                title = title,
                content = content,
                category = category,
                imageUrl = imageUrl,
                videoUrl = videoUrl,
                videoDuration = videoDuration
            )
        }
    }

    val categories = remember {
        listOf(
            "General",
            "Update",
            "Story",
            "Photo",
            "Video"
        )
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            val pickedName = getDisplayFileName(context, uri, "Selected poster")
            imageError = null
            isProcessingImage = true
            scope.launch {
                val result = persistMediaToAppStorage(
                    context = context,
                    uri = uri,
                    prefix = "poster",
                    defaultExt = "jpg"
                )
                isProcessingImage = false
                if (result.isValid && result.uriString.isNotBlank()) {
                    imageUrl = result.uriString
                    imageFileName = pickedName
                    imageSizeLabel = formatFileSize(result.sizeBytes)
                    imageError = null
                } else {
                    imageUrl = ""
                    imageFileName = ""
                    imageSizeLabel = ""
                    imageError = result.errorMessage ?: "Unable to upload selected poster."
                }
            }
        }
    }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            val pickedName = getDisplayFileName(context, uri, "Selected video")
            videoError = null
            isProcessingVideo = true
            scope.launch {
                val result = persistMediaToAppStorage(
                    context = context,
                    uri = uri,
                    prefix = "video",
                    defaultExt = "mp4"
                )
                if (result.isValid && result.uriString.isNotBlank()) {
                    videoUrl = result.uriString
                    videoFileName = pickedName
                    videoSizeLabel = formatFileSize(result.sizeBytes)
                    videoDuration = result.durationFormatted.ifBlank { extractVideoDurationFormatted(context, result.uriString) }
                    videoError = null
                } else {
                    videoUrl = ""
                    videoFileName = ""
                    videoSizeLabel = ""
                    videoDuration = ""
                    videoError = result.errorMessage ?: "Unable to upload selected video."
                }
                isProcessingVideo = false
            }
        }
    }

    val duplicateMatch = remember(title, content, imageUrl, videoUrl, existingPosts) {
        DuplicatePostChecker.check(
            title = title,
            content = content,
            imageUrl = imageUrl,
            videoUrl = videoUrl,
            existingPosts = existingPosts
        )
    }

    val hasAnyContent = title.isNotBlank() || content.isNotBlank() || imageUrl.isNotBlank() || videoUrl.isNotBlank()
    val isUploadingMedia = isProcessingImage || isProcessingVideo
    val isBlockedByDuplicate = duplicateMatch.isDuplicate && !allowDuplicateOverride
    val canPublish = hasAnyContent && !isUploadingMedia && !isPublishing && !isAdminOperationLocked && !isBlockedByDuplicate

    val previewPost = remember(title, content, category, imageUrl, videoUrl, videoDuration, userSession) {
        val isVideo = videoUrl.isNotBlank()
        PostEntity(
            id = -1L,
            type = if (isVideo) "VIDEO" else "POST",
            authorName = userSession?.userName?.takeIf { it.isNotBlank() } ?: "Community",
            authorTitle = if (isVideo) "Video Contributor" else "Community Voice",
            timeAgo = "Just now",
            title = title.trim(),
            content = content,
            imageUrl = imageUrl,
            videoUrl = videoUrl,
            videoDuration = videoDuration,
            videoTagline = if (isVideo) "$category • Live Video" else "",
            category = category,
            likesCount = 0,
            commentsCount = 0
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BackHandler { onDismiss() }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            contentAlignment = Alignment.Center
        ) {
            val isWideLayout = maxWidth >= 600.dp

            Surface(
                shape = if (isWideLayout) RoundedCornerShape(24.dp) else RoundedCornerShape(0.dp),
                color = MaterialTheme.colorScheme.background,
                tonalElevation = 6.dp,
                modifier = Modifier
                    .then(
                        if (isWideLayout) {
                            Modifier
                                .fillMaxSize()
                                .padding(16.dp)
                                .widthIn(max = 1140.dp)
                        } else {
                            Modifier.fillMaxSize()
                        }
                    )
                    .testTag("create_post_dialog")
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Composer Top Bar
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 2.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = onDismiss,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("close_create_post_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Close composer"
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Column {
                                    Text(
                                        text = "New Post",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 18.sp
                                        )
                                    )
                                    Text(
                                        text = "Compose and preview live",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    )
                                }
                            }

                            Button(
                                onClick = {
                                    if (canPublish) {
                                        onSubmitPost(
                                            title.trim(),
                                            content.trim(),
                                            category,
                                            imageUrl,
                                            videoUrl,
                                            videoDuration,
                                            allowDuplicateOverride || duplicateMatch.isDuplicate
                                        )
                                    }
                                },
                                enabled = canPublish,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("publish_post_button"),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = BrandBluePrimary,
                                    contentColor = Color.White
                                )
                            ) {
                                Text(
                                    text = when {
                                        isPublishing && uploadProgress != null && uploadProgress < 1f ->
                                            "Uploading ${(uploadProgress * 100).toInt()}%"
                                        isPublishing -> "Publishing..."
                                        isUploadingMedia -> "Preparing..."
                                        else -> "Publish"
                                    },
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    if (isPublishing) {
                        if (uploadProgress != null && uploadProgress in 0f..1f) {
                            LinearProgressIndicator(
                                progress = { uploadProgress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("publish_progress_indicator"),
                                color = BrandBluePrimary
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("publish_progress_indicator"),
                                color = BrandBluePrimary
                            )
                        }
                    }

                    if (!publishError.isNullOrBlank()) {
                        androidx.compose.foundation.layout.Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            PublishSyncErrorBanner(publishError)
                        }
                    }

                    if (isWideLayout) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                DuplicateWarningBanner(
                                    duplicateMatch = duplicateMatch,
                                    allowDuplicateOverride = allowDuplicateOverride,
                                    onToggleAllowDuplicate = { allowDuplicateOverride = !allowDuplicateOverride }
                                )

                                ComposerFormFields(
                                    content = content,
                                    onContentChange = { newText ->
                                        content = if (newText.length <= MAX_CONTENT_CHARS) {
                                            newText
                                        } else {
                                            newText.take(MAX_CONTENT_CHARS)
                                        }
                                    },
                                    title = title,
                                    onTitleChange = { title = it },
                                    category = category,
                                    categories = categories,
                                    onCategorySelected = { category = it },
                                    imageUrl = imageUrl,
                                    imageFileName = imageFileName,
                                    imageSizeLabel = imageSizeLabel,
                                    isProcessingImage = isProcessingImage,
                                    imageError = imageError,
                                    onPickImageClick = {
                                        imagePickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                    onImageProcessingChange = { isProcessingImage = it },
                                    onImageDropError = { err -> imageError = err },
                                    onImageDropped = { uri, name, result ->
                                        imageUrl = uri.toString()
                                        imageFileName = name
                                        imageSizeLabel = formatFileSize(result.sizeBytes)
                                        imageError = null
                                    },
                                    onClearImage = {
                                        imageUrl = ""
                                        imageFileName = ""
                                        imageSizeLabel = ""
                                        imageError = null
                                    },
                                    videoUrl = videoUrl,
                                    videoFileName = videoFileName,
                                    videoDuration = videoDuration,
                                    videoSizeLabel = videoSizeLabel,
                                    isProcessingVideo = isProcessingVideo,
                                    videoError = videoError,
                                    onPickVideoClick = {
                                        videoPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                        )
                                    },
                                    onVideoProcessingChange = { isProcessingVideo = it },
                                    onVideoDropError = { err -> videoError = err },
                                    onVideoDropped = { uri, name, result ->
                                        val uriStr = uri.toString()
                                        videoUrl = uriStr
                                        videoFileName = name
                                        videoSizeLabel = formatFileSize(result.sizeBytes)
                                        videoError = null
                                        scope.launch {
                                            videoDuration = extractVideoDurationFormatted(context, uriStr)
                                        }
                                    },
                                    onClearVideo = {
                                        videoUrl = ""
                                        videoFileName = ""
                                        videoDuration = ""
                                        videoSizeLabel = ""
                                        videoError = null
                                    }
                                )
                            }

                            VerticalDivider(
                                modifier = Modifier.fillMaxHeight(),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                LivePreviewPanel(
                                    previewPost = previewPost,
                                    isDuplicateFlagged = isBlockedByDuplicate
                                )
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            DuplicateWarningBanner(
                                duplicateMatch = duplicateMatch,
                                allowDuplicateOverride = allowDuplicateOverride,
                                onToggleAllowDuplicate = { allowDuplicateOverride = !allowDuplicateOverride }
                            )

                            ComposerFormFields(
                                content = content,
                                onContentChange = { newText ->
                                    content = if (newText.length <= MAX_CONTENT_CHARS) {
                                        newText
                                    } else {
                                        newText.take(MAX_CONTENT_CHARS)
                                    }
                                },
                                title = title,
                                onTitleChange = { title = it },
                                category = category,
                                categories = categories,
                                onCategorySelected = { category = it },
                                imageUrl = imageUrl,
                                imageFileName = imageFileName,
                                imageSizeLabel = imageSizeLabel,
                                isProcessingImage = isProcessingImage,
                                imageError = imageError,
                                onPickImageClick = {
                                    imagePickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onImageProcessingChange = { isProcessingImage = it },
                                onImageDropError = { err -> imageError = err },
                                onImageDropped = { uri, name, result ->
                                    imageUrl = uri.toString()
                                    imageFileName = name
                                    imageSizeLabel = formatFileSize(result.sizeBytes)
                                    imageError = null
                                },
                                onClearImage = {
                                    imageUrl = ""
                                    imageFileName = ""
                                    imageSizeLabel = ""
                                    imageError = null
                                },
                                videoUrl = videoUrl,
                                videoFileName = videoFileName,
                                videoDuration = videoDuration,
                                videoSizeLabel = videoSizeLabel,
                                isProcessingVideo = isProcessingVideo,
                                videoError = videoError,
                                onPickVideoClick = {
                                    videoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                    )
                                },
                                onVideoProcessingChange = { isProcessingVideo = it },
                                onVideoDropError = { err -> videoError = err },
                                onVideoDropped = { uri, name, result ->
                                    val uriStr = uri.toString()
                                    videoUrl = uriStr
                                    videoFileName = name
                                    videoSizeLabel = formatFileSize(result.sizeBytes)
                                    videoError = null
                                    if (result.durationFormatted.isNotBlank()) {
                                        videoDuration = result.durationFormatted
                                    } else {
                                        scope.launch {
                                            videoDuration = extractVideoDurationFormatted(context, uriStr)
                                        }
                                    }
                                },
                                onClearVideo = {
                                    videoUrl = ""
                                    videoFileName = ""
                                    videoDuration = ""
                                    videoSizeLabel = ""
                                    videoError = null
                                }
                            )

                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                            )

                            LivePreviewPanel(
                                previewPost = previewPost,
                                isDuplicateFlagged = isBlockedByDuplicate
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PublishSyncErrorBanner(errorMessage: String = "") {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFFFEE2E2),
        border = BorderStroke(1.dp, Color(0xFFDC2626)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("publish_sync_error_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.WarningAmber,
                contentDescription = null,
                tint = Color(0xFFB91C1C),
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Unable to publish post",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF991B1B)
                    )
                )
                Text(
                    text = errorMessage.ifBlank { "Please check your connection and try again." },
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = Color(0xFF7F1D1D)
                    )
                )
            }
        }
    }
}

@Composable
private fun DuplicateWarningBanner(
    duplicateMatch: DuplicateMatch,
    allowDuplicateOverride: Boolean,
    onToggleAllowDuplicate: () -> Unit
) {
    AnimatedVisibility(visible = duplicateMatch.isDuplicate) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (allowDuplicateOverride) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
            } else {
                Color(0xFFFEF3C7)
            },
            border = BorderStroke(
                width = 1.dp,
                color = if (allowDuplicateOverride) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    Color(0xFFD97706)
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("duplicate_post_warning")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.WarningAmber,
                        contentDescription = null,
                        tint = if (allowDuplicateOverride) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            Color(0xFFB45309)
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (allowDuplicateOverride) {
                                "Duplicate override enabled"
                            } else {
                                "Duplicate check triggered"
                            },
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold,
                                color = if (allowDuplicateOverride) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    Color(0xFF92400E)
                                }
                            )
                        )
                        Text(
                            text = duplicateMatch.reason,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = if (allowDuplicateOverride) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    Color(0xFF78350F)
                                }
                            )
                        )
                    }
                }

                OutlinedButton(
                    onClick = onToggleAllowDuplicate,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("allow_duplicate_button")
                ) {
                    Text(
                        text = if (allowDuplicateOverride) {
                            "Keep Duplicate Blocked"
                        } else {
                            "Post Duplicate Anyway"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun ComposerFormFields(
    content: String,
    onContentChange: (String) -> Unit,
    title: String,
    onTitleChange: (String) -> Unit,
    category: String,
    categories: List<String>,
    onCategorySelected: (String) -> Unit,
    imageUrl: String,
    imageFileName: String,
    imageSizeLabel: String,
    isProcessingImage: Boolean,
    imageError: String?,
    onPickImageClick: () -> Unit,
    onImageProcessingChange: (Boolean) -> Unit,
    onImageDropError: (String) -> Unit,
    onImageDropped: (Uri, String, MediaPersistResult) -> Unit,
    onClearImage: () -> Unit,
    videoUrl: String,
    videoFileName: String,
    videoDuration: String,
    videoSizeLabel: String,
    isProcessingVideo: Boolean,
    videoError: String?,
    onPickVideoClick: () -> Unit,
    onVideoProcessingChange: (Boolean) -> Unit,
    onVideoDropError: (String) -> Unit,
    onVideoDropped: (Uri, String, MediaPersistResult) -> Unit,
    onClearVideo: () -> Unit
) {
    val isAtLimit = content.length >= MAX_CONTENT_CHARS
    val isNearLimit = content.length >= 900

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Content with 1000-character counter
        OutlinedTextField(
            value = content,
            onValueChange = onContentChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("composer_content_input"),
            label = { Text("Content") },
            placeholder = { Text("Write your post content here...") },
            minLines = 5,
            maxLines = 9,
            shape = RoundedCornerShape(14.dp),
            supportingText = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isAtLimit) "Maximum 1000 characters reached" else "Share your story or message",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = if (isAtLimit) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    )
                    Text(
                        text = "${content.length} / $MAX_CONTENT_CHARS",
                        modifier = Modifier.testTag("composer_char_counter"),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            color = when {
                                isAtLimit -> MaterialTheme.colorScheme.error
                                isNearLimit -> Color(0xFFD97706)
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    )
                }
            }
        )

        // Image / poster picker & drag-and-drop
        val posterBadge = listOfNotNull(
            imageSizeLabel.takeIf { it.isNotBlank() },
            if (imageUrl.isNotBlank()) "Poster ready in preview" else null
        ).joinToString(" • ")

        MediaDropZoneCard(
            label = "Image / poster",
            buttonText = if (imageUrl.isBlank()) "Pick image" else "Change",
            hintText = "Pick an image file or drag one in",
            icon = Icons.Default.Image,
            acceptedMimePrefix = "image/",
            selectedUri = imageUrl,
            selectedFileName = imageFileName,
            selectedBadgeText = posterBadge,
            isImagePreview = true,
            isProcessing = isProcessingImage,
            errorMessage = imageError,
            pickerButtonTestTag = "pick_image_button",
            dropZoneTestTag = "image_drop_zone",
            onPickClick = onPickImageClick,
            onProcessingChange = onImageProcessingChange,
            onDropError = onImageDropError,
            onUriDropped = onImageDropped,
            onClearClick = onClearImage
        )

        // Video picker & drag-and-drop
        val videoBadge = listOfNotNull(
            videoSizeLabel.takeIf { it.isNotBlank() },
            if (videoDuration.isNotBlank()) "Duration $videoDuration" else null,
            if (videoUrl.isNotBlank()) "Plays live" else null
        ).joinToString(" • ")

        MediaDropZoneCard(
            label = "Video",
            buttonText = if (videoUrl.isBlank()) "Pick video" else "Change",
            hintText = "Pick a video file or drag one in",
            icon = Icons.Default.Videocam,
            acceptedMimePrefix = "video/",
            selectedUri = videoUrl,
            selectedFileName = videoFileName,
            selectedBadgeText = videoBadge,
            isImagePreview = false,
            isProcessing = isProcessingVideo,
            errorMessage = videoError,
            pickerButtonTestTag = "pick_video_button",
            dropZoneTestTag = "video_drop_zone",
            onPickClick = onPickVideoClick,
            onProcessingChange = onVideoProcessingChange,
            onDropError = onVideoDropError,
            onUriDropped = onVideoDropped,
            onClearClick = onClearVideo
        )

        // Optional Headline
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("create_post_title_input"),
            label = { Text("Headline (optional)") },
            placeholder = { Text("Add an optional title...") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp)
        )

        // Category Selector
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Topic",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(categories) { item ->
                    FilterChip(
                        selected = category == item,
                        onClick = { onCategorySelected(item) },
                        label = {
                            Text(
                                text = item,
                                fontSize = 12.sp,
                                fontWeight = if (category == item) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun LivePreviewPanel(
    previewPost: PostEntity,
    isDuplicateFlagged: Boolean = false
) {
    var justUpdated by remember { mutableStateOf(false) }

    LaunchedEffect(
        previewPost.title,
        previewPost.content,
        previewPost.imageUrl,
        previewPost.videoUrl,
        previewPost.category
    ) {
        if (previewPost.title.isNotEmpty() ||
            previewPost.content.isNotEmpty() ||
            previewPost.imageUrl.isNotEmpty() ||
            previewPost.videoUrl.isNotEmpty()
        ) {
            justUpdated = true
            delay(350)
            justUpdated = false
        }
    }

    val previewBorderColor by animateColorAsState(
        targetValue = when {
            isDuplicateFlagged -> Color(0xFFD97706).copy(alpha = 0.85f)
            justUpdated -> Color(0xFF16A34A).copy(alpha = 0.75f)
            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        },
        animationSpec = tween(durationMillis = 250),
        label = "previewBorder"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("composer_live_preview_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.PlayCircleOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Live preview",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                )
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isDuplicateFlagged) {
                    Color(0xFFFEF3C7)
                } else {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    LivePulseDot(
                        color = if (isDuplicateFlagged) Color(0xFFD97706) else Color(0xFF16A34A),
                        dotSize = 6.dp
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = when {
                            isDuplicateFlagged -> "DUPLICATE"
                            justUpdated -> "UPDATING LIVE"
                            else -> "LIVE PREVIEW"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isDuplicateFlagged) {
                                Color(0xFF92400E)
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            }
                        )
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.5.dp, previewBorderColor),
            color = Color.Transparent
        ) {
            PostCard(
                post = previewPost,
                autoPlayVideo = true,
                isPreview = true,
                onCardClick = {},
                onCommentClick = {},
                onLikeClick = {}
            )
        }
    }
}
