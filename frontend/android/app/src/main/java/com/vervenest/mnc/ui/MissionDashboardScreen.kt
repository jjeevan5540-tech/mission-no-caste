package com.vervenest.mnc.ui

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vervenest.mnc.ui.components.AdminLoginDialog
import com.vervenest.mnc.ui.components.CommentVerificationDialog
import com.vervenest.mnc.ui.components.CreatePostDialog
import com.vervenest.mnc.ui.components.ExpandedPostDialog
import com.vervenest.mnc.ui.components.LivePulseDot
import com.vervenest.mnc.ui.components.PostCard
import com.vervenest.mnc.ui.components.TopMissionBar
import com.vervenest.mnc.ui.components.rememberLiveClockMillis
import com.vervenest.mnc.ui.theme.BrandBluePrimary
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MissionDashboardScreen(
    viewModel: MissionViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val liveNow by rememberLiveClockMillis()

    val posts by viewModel.filteredPosts.collectAsStateWithLifecycle()
    val allPosts by viewModel.allPosts.collectAsStateWithLifecycle()
    val userSession by viewModel.userSession.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val newLiveItemsCount by viewModel.newLiveItemsCount.collectAsStateWithLifecycle()

    val expandedPost by viewModel.expandedPost.collectAsStateWithLifecycle()
    val currentComments by viewModel.currentComments.collectAsStateWithLifecycle()
    val commentsByPost by viewModel.commentsByPost.collectAsStateWithLifecycle()

    val showVerificationDialog by viewModel.showVerificationDialog.collectAsStateWithLifecycle()
    val showCreatePostDialog by viewModel.showCreatePostDialog.collectAsStateWithLifecycle()
    val isPublishingPost by viewModel.isPublishingPost.collectAsStateWithLifecycle()
    val isAdminOperationLocked by viewModel.isAdminOperationLocked.collectAsStateWithLifecycle()
    val uploadProgress by viewModel.uploadProgress.collectAsStateWithLifecycle()
    val publishError by viewModel.publishError.collectAsStateWithLifecycle()

    val isAdminLoggedIn by viewModel.isAdminLoggedIn.collectAsStateWithLifecycle()
    val showAdminLoginDialog by viewModel.showAdminLoginDialog.collectAsStateWithLifecycle()
    val adminInputName by viewModel.adminInputName.collectAsStateWithLifecycle()
    val adminInputPassword by viewModel.adminInputPassword.collectAsStateWithLifecycle()
    val adminLoginError by viewModel.adminLoginError.collectAsStateWithLifecycle()
    val postPendingDelete by viewModel.postPendingDelete.collectAsStateWithLifecycle()
    val isDeletingPost by viewModel.isDeletingPost.collectAsStateWithLifecycle()
    val commentPendingDelete by viewModel.commentPendingDelete.collectAsStateWithLifecycle()
    val isDeletingComment by viewModel.isDeletingComment.collectAsStateWithLifecycle()

    val inputName by viewModel.inputName.collectAsStateWithLifecycle()
    val inputPhone by viewModel.inputPhone.collectAsStateWithLifecycle()
    val nameError by viewModel.nameError.collectAsStateWithLifecycle()
    val phoneError by viewModel.phoneError.collectAsStateWithLifecycle()

    val replyingToComment by viewModel.replyingToComment.collectAsStateWithLifecycle()

    // Collect snackbar messages without blocking the collector while a snackbar is visible
    LaunchedEffect(Unit) {
        viewModel.userMessage.collect { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            launch {
                snackbarHostState.showSnackbar(message)
            }
        }
    }

    val triggerPostShare: (com.vervenest.mnc.data.PostEntity) -> Unit = { targetPost ->
        viewModel.onShareClicked(targetPost) { shareTitle, shareText ->
            try {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, shareTitle)
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }
                val chooser = Intent.createChooser(sendIntent, "Share Post").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            } catch (_: Exception) {
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            topBar = {
                TopMissionBar(
                    userSession = userSession,
                    searchQuery = searchQuery,
                    onSearchChange = { viewModel.setSearch(it) },
                    onResetSessionClick = { viewModel.resetSession() },
                    isAdminLoggedIn = isAdminLoggedIn,
                    onAdminClick = { viewModel.openAdminLoginDialog() }
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
            floatingActionButton = {
                if (isAdminLoggedIn) {
                    FloatingActionButton(
                        onClick = { viewModel.openCreatePost() },
                        containerColor = BrandBluePrimary,
                        contentColor = Color.White,
                        modifier = Modifier.testTag("create_post_fab")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "Create post"
                        )
                    }
                }
            }
        ) { innerPadding ->
            val pullToRefreshState = rememberPullToRefreshState()
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = { viewModel.refreshFeed(showFeedbackToast = true) },
                state = pullToRefreshState,
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = pullToRefreshState,
                        isRefreshing = isRefreshing,
                        containerColor = MaterialTheme.colorScheme.surface,
                        color = BrandBluePrimary,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .testTag("pull_to_refresh_indicator")
                    )
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .testTag("dashboard_pull_to_refresh")
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("dashboard_feed_list"),
                    contentPadding = PaddingValues(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                // Empty state when feed is clean or search has no matches
                if (posts.isEmpty()) {
                    item {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 20.dp)
                                .testTag("empty_feed_card"),
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        ) {
                            Column(
                                modifier = Modifier.padding(32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = if (searchQuery.isNotBlank()) Icons.Default.SearchOff else Icons.Default.PostAdd,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(48.dp)
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = if (searchQuery.isNotBlank()) "No matching posts" else "Ready for new content",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = if (searchQuery.isNotBlank()) {
                                        "Try a different search keyword."
                                    } else if (isAdminLoggedIn) {
                                        "Tap + to add a post with text, an image poster, or a video."
                                    } else {
                                        "No posts yet. Pull down to refresh."
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    textAlign = TextAlign.Center
                                )
                                if (searchQuery.isBlank() && isAdminLoggedIn) {
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Button(
                                        onClick = { viewModel.openCreatePost() },
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = BrandBluePrimary,
                                            contentColor = Color.White
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("empty_state_create_post_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Create Post",
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Post & Video Cards
                    items(posts, key = { it.id }) { post ->
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 16.dp)
                                .animateItem()
                        ) {
                            val postComments = commentsByPost[post.id] ?: emptyList()
                            PostCard(
                                post = post,
                                comments = postComments,
                                userSession = userSession,
                                nowMillis = liveNow,
                                onCardClick = { viewModel.onPostClicked(post) },
                                onCommentClick = { viewModel.onPostClicked(post) },
                                onLikeClick = { viewModel.toggleLike(post) },
                                onShareClick = { triggerPostShare(post) },
                                showDeleteAction = isAdminLoggedIn,
                                onDeleteClick = { viewModel.requestDeletePost(post) },
                                onReplyToComment = { comment -> viewModel.startReply(comment) },
                                onSubmitCommentOrReply = { text, targetComment ->
                                    viewModel.submitCommentOrReplyForPost(post.id, text, targetComment)
                                }
                            )
                        }
                    }
                }

                // Bottom Spacing for FAB clearance
                item {
                    Spacer(modifier = Modifier.height(84.dp))
                }
            }

                // Floating real-time new updates pill
                AnimatedVisibility(
                    visible = newLiveItemsCount > 0,
                    enter = slideInVertically { -it } + fadeIn(),
                    exit = slideOutVertically { -it } + fadeOut(),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = BrandBluePrimary,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .clickable {
                                viewModel.dismissNewLiveItemsBanner()
                                coroutineScope.launch {
                                    listState.animateScrollToItem(0)
                                }
                            }
                            .testTag("new_live_updates_pill")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            LivePulseDot(
                                color = Color(0xFF4ADE80),
                                dotSize = 6.dp
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Default.ArrowUpward,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "$newLiveItemsCount new live update${if (newLiveItemsCount > 1) "s" else ""}",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
        }
    }

        // Full Expanded Post / Video Screen with Story and Comments
        if (expandedPost != null) {
            ExpandedPostDialog(
                post = expandedPost!!,
                comments = currentComments,
                userSession = userSession,
                replyingToComment = replyingToComment,
                onClose = { viewModel.closeExpandedPost() },
                onLikeClick = { viewModel.toggleLike(expandedPost!!) },
                onShareClick = { triggerPostShare(expandedPost!!) },
                showDeleteAction = isAdminLoggedIn,
                onDeleteClick = { viewModel.requestDeletePost(expandedPost!!) },
                isAdminLoggedIn = isAdminLoggedIn,
                onDeleteCommentClick = { comment -> viewModel.requestDeleteComment(comment) },
                onToggleCommentLike = { comment -> viewModel.toggleCommentLike(comment) },
                isRefreshing = isRefreshing,
                onRefresh = { viewModel.refreshActivePost() },
                onCommentPromptClick = { viewModel.onCommentButtonClicked(expandedPost!!) },
                onStartReply = { comment -> viewModel.startReply(comment) },
                onCancelReply = { viewModel.cancelReply() },
                onInlineCommentSubmit = { text, targetComment ->
                    val session = userSession
                    if (isAdminLoggedIn || session?.isSessionRegistered == true) {
                        viewModel.submitInlineCommentOrReply(text, targetComment)
                    } else {
                        viewModel.startReply(targetComment ?: com.vervenest.mnc.data.CommentEntity(
                            postId = expandedPost!!.id,
                            authorName = "",
                            authorPhone = "",
                            commentText = text
                        ))
                    }
                }
            )
        }

        // Citizen Verification Dialog (Only Name, Phone, and Submit button)
        if (showVerificationDialog) {
            CommentVerificationDialog(
                name = inputName,
                onNameChange = { viewModel.inputName.value = it },
                nameError = nameError,
                phone = inputPhone,
                onPhoneChange = { viewModel.inputPhone.value = it },
                phoneError = phoneError,
                onSubmit = { viewModel.submitVerificationForm() },
                onDismiss = { viewModel.closeVerificationDialog() }
            )
        }


        // Admin Login Dialog (Name: Jeevan, Password: 12345 unlocks publishing)
        if (showAdminLoginDialog) {
            AdminLoginDialog(
                isAdminLoggedIn = isAdminLoggedIn,
                adminName = adminInputName,
                onAdminNameChange = { viewModel.adminInputName.value = it },
                adminPassword = adminInputPassword,
                onAdminPasswordChange = { viewModel.adminInputPassword.value = it },
                loginError = adminLoginError,
                onLoginSubmit = { viewModel.submitAdminLogin() },
                onLogout = { viewModel.logoutAdmin() },
                onDismiss = { viewModel.closeAdminLoginDialog() }
            )
        }

        // Admin Delete Post Confirmation Dialog
        if (postPendingDelete != null && isAdminLoggedIn) {
            val targetToDelete = postPendingDelete!!
            Dialog(
                onDismissRequest = { viewModel.cancelDeletePost() },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 400.dp)
                        .padding(horizontal = 20.dp)
                        .testTag("delete_post_confirm_dialog")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Delete Post?",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = if (targetToDelete.title.isNotBlank()) {
                                "Delete \"${targetToDelete.title.take(80)}\"? This will remove the post for everyone."
                            } else {
                                "This will permanently remove this post for everyone."
                            },
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )

                        Spacer(modifier = Modifier.height(18.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.cancelDeletePost() },
                                enabled = !isDeletingPost,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("cancel_delete_post_button"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Cancel", fontWeight = FontWeight.SemiBold)
                            }

                            Button(
                                onClick = { viewModel.confirmDeletePost() },
                                enabled = !isDeletingPost,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = Color.White
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("confirm_delete_post_button"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                if (isDeletingPost) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = Color.White,
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Text("Delete", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Admin Delete Comment Confirmation Dialog
        if (commentPendingDelete != null && isAdminLoggedIn) {
            val targetComment = commentPendingDelete!!
            Dialog(
                onDismissRequest = { viewModel.cancelDeleteComment() },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 400.dp)
                        .padding(horizontal = 20.dp)
                        .testTag("delete_comment_confirm_dialog")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Delete Comment?",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = "Delete ${targetComment.authorName}'s comment \"${targetComment.commentText.take(80)}\"? This will remove it for everyone.",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )

                        Spacer(modifier = Modifier.height(18.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.cancelDeleteComment() },
                                enabled = !isDeletingComment,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("cancel_delete_comment_button"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Cancel", fontWeight = FontWeight.SemiBold)
                            }

                            Button(
                                onClick = { viewModel.confirmDeleteComment() },
                                enabled = !isDeletingComment,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = Color.White
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("confirm_delete_comment_button"),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                if (isDeletingComment) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = Color.White,
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Text("Delete", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Rich Post Composer with Live Preview (only accessible when admin is unlocked)
        if (showCreatePostDialog && isAdminLoggedIn) {
            CreatePostDialog(
                userSession = userSession,
                existingPosts = allPosts,
                isPublishing = isPublishingPost,
                isAdminOperationLocked = isAdminOperationLocked,
                uploadProgress = uploadProgress,
                publishError = publishError,
                onDismiss = { viewModel.closeCreatePost() },
                onSubmitPost = { title, content, category, imageUrl, videoUrl, duration, allowDuplicate ->
                    viewModel.createNewPost(
                        title = title,
                        content = content,
                        category = category,
                        imageUrl = imageUrl,
                        videoUrl = videoUrl,
                        duration = duration,
                        allowDuplicate = allowDuplicate
                    )
                }
            )
        }
    }
}
