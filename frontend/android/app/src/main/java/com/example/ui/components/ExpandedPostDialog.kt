package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VolumeMute
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.CommentEntity
import com.example.data.PostEntity
import com.example.data.UserSessionEntity
import com.example.ui.theme.BrandAmberSecondary
import com.example.ui.theme.BrandBluePrimary
import com.example.ui.theme.BrandTealTertiary
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpandedPostDialog(
    post: PostEntity,
    comments: List<CommentEntity>,
    userSession: UserSessionEntity?,
    initialTab: Int = 0,
    onClose: () -> Unit,
    onLikeClick: () -> Unit,
    onCommentPromptClick: () -> Unit,
    onInlineCommentSubmit: (String, CommentEntity?) -> Unit,
    replyingToComment: CommentEntity? = null,
    onStartReply: (CommentEntity) -> Unit = {},
    onCancelReply: () -> Unit = {},
    onShareClick: () -> Unit = {},
    showDeleteAction: Boolean = false,
    onDeleteClick: () -> Unit = {},
    isAdminLoggedIn: Boolean = showDeleteAction,
    onDeleteCommentClick: (CommentEntity) -> Unit = {},
    onToggleCommentLike: (CommentEntity) -> Unit = {},
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    onOpenOuterSheet: () -> Unit = {}
) {
    BackHandler { onClose() }

    val liveNow by rememberLiveClockMillis()
    val displayTitle = remember(post.title) { resolvePostCardTitle(post) }
    val displayDescription = remember(post.content) { resolvePostCardDescription(post) }
    val canCommentDirectly = isAdminLoggedIn || userSession?.isSessionRegistered == true
    val activeCommenterName = remember(userSession, isAdminLoggedIn) {
        when {
            userSession?.isSessionRegistered == true && userSession.userName.isNotBlank() -> userSession.userName
            isAdminLoggedIn -> "Jeevan"
            else -> ""
        }
    }
    var isVideoPlaying by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var videoProgress by remember { mutableFloatStateOf(0.35f) }
    var inlineCommentText by remember { mutableStateOf("") }
    var activeInlineReplyCommentId by remember { mutableStateOf<Long?>(null) }
    var inlineReplyText by remember { mutableStateOf("") }

    // Track liked comment IDs for Instagram-like real-time comment liking
    var likedCommentIds by remember { mutableStateOf(setOf<Long>()) }

    // Structure root comments and threaded replies
    val rootComments = remember(comments) {
        val parentIds = comments.map { it.id }.toSet()
        comments.filter { it.parentCommentId == null || !parentIds.contains(it.parentCommentId) }
    }
    val repliesMap = remember(comments) {
        comments.filter { it.parentCommentId != null }.groupBy { it.parentCommentId!! }
    }

    // Simulated subtle video playback advance
    LaunchedEffect(isVideoPlaying) {
        while (isVideoPlaying) {
            delay(500)
            videoProgress = (videoProgress + 0.02f).let { if (it > 1f) 0f else it }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("expanded_post_dialog")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top App Bar
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier.testTag("close_expanded_post_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (post.type == "VIDEO") "Video Stream" else "Story",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (showDeleteAction) {
                            IconButton(
                                onClick = onDeleteClick,
                                modifier = Modifier.testTag("expanded_delete_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "Delete post",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        IconButton(
                            onClick = onShareClick,
                            modifier = Modifier.testTag("expanded_share_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = "Share post",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onLikeClick,
                            modifier = Modifier.testTag("expanded_like_button")
                        ) {
                            Icon(
                                imageVector = if (post.isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Like",
                                tint = if (post.isLiked) Color(0xFFE53935) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Single unified scroll view containing Story + Instagram-style Comments with Pull-to-Refresh
            val detailPullState = rememberPullToRefreshState()
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                state = detailPullState,
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = detailPullState,
                        isRefreshing = isRefreshing,
                        containerColor = MaterialTheme.colorScheme.surface,
                        color = BrandBluePrimary,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .testTag("expanded_pull_to_refresh_indicator")
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("expanded_pull_to_refresh")
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("story_and_comments_scroll_view")
                ) {
                // Real-Time Video Player Interface if Video Post
                if (post.videoUrl.isNotBlank() || post.type == "VIDEO") {
                    item {
                        RealTimeVideoPlayer(
                            videoUrl = post.videoUrl.ifEmpty { "https://www.youtube.com/embed/S_8qM8QOn_0" },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(250.dp)
                        )
                    }
                }

                // Image / Poster if present
                if (post.imageUrl.isNotBlank()) {
                    item {
                        AsyncImage(
                            model = post.imageUrl,
                            contentDescription = displayTitle.ifBlank { "Post image" },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(240.dp)
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .testTag("expanded_post_image"),
                            contentScale = ContentScale.Crop
                        )
                    }
                }

                // Story Content Body
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        // Posted relative timestamp
                        Text(
                            text = "Posted ${formatRelativeTime(post.timestamp, liveNow, post.timeAgo)}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp
                            ),
                            modifier = Modifier.testTag("expanded_post_time")
                        )

                        // Full Title (from post's actual title field; hidden if empty)
                        if (displayTitle.isNotBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = displayTitle,
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    lineHeight = 26.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                modifier = Modifier.testTag("expanded_post_title")
                            )
                        }

                        // Full Description (no line limit; hidden if empty)
                        if (displayDescription.isNotBlank()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = displayDescription,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 15.sp,
                                    lineHeight = 23.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                modifier = Modifier.testTag("expanded_post_description")
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // Stats bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceAround,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "❤️ ${post.likesCount} Supports",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                            Text(
                                text = "💬 ${comments.size.coerceAtLeast(post.commentsCount)} Comments",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                        }
                    }
                }

                // Instagram-Style Comments Header
                item {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Comments (${comments.size})",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.testTag("expanded_comments_header")
                        )

                        // Simple "Add Comment" button only if user needs to enter details (hidden for verified citizens & Admin)
                        if (!canCommentDirectly) {
                            Button(
                                onClick = onCommentPromptClick,
                                shape = RoundedCornerShape(20.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = BrandBluePrimary,
                                    contentColor = Color.White
                                ),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("add_comment_header_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Add Comment", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // Instagram-Style Real-time Comments List
                if (comments.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(36.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    imageVector = Icons.Default.ChatBubbleOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.size(40.dp)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "No comments yet.\nBe the first to add a comment!",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 13.sp
                                    ),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    items(rootComments, key = { it.id }) { rootComment ->
                        val replies = repliesMap[rootComment.id] ?: emptyList()
                        InstagramCommentItem(
                            comment = rootComment,
                            replies = replies,
                            canCommentDirectly = canCommentDirectly,
                            showDeleteAction = isAdminLoggedIn,
                            onDeleteCommentClick = onDeleteCommentClick,
                            nowMillis = liveNow,
                            likedCommentIds = likedCommentIds,
                            onToggleCommentLike = { targetCommentId ->
                                likedCommentIds = if (likedCommentIds.contains(targetCommentId)) {
                                    likedCommentIds - targetCommentId
                                } else {
                                    likedCommentIds + targetCommentId
                                }
                                val commentObj = comments.firstOrNull { it.id == targetCommentId }
                                if (commentObj != null) {
                                    onToggleCommentLike(commentObj)
                                }
                            },
                            activeInlineReplyCommentId = activeInlineReplyCommentId,
                            inlineReplyText = inlineReplyText,
                            onInlineReplyTextChange = { inlineReplyText = it },
                            onReplyClick = { target ->
                                if (!canCommentDirectly) {
                                    onStartReply(target)
                                } else {
                                    onStartReply(target)
                                    activeInlineReplyCommentId = target.id
                                    inlineReplyText = ""
                                }
                            },
                            onCancelInlineReply = {
                                activeInlineReplyCommentId = null
                                inlineReplyText = ""
                                onCancelReply()
                            },
                            onSubmitInlineReply = { target, text ->
                                onInlineCommentSubmit(text, target)
                                activeInlineReplyCommentId = null
                                inlineReplyText = ""
                                onCancelReply()
                            }
                        )
                    }
                }

                // Bottom spacer for scroll clearance
                item {
                    Spacer(modifier = Modifier.height(24.dp))
                }
                }
            }

            // Instagram-Style Sticky Bottom Input Bar
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Replying Banner if active
                    if (replyingToComment != null && canCommentDirectly) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f))
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Reply,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Replying to @${replyingToComment.authorName}",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                )
                            }
                            IconButton(
                                onClick = {
                                    onCancelReply()
                                    activeInlineReplyCommentId = null
                                },
                                modifier = Modifier.size(22.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Cancel reply",
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }

                    // Instagram Input Field Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // User Avatar
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(BrandBluePrimary),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = (activeCommenterName.take(1).uppercase().ifBlank { "A" }),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp
                            )
                        }

                        Spacer(modifier = Modifier.width(10.dp))

                        if (canCommentDirectly) {
                            // Registered citizen or Admin direct input
                            OutlinedTextField(
                                value = inlineCommentText,
                                onValueChange = { inlineCommentText = it },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("inline_comment_input"),
                                placeholder = {
                                    Text(
                                        if (replyingToComment != null) "Reply to @${replyingToComment.authorName}..."
                                        else "Add a comment as $activeCommenterName...",
                                        fontSize = 13.sp
                                    )
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(24.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                                    unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                                )
                            )

                            Spacer(modifier = Modifier.width(8.dp))

                            TextButton(
                                onClick = {
                                    if (inlineCommentText.isNotBlank()) {
                                        onInlineCommentSubmit(inlineCommentText, replyingToComment)
                                        inlineCommentText = ""
                                        onCancelReply()
                                        activeInlineReplyCommentId = null
                                    }
                                },
                                enabled = inlineCommentText.isNotBlank(),
                                modifier = Modifier.testTag("inline_comment_send_button")
                            ) {
                                Text(
                                    text = "Post",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = if (inlineCommentText.isNotBlank()) BrandBluePrimary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                )
                            }
                        } else {
                            // Non-registered user "Add Comment" bar
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                    .clickable { onCommentPromptClick() }
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = "Add a comment...",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 13.sp
                                    )
                                )
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            TextButton(
                                onClick = onCommentPromptClick,
                                modifier = Modifier.testTag("add_comment_post_button")
                            ) {
                                Text(
                                    text = "Post",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = BrandBluePrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun InstagramCommentItem(
    comment: CommentEntity,
    replies: List<CommentEntity>,
    canCommentDirectly: Boolean,
    showDeleteAction: Boolean,
    onDeleteCommentClick: (CommentEntity) -> Unit,
    nowMillis: Long,
    likedCommentIds: Set<Long>,
    onToggleCommentLike: (Long) -> Unit,
    activeInlineReplyCommentId: Long?,
    inlineReplyText: String,
    onInlineReplyTextChange: (String) -> Unit,
    onReplyClick: (CommentEntity) -> Unit,
    onCancelInlineReply: () -> Unit,
    onSubmitInlineReply: (CommentEntity, String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        // Main Root Comment (Instagram Style)
        SingleInstagramCommentRow(
            comment = comment,
            isReply = false,
            nowMillis = nowMillis,
            isLiked = likedCommentIds.contains(comment.id),
            showDeleteAction = showDeleteAction,
            onDeleteClick = { onDeleteCommentClick(comment) },
            onToggleLike = { onToggleCommentLike(comment.id) },
            onReplyClick = { onReplyClick(comment) }
        )

        // Inline Reply composer if active
        if (activeInlineReplyCommentId == comment.id && canCommentDirectly) {
            Spacer(modifier = Modifier.height(6.dp))
            InlineReplyComposer(
                replyToAuthorName = comment.authorName,
                replyText = inlineReplyText,
                onReplyTextChange = onInlineReplyTextChange,
                onCancel = onCancelInlineReply,
                onSubmit = { onSubmitInlineReply(comment, inlineReplyText) }
            )
        }

        // Threaded Replies (Indented under root comment)
        if (replies.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 38.dp)
            ) {
                replies.forEach { reply ->
                    SingleInstagramCommentRow(
                        comment = reply,
                        isReply = true,
                        nowMillis = nowMillis,
                        isLiked = likedCommentIds.contains(reply.id),
                        showDeleteAction = showDeleteAction,
                        onDeleteClick = { onDeleteCommentClick(reply) },
                        onToggleLike = { onToggleCommentLike(reply.id) },
                        onReplyClick = { onReplyClick(reply) }
                    )

                    if (activeInlineReplyCommentId == reply.id && canCommentDirectly) {
                        Spacer(modifier = Modifier.height(6.dp))
                        InlineReplyComposer(
                            replyToAuthorName = reply.authorName,
                            replyText = inlineReplyText,
                            onReplyTextChange = onInlineReplyTextChange,
                            onCancel = onCancelInlineReply,
                            onSubmit = { onSubmitInlineReply(reply, inlineReplyText) }
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
internal fun SingleInstagramCommentRow(
    comment: CommentEntity,
    isReply: Boolean,
    nowMillis: Long,
    isLiked: Boolean,
    showDeleteAction: Boolean,
    onDeleteClick: () -> Unit,
    onToggleLike: () -> Unit,
    onReplyClick: () -> Unit
) {
    val heartColor by animateColorAsState(
        targetValue = if (isLiked) Color(0xFFE53935) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        label = "commentHeartColor"
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        // User Avatar Circle
        Box(
            modifier = Modifier
                .size(if (isReply) 28.dp else 34.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        colors = if (isReply) {
                            listOf(BrandAmberSecondary, Color(0xFFE65100))
                        } else {
                            listOf(BrandBluePrimary, BrandTealTertiary)
                        }
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = comment.authorName.take(1).uppercase(),
                color = Color.White,
                fontSize = if (isReply) 11.sp else 13.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        // Comment content + Username + Actions
        Column(modifier = Modifier.weight(1f)) {
            // Instagram format: username + comment text together
            val annotatedComment = buildAnnotatedString {
                withStyle(
                    style = SpanStyle(
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    append(comment.authorName)
                }
                append(" ")

                if (!comment.replyToAuthorName.isNullOrBlank()) {
                    withStyle(
                        style = SpanStyle(
                            fontWeight = FontWeight.SemiBold,
                            color = BrandBluePrimary
                        )
                    ) {
                        append("@${comment.replyToAuthorName} ")
                    }
                }

                append(comment.commentText)
            }

            Text(
                text = annotatedComment,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            )

            Spacer(modifier = Modifier.height(4.dp))

            // Subrow: Time ago, likes count, Reply button
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = formatRelativeTime(comment.timestamp, nowMillis, comment.timeAgo),
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                )

                val effectiveLikes = comment.likesCount + if (isLiked) 1 else 0
                if (effectiveLikes > 0) {
                    Text(
                        text = "$effectiveLikes like${if (effectiveLikes > 1) "s" else ""}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        )
                    )
                }

                Text(
                    text = "Reply",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    ),
                    modifier = Modifier
                        .clickable { onReplyClick() }
                        .testTag("reply_button_${comment.id}")
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (showDeleteAction) {
                IconButton(
                    onClick = onDeleteClick,
                    modifier = Modifier
                        .size(32.dp)
                        .testTag("delete_comment_button_${comment.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Delete comment",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // Like Heart Icon Button (Instagram style)
            IconButton(
                onClick = onToggleLike,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = "Like comment",
                    tint = heartColor,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
internal fun InlineReplyComposer(
    replyToAuthorName: String,
    replyText: String,
    onReplyTextChange: (String) -> Unit,
    onCancel: () -> Unit,
    onSubmit: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp)
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Replying to @$replyToAuthorName",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                )
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.size(20.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Cancel",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = replyText,
                    onValueChange = onReplyTextChange,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("inline_reply_input"),
                    placeholder = { Text("Write your reply...", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                    )
                )

                Spacer(modifier = Modifier.width(6.dp))

                IconButton(
                    onClick = {
                        if (replyText.isNotBlank()) onSubmit()
                    },
                    enabled = replyText.isNotBlank(),
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (replyText.isNotBlank()) BrandBluePrimary else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .testTag("submit_reply_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send reply",
                        tint = if (replyText.isNotBlank()) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}
