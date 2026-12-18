package com.vervenest.mnc.ui.components

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import com.vervenest.mnc.data.CommentEntity
import com.vervenest.mnc.data.MediaUploadUtils
import com.vervenest.mnc.data.PostEntity
import com.vervenest.mnc.data.UserSessionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val LEGACY_PLACEHOLDER_TITLES = setOf("Community Update", "Community Video")
private val LEGACY_PLACEHOLDER_DESCRIPTIONS = setOf(
    "Shared a community update",
    "Shared a community video"
)

internal fun resolvePostCardTitle(post: PostEntity): String {
    val raw = post.title.trim()
    return if (raw.isBlank() || LEGACY_PLACEHOLDER_TITLES.any { it.equals(raw, ignoreCase = true) }) {
        ""
    } else {
        raw
    }
}

internal fun resolvePostCardDescription(post: PostEntity): String {
    val raw = post.content.trim()
    return if (raw.isBlank() || LEGACY_PLACEHOLDER_DESCRIPTIONS.any { it.equals(raw, ignoreCase = true) }) {
        ""
    } else {
        raw
    }
}

@Composable
fun PostCard(
    post: PostEntity,
    comments: List<CommentEntity> = emptyList(),
    userSession: UserSessionEntity? = null,
    onCardClick: () -> Unit,
    onCommentClick: () -> Unit,
    onLikeClick: () -> Unit,
    modifier: Modifier = Modifier,
    onReplyToComment: (CommentEntity) -> Unit = {},
    onSubmitCommentOrReply: (String, CommentEntity?) -> Unit = { _, _ -> },
    onShareClick: () -> Unit = {},
    showDeleteAction: Boolean = false,
    onDeleteClick: () -> Unit = {},
    autoPlayVideo: Boolean = false,
    isPreview: Boolean = false,
    nowMillis: Long = System.currentTimeMillis()
) {
    val hasVideo = post.videoUrl.isNotBlank() || post.type == "VIDEO"
    val hasImage = post.imageUrl.isNotBlank()
    val displayTitle = remember(post.title) { resolvePostCardTitle(post) }
    val displayDescription = remember(post.content) { resolvePostCardDescription(post) }
    var isDescriptionOverflowing by remember(post.id, displayDescription) { mutableStateOf(false) }
    val context = LocalContext.current

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .then(if (isPreview) Modifier else Modifier.clickable { onCardClick() })
            .testTag(if (isPreview) "composer_live_preview_card" else "post_card_${post.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            // 1. Title (bold, directly below card top)
            if (displayTitle.isNotBlank()) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        lineHeight = 23.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(if (isPreview) "preview_post_title" else "post_title_${post.id}")
                )
            }

            // 2. Description (always max 2 lines with ellipsis; overflow-measured Read more opens Story detail)
            if (displayDescription.isNotBlank()) {
                if (displayTitle.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                }
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = displayDescription,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp,
                            lineHeight = 20.sp
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { textLayoutResult ->
                            isDescriptionOverflowing = textLayoutResult.hasVisualOverflow ||
                                (textLayoutResult.lineCount > 0 &&
                                    textLayoutResult.isLineEllipsized(textLayoutResult.lineCount - 1))
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(if (isPreview) "preview_post_description" else "post_description_${post.id}")
                    )

                    if (isDescriptionOverflowing) {
                        Text(
                            text = "Read more",
                            style = MaterialTheme.typography.labelLarge.copy(
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            ),
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .then(if (isPreview) Modifier else Modifier.clickable { onCardClick() })
                                .padding(vertical = 4.dp, horizontal = 2.dp)
                                .testTag(if (isPreview) "preview_read_more_button" else "read_more_button_${post.id}")
                        )
                    }
                }
            }

            val hasTopText = displayTitle.isNotBlank() || displayDescription.isNotBlank()

            // 3. Image / Poster
            if (hasImage) {
                if (hasTopText) {
                    Spacer(modifier = Modifier.height(10.dp))
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .testTag(if (isPreview) "preview_poster_image" else "post_poster_image_${post.id}")
                ) {
                    val resolvedImageUrl = remember(post.imageUrl) { MediaUploadUtils.resolveMediaUrl(post.imageUrl) }
                    SubcomposeAsyncImage(
                        model = resolvedImageUrl,
                        contentDescription = post.title.ifBlank { "Post poster image" },
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        loading = {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    strokeWidth = 2.5.dp
                                )
                            }
                        },
                        error = {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.BrokenImage,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(32.dp)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Unable to load poster image",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                )
                            }
                        }
                    )
                }
            }

            // Video Player / On-Demand Preview
            if (hasVideo) {
                if (hasTopText || hasImage) {
                    Spacer(modifier = Modifier.height(10.dp))
                }
                val effectiveVideoUrl = post.videoUrl.ifEmpty { "https://www.youtube.com/embed/S_8qM8QOn_0" }
                var isPlayerActive by remember(effectiveVideoUrl) { mutableStateOf(false) }

                if (autoPlayVideo || isPlayerActive) {
                    RealTimeVideoPlayer(
                        videoUrl = effectiveVideoUrl,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp)
                    )
                } else {
                    val isLocalVideo = isLocalOrDirectVideo(effectiveVideoUrl)
                    val localFrameBitmap by produceState<Bitmap?>(
                        initialValue = null,
                        key1 = effectiveVideoUrl,
                        key2 = isLocalVideo
                    ) {
                        if (isLocalVideo && !isTestEnvironment) {
                            value = withContext(Dispatchers.IO) {
                                val retriever = MediaMetadataRetriever()
                                try {
                                    if (effectiveVideoUrl.startsWith("content://")) {
                                        retriever.setDataSource(context, Uri.parse(effectiveVideoUrl))
                                    } else if (effectiveVideoUrl.startsWith("http://") || effectiveVideoUrl.startsWith("https://")) {
                                        retriever.setDataSource(effectiveVideoUrl, emptyMap())
                                    } else {
                                        val path = if (effectiveVideoUrl.startsWith("file://")) {
                                            Uri.parse(effectiveVideoUrl).path ?: effectiveVideoUrl
                                        } else {
                                            effectiveVideoUrl
                                        }
                                        retriever.setDataSource(path)
                                    }
                                    retriever.getFrameAtTime(0)
                                } catch (_: Exception) {
                                    null
                                } finally {
                                    try {
                                        retriever.release()
                                    } catch (_: Exception) {}
                                }
                            }
                        }
                    }

                    val videoId = when {
                        effectiveVideoUrl.contains("v=") -> effectiveVideoUrl.substringAfter("v=").substringBefore("&")
                        effectiveVideoUrl.contains("youtu.be/") -> effectiveVideoUrl.substringAfter("youtu.be/").substringBefore("?")
                        effectiveVideoUrl.contains("/embed/") -> effectiveVideoUrl.substringAfter("/embed/").substringBefore("?")
                        else -> "S_8qM8QOn_0"
                    }
                    val youtubeThumbnailUrl = "https://img.youtube.com/vi/$videoId/hqdefault.jpg"

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black)
                            .clickable { isPlayerActive = true }
                            .testTag("video_preview_${post.id}"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isLocalVideo) {
                            if (localFrameBitmap != null) {
                                Image(
                                    bitmap = localFrameBitmap!!.asImageBitmap(),
                                    contentDescription = post.title.ifBlank { "Video preview" },
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.linearGradient(
                                                colors = listOf(Color(0xFF0F172A), Color(0xFF1E293B))
                                            )
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Videocam,
                                        contentDescription = null,
                                        tint = Color.White.copy(alpha = 0.25f),
                                        modifier = Modifier.size(64.dp)
                                    )
                                }
                            }
                        } else {
                            AsyncImage(
                                model = youtubeThumbnailUrl,
                                contentDescription = post.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }

                        // Subtle dark gradient overlay
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            Color.Black.copy(alpha = 0.5f)
                                        )
                                    )
                                )
                        )

                        // Center Play Button
                        Surface(
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.65f),
                            modifier = Modifier.size(52.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = "Play Video",
                                    tint = Color.White,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                        }

                        // Top Left Social Topic / Live Badge
                        val isLiveTagged = isPreview ||
                            post.timeAgo == "Live Feed" ||
                            post.videoTagline.contains("Live", ignoreCase = true)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.78f))
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            if (isLiveTagged) {
                                LivePulseDot(
                                    color = Color(0xFFEF4444),
                                    dotSize = 6.dp
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                            }
                            Text(
                                text = if (post.videoTagline.isNotBlank()) post.videoTagline else "Live Video",
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Bottom Duration Pill
                        if (post.videoDuration.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color.Black.copy(alpha = 0.75f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = post.videoDuration,
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Action Row: Like, Comments, Share (and Admin Delete when unlocked)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val heartColor by animateColorAsState(
                        targetValue = if (post.isLiked) Color(0xFFE53935) else MaterialTheme.colorScheme.onSurfaceVariant,
                        label = "heartColor"
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (post.isLiked) Color(0xFFE53935).copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .then(if (isPreview) Modifier else Modifier.clickable { onLikeClick() })
                            .testTag(if (isPreview) "preview_like_button" else "like_button_${post.id}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = if (post.isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Like",
                                tint = heartColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            AnimatedContent(
                                targetState = post.likesCount,
                                label = "likesCountAnim"
                            ) { count ->
                                Text(
                                    text = "$count",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = heartColor
                                )
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .then(if (isPreview) Modifier else Modifier.clickable { onCommentClick() })
                            .testTag(if (isPreview) "preview_comment_button" else "comment_button_${post.id}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ChatBubbleOutline,
                                contentDescription = "Comments",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Comments (${comments.size.coerceAtLeast(post.commentsCount)})",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .then(if (isPreview) Modifier else Modifier.clickable { onShareClick() })
                            .testTag(if (isPreview) "preview_share_button" else "share_button_${post.id}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "Share post",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (post.sharesCount > 0) "Share (${post.sharesCount})" else "Share",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (showDeleteAction && !isPreview) {
                    IconButton(
                        onClick = onDeleteClick,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("delete_post_button_${post.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Delete post",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview(showBackground = true)
@Composable
fun PostCardPreview() {
    com.vervenest.mnc.ui.theme.MyApplicationTheme {
        PostCard(
            post = PostEntity(
                id = 1L,
                type = "POST",
                authorName = "Mission Leader",
                authorTitle = "Community Organizer",
                timeAgo = "10 mins ago",
                title = "Mission No Caste Equality Rally",
                content = "Stand together for human equality, dignity, and unity across communities.",
                category = "General",
                likesCount = 24,
                commentsCount = 5,
                sharesCount = 3
            ),
            onCardClick = {},
            onLikeClick = {},
            onCommentClick = {},
            onShareClick = {}
        )
    }
}
