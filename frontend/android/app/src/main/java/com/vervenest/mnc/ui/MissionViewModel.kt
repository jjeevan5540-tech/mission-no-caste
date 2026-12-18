package com.vervenest.mnc.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vervenest.mnc.data.AdminOperationType
import com.vervenest.mnc.data.AdminPublishingCoordinator
import com.vervenest.mnc.data.CommentEntity
import com.vervenest.mnc.data.CreatePostResult
import com.vervenest.mnc.data.EncryptedSessionManager
import com.vervenest.mnc.data.FallbackManager
import com.vervenest.mnc.data.FastApiMediaUploader
import com.vervenest.mnc.data.MariaDbApiConfig
import com.vervenest.mnc.data.MariaDbPostsDataSource
import com.vervenest.mnc.data.MissionDatabase
import com.vervenest.mnc.data.MissionRepository
import com.vervenest.mnc.data.PostEntity
import com.vervenest.mnc.data.RemoteRefreshSummary
import com.vervenest.mnc.data.UnauthenticatedException
import com.vervenest.mnc.data.UserSessionEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MissionViewModel(
    application: Application,
    customRepository: MissionRepository? = null,
    enableAutoRealtimeSync: Boolean = (customRepository == null)
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, null, true)

    private val repository: MissionRepository

    private val _lastSyncedAt = MutableStateFlow(System.currentTimeMillis())
    val lastSyncedAt: StateFlow<Long> = _lastSyncedAt.asStateFlow()

    private val _newLiveItemsCount = MutableStateFlow(0)
    val newLiveItemsCount: StateFlow<Int> = _newLiveItemsCount.asStateFlow()

    private val _isRemoteConnected = MutableStateFlow(false)
    val isRemoteConnected: StateFlow<Boolean> = _isRemoteConnected.asStateFlow()

    private val _remoteServerConfirmed = MutableStateFlow(false)
    val remoteServerConfirmed: StateFlow<Boolean> = _remoteServerConfirmed.asStateFlow()

    private val _remoteSyncError = MutableStateFlow<String?>(null)
    val remoteSyncError: StateFlow<String?> = _remoteSyncError.asStateFlow()

    private val _isPublishingPost = MutableStateFlow(false)
    val isPublishingPost: StateFlow<Boolean> = _isPublishingPost.asStateFlow()
    val isAdminOperationLocked: StateFlow<Boolean> = AdminPublishingCoordinator.isOperationActive

    private val _uploadProgress = MutableStateFlow<Float?>(null)
    val uploadProgress: StateFlow<Float?> = _uploadProgress.asStateFlow()

    private val _publishError = MutableStateFlow<String?>(null)
    val publishError: StateFlow<String?> = _publishError.asStateFlow()

    @Volatile
    private var lastRealtimeSnapshotAt: Long = 0L

    @Volatile
    private var lastRealtimeEventId: Long = 0L

    // Admin publish access state
    private val _isAdminLoggedIn = MutableStateFlow(false)
    val isAdminLoggedIn: StateFlow<Boolean> = _isAdminLoggedIn.asStateFlow()

    private val _showAdminLoginDialog = MutableStateFlow(false)
    val showAdminLoginDialog: StateFlow<Boolean> = _showAdminLoginDialog.asStateFlow()

    val adminInputName = MutableStateFlow("")
    val adminInputPassword = MutableStateFlow("")

    private val _adminLoginError = MutableStateFlow<String?>(null)
    val adminLoginError: StateFlow<String?> = _adminLoginError.asStateFlow()

    private val _postPendingDelete = MutableStateFlow<PostEntity?>(null)
    val postPendingDelete: StateFlow<PostEntity?> = _postPendingDelete.asStateFlow()

    private val _isDeletingPost = MutableStateFlow(false)
    val isDeletingPost: StateFlow<Boolean> = _isDeletingPost.asStateFlow()

    private val _commentPendingDelete = MutableStateFlow<CommentEntity?>(null)
    val commentPendingDelete: StateFlow<CommentEntity?> = _commentPendingDelete.asStateFlow()

    private val _isDeletingComment = MutableStateFlow(false)
    val isDeletingComment: StateFlow<Boolean> = _isDeletingComment.asStateFlow()

    // Pull-to-refresh state
    val isRefreshing = MutableStateFlow(false)

    // Notification / Toast messages
    private val _userMessage = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val userMessage: SharedFlow<String> = _userMessage.asSharedFlow()

    // Active post ID for live comments streaming (initialized before init block)
    private val _activePostForComments = MutableStateFlow<Long?>(null)

    init {
        val mariaDbConfig = MariaDbApiConfig.fromBuildConfig()
        if (!com.vervenest.mnc.ui.components.isTestEnvironment) {
            val savedToken = EncryptedSessionManager.getEncryptedAdminToken(application)
            if (!savedToken.isNullOrBlank()) {
                mariaDbConfig.apiKey = savedToken
            }
        }
        repository = customRepository ?: run {
            val database = MissionDatabase.getDatabase(application)
            val remote = if (mariaDbConfig.isValid) {
                MariaDbPostsDataSource(mariaDbConfig)
            } else {
                null
            }
            val mediaUploader = FastApiMediaUploader(application, mariaDbConfig)
            MissionRepository(
                dao = database.missionDao(),
                remoteDataSource = remote,
                mediaUploader = mediaUploader
            )
        }
        if (!com.vervenest.mnc.ui.components.isTestEnvironment) {
            val savedToken = EncryptedSessionManager.getEncryptedAdminToken(application)
            if (!savedToken.isNullOrBlank()) {
                _isAdminLoggedIn.value = true
            }
        }
        _isRemoteConnected.value = repository.isRemoteEnabled
        if (!com.vervenest.mnc.ui.components.isTestEnvironment) {
            viewModelScope.launch {
                repository.userSession.collect { session ->
                    val adminActive = session?.isAdmin == true && repository.hasAdminToken
                    if (adminActive != _isAdminLoggedIn.value) {
                        _isAdminLoggedIn.value = adminActive
                    }
                }
            }
        }
        if (repository.isRemoteEnabled) {
            startRemotePostsObserver()
            startActivePostCommentsObserver(enableAutoRealtimeSync)
            refreshFeed(showFeedbackToast = false)
            if (enableAutoRealtimeSync && !com.vervenest.mnc.ui.components.isTestEnvironment) {
                startRealtimeServerSyncLoop()
            }
        }
    }

    private fun startRemotePostsObserver() {
        viewModelScope.launch {
            var isInitialEmission = true
            repository.observeRemotePosts()
                .catch { error ->
                    if (error is CancellationException) throw error
                    Log.w("MissionViewModel", "Live listener warning", error)
                    if (!_remoteServerConfirmed.value && _remoteSyncError.value == null) {
                        _remoteSyncError.value = error.localizedMessage ?: "Live stream interrupted"
                    }
                }
                .collect { remotePosts ->
                    val newlyAdded = repository.syncRemotePostsIntoLocal(
                        remotePosts = remotePosts,
                        removeMissingRemotePosts = true
                    )
                    val now = System.currentTimeMillis()
                    lastRealtimeSnapshotAt = now
                    _lastSyncedAt.value = now
                    _remoteServerConfirmed.value = true
                    _remoteSyncError.value = null
                    if (!isInitialEmission && newlyAdded > 0) {
                        _newLiveItemsCount.value += newlyAdded
                    }
                    isInitialEmission = false
                }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun startActivePostCommentsObserver(enablePollingFallback: Boolean) {
        val activeRemotePostFlow = combine(_activePostForComments, repository.allPosts) { activeId, posts ->
            if (activeId == null) {
                null
            } else {
                val matched = posts.firstOrNull { it.id == activeId }
                val remoteId = matched?.remoteId?.removePrefix("pending:")?.trim().orEmpty()
                if (remoteId.isNotBlank()) activeId to remoteId else null
            }
        }.distinctUntilChanged()

        // 1. Live remote snapshot listener for the currently open post's comments
        if (!com.vervenest.mnc.ui.components.isTestEnvironment) {
            viewModelScope.launch {
                activeRemotePostFlow
                    .flatMapLatest { pair ->
                        if (pair == null) {
                            flowOf(null)
                        } else {
                            val (postId, remoteId) = pair
                            repository.observeRemoteComments(remoteId)
                                .map { comments -> postId to comments }
                                .catch { error ->
                                    if (error is CancellationException) throw error
                                    Log.w("MissionViewModel", "Comments live listener warning", error)
                                }
                        }
                    }
                    .collect { emission ->
                        if (emission != null) {
                            val (postId, remoteComments) = emission
                            repository.syncRemoteCommentsIntoLocal(postId, remoteComments)
                        }
                    }
            }
        }



        if (enablePollingFallback && !com.vervenest.mnc.ui.components.isTestEnvironment) {
            viewModelScope.launch {
                while (isActive) {
                    delay(4000L)
                    val activeId = _activePostForComments.value ?: continue
                    val post = allPosts.value.firstOrNull { it.id == activeId } ?: continue
                    val remoteId = post.remoteId.removePrefix("pending:").trim()
                    if (remoteId.isNotBlank()) {
                        repository.refreshCommentsForPost(activeId, remoteId)
                    }
                }
            }
        }
    }

    private val fallbackManager = FallbackManager()

    /**
     * Guarantees true real-time server sync:
     * polls live server every 12s, updating lastRealtimeSnapshotAt on success.
     * Uses FallbackManager to retry transient errors up to 3 times before fallback,
     * and automatically recovers when the server responds again.
     */
    private fun startRealtimeServerSyncLoop() {
        if (com.vervenest.mnc.ui.components.isTestEnvironment) return
        viewModelScope.launch {
            while (isActive) {
                delay(4_000L)
                val timeSinceSnapshot = System.currentTimeMillis() - lastRealtimeSnapshotAt
                if (!isRefreshing.value && timeSinceSnapshot >= 3_500L) {
                    val resultSummary = fallbackManager.execute(
                        primary = {
                            val newEventId = repository.processRealtimeSync(lastRealtimeEventId)
                            lastRealtimeEventId = maxOf(lastRealtimeEventId, newEventId)
                            repository.refreshPostsFromRemote().getOrThrow()
                        },
                        fallback = {
                            RemoteRefreshSummary(totalFetched = 0, newPostsAdded = 0, fromCache = true)
                        }
                    )

                    val now = System.currentTimeMillis()
                    if (!fallbackManager.isInFallbackMode) {
                        lastRealtimeSnapshotAt = now
                        _lastSyncedAt.value = now
                        _remoteServerConfirmed.value = true
                        _remoteSyncError.value = null
                        if (resultSummary.newPostsAdded > 0) {
                            _newLiveItemsCount.value += resultSummary.newPostsAdded
                        }
                    } else {
                        Log.e("FALLBACK", "Server sync in fallback mode. Offline cache active.")
                        _remoteServerConfirmed.value = false
                        _remoteSyncError.value = "Unable to reach server"
                    }
                }
            }
        }
    }

    fun dismissNewLiveItemsBanner() {
        _newLiveItemsCount.value = 0
    }

    // Filter and search state
    val selectedFilter = MutableStateFlow("All") // "All", "Posts", "Videos", "Discussions"
    val searchQuery = MutableStateFlow("")
    val selectedTopic = MutableStateFlow("All")

    fun refreshFeed(showFeedbackToast: Boolean = true) {
        if (isRefreshing.value) return
        viewModelScope.launch {
            isRefreshing.value = true
            _remoteSyncError.value = null
            val startedAt = System.currentTimeMillis()
            try {
                if (!repository.isRemoteEnabled) {
                    _lastSyncedAt.value = System.currentTimeMillis()
                    _newLiveItemsCount.value = 0
                    if (showFeedbackToast) {
                        ensureMinRefreshSpinnerDuration(startedAt)
                        _userMessage.emit("Feed is up to date")
                    }
                    return@launch
                }

                repository.refreshPostsFromRemote().fold(
                    onSuccess = { summary ->
                        val now = System.currentTimeMillis()
                        lastRealtimeSnapshotAt = now
                        _lastSyncedAt.value = now
                        _newLiveItemsCount.value = 0
                        _remoteSyncError.value = null
                        _remoteServerConfirmed.value = true

                        // Also refresh public comments for the latest posts when user pulls to refresh
                        if (showFeedbackToast) {
                            val postsToSyncComments = allPosts.value
                                .filter { it.remoteId.isNotBlank() && !it.remoteId.startsWith("pending:") }
                                .take(10)
                            postsToSyncComments.forEach { post ->
                                repository.refreshCommentsForPost(post.id, post.remoteId)
                            }
                            ensureMinRefreshSpinnerDuration(startedAt)
                            val message = if (summary.newPostsAdded > 0) {
                                "Feed refreshed • ${summary.newPostsAdded} new ${if (summary.newPostsAdded == 1) "post" else "posts"}"
                            } else {
                                "Feed is up to date"
                            }
                            _userMessage.emit(message)
                        }
                    },
                    onFailure = { error ->
                        val reason = error.localizedMessage ?: "Unable to reach server"
                        _remoteServerConfirmed.value = false
                        _remoteSyncError.value = reason
                        if (showFeedbackToast) {
                            ensureMinRefreshSpinnerDuration(startedAt)
                            _userMessage.emit("Couldn't refresh feed. Check your connection.")
                        }
                    }
                )
            } finally {
                isRefreshing.value = false
            }
        }
    }

    fun refreshActivePost() {
        if (isRefreshing.value) return
        val activePost = _expandedPost.value ?: return
        viewModelScope.launch {
            isRefreshing.value = true
            val startedAt = System.currentTimeMillis()
            try {
                val remoteId = activePost.remoteId.removePrefix("pending:").trim()
                if (repository.isRemoteEnabled) {
                    repository.refreshPostsFromRemote()
                    if (remoteId.isNotBlank()) {
                        repository.refreshCommentsForPost(activePost.id, remoteId)
                    }
                }
                ensureMinRefreshSpinnerDuration(startedAt)
                _userMessage.emit("Updated")
            } finally {
                isRefreshing.value = false
            }
        }
    }

    private suspend fun ensureMinRefreshSpinnerDuration(startedAtMillis: Long) {
        if (com.vervenest.mnc.ui.components.isTestEnvironment) return
        val elapsed = System.currentTimeMillis() - startedAtMillis
        val remaining = 350L - elapsed
        if (remaining > 0L) {
            delay(remaining)
        }
    }

    fun openCreatePostDialog() {
        _publishError.value = null
        _uploadProgress.value = null
        _showCreatePostDialog.value = true
    }

    fun closeCreatePostDialog() {
        _showCreatePostDialog.value = false
        _publishError.value = null
        _uploadProgress.value = null
    }

    fun openAdminLoginDialog() {
        _adminLoginError.value = null
        adminInputName.value = ""
        adminInputPassword.value = ""
        _showAdminLoginDialog.value = true
    }

    fun closeAdminLoginDialog() {
        _showAdminLoginDialog.value = false
        _adminLoginError.value = null
        adminInputName.value = ""
        adminInputPassword.value = ""
    }

    fun submitAdminLogin() {
        val enteredName = adminInputName.value.trim()
        val enteredPassword = adminInputPassword.value.trim()

        if (enteredName.isBlank() || enteredPassword.isBlank()) {
            _adminLoginError.value = "Username and password are required."
            return
        }

        viewModelScope.launch {
            if (repository.isRemoteEnabled) {
                repository.authenticateAdmin(enteredName, enteredPassword).fold(
                    onSuccess = { authRes ->
                        _isAdminLoggedIn.value = true
                        _adminLoginError.value = null
                        adminInputName.value = ""
                        adminInputPassword.value = ""
                        _showAdminLoginDialog.value = false
                        if (!com.vervenest.mnc.ui.components.isTestEnvironment) {
                            EncryptedSessionManager.saveEncryptedAdminToken(getApplication(), authRes.apiToken)
                        }
                        _userMessage.emit("Admin access unlocked! You can now publish posts.")
                    },
                    onFailure = { err ->
                        _isAdminLoggedIn.value = false
                        if (!com.vervenest.mnc.ui.components.isTestEnvironment) {
                            EncryptedSessionManager.clearEncryptedAdminToken(getApplication())
                        }
                        val reason = err.localizedMessage ?: "Invalid admin username or password."
                        _adminLoginError.value = reason
                    }
                )
            } else {
                _isAdminLoggedIn.value = false
                _adminLoginError.value = "Active server connection required to verify Admin credentials."
            }
        }
    }

    private fun handleAuthFailureIfNeeded(error: Throwable) {
        val is401 = error is UnauthenticatedException ||
            (error is IllegalStateException && error.message?.startsWith("HTTP 401") == true)
        if (is401) {
            val keepComposerOpen = _showCreatePostDialog.value
            logoutAdmin(keepComposerOpen = keepComposerOpen)
            viewModelScope.launch {
                _userMessage.emit("Session expired. Please log in with your admin credentials.")
            }
        }
    }

    fun logoutAdmin(keepComposerOpen: Boolean = false) {
        Log.d("ADMIN_LOGOUT", "Admin logged out smoothly. Local feed preserved. Live server connection maintained.")
        _isAdminLoggedIn.value = false
        _showAdminLoginDialog.value = false
        if (!keepComposerOpen) {
            _showCreatePostDialog.value = false
        }
        _postPendingDelete.value = null
        _commentPendingDelete.value = null
        _publishError.value = null
        _remoteSyncError.value = null
        _remoteServerConfirmed.value = repository.isRemoteEnabled
        EncryptedSessionManager.clearEncryptedAdminToken(getApplication())
        viewModelScope.launch {
            repository.revokeAdminSession()
            _userMessage.emit("Admin logged out.")
        }
    }

    fun requestDeletePost(post: PostEntity) {
        if (!_isAdminLoggedIn.value || _isDeletingPost.value) return
        _postPendingDelete.value = post
    }

    fun cancelDeletePost() {
        if (!_isDeletingPost.value) {
            _postPendingDelete.value = null
        }
    }

    fun confirmDeletePost() {
        val target = _postPendingDelete.value ?: return
        if (!_isAdminLoggedIn.value || _isDeletingPost.value) return

        viewModelScope.launch {
            _isDeletingPost.value = true
            try {
                repository.deletePost(target).fold(
                    onSuccess = {
                        if (_expandedPost.value?.id == target.id) {
                            closeExpandedPost()
                        }
                        _postPendingDelete.value = null
                        _userMessage.emit("Post deleted.")
                    },
                    onFailure = { err ->
                        _postPendingDelete.value = null
                        handleAuthFailureIfNeeded(err)
                        val errorMsg = err.localizedMessage?.ifBlank { null }
                            ?: "Could not delete post. Please check your connection and try again."
                        _userMessage.emit(errorMsg)
                    }
                )
            } finally {
                _isDeletingPost.value = false
            }
        }
    }

    fun requestDeleteComment(comment: CommentEntity) {
        if (!_isAdminLoggedIn.value || _isDeletingComment.value) return
        _commentPendingDelete.value = comment
    }

    fun cancelDeleteComment() {
        if (!_isDeletingComment.value) {
            _commentPendingDelete.value = null
        }
    }

    fun confirmDeleteComment() {
        val target = _commentPendingDelete.value ?: return
        if (!_isAdminLoggedIn.value || _isDeletingComment.value) return

        viewModelScope.launch {
            _isDeletingComment.value = true
            try {
                repository.deleteComment(target).fold(
                    onSuccess = {
                        if (_replyingToComment.value?.id == target.id) {
                            _replyingToComment.value = null
                        }
                        _commentPendingDelete.value = null
                        _userMessage.emit("Comment deleted.")
                    },
                    onFailure = { err ->
                        _commentPendingDelete.value = null
                        val errorMsg = err.localizedMessage?.ifBlank { null }
                            ?: "Could not delete comment. Please check your connection and try again."
                        _userMessage.emit(errorMsg)
                    }
                )
            } finally {
                _isDeletingComment.value = false
            }
        }
    }

    val allPosts: StateFlow<List<PostEntity>> = repository.allPosts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val userSession: StateFlow<UserSessionEntity?> = repository.userSession
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Filtered posts based on active category, topic & search
    val filteredPosts: StateFlow<List<PostEntity>> = combine(
        allPosts,
        selectedFilter,
        searchQuery,
        selectedTopic
    ) { posts, filter, query, topic ->
        posts.filter { post ->
            val matchesFilter = when (filter) {
                "All" -> true
                "Posts" -> post.type == "POST"
                "Videos" -> post.type == "VIDEO"
                "Discussions" -> post.commentsCount > 0
                else -> post.category.equals(filter, ignoreCase = true)
            }
            val matchesTopic = if (topic == "All") true else {
                post.category.contains(topic, ignoreCase = true) ||
                post.title.contains(topic, ignoreCase = true) ||
                post.content.contains(topic, ignoreCase = true) ||
                post.videoTagline.contains(topic, ignoreCase = true)
            }
            val matchesQuery = if (query.isBlank()) true else {
                post.title.contains(query, ignoreCase = true) ||
                post.content.contains(query, ignoreCase = true) ||
                post.authorName.contains(query, ignoreCase = true) ||
                post.category.contains(query, ignoreCase = true) ||
                post.videoTagline.contains(query, ignoreCase = true)
            }
            matchesFilter && matchesTopic && matchesQuery
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Currently expanded post (tracks live updates to likes/comments from allPosts)
    private val _expandedPost = MutableStateFlow<PostEntity?>(null)
    val expandedPost: StateFlow<PostEntity?> = combine(_expandedPost, allPosts) { selected, posts ->
        if (selected == null) null else posts.firstOrNull { it.id == selected.id } ?: selected
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Comments for currently expanded or targeted post
    @OptIn(ExperimentalCoroutinesApi::class)
    val currentComments: StateFlow<List<CommentEntity>> = _activePostForComments
        .flatMapLatest { postId ->
            if (postId != null) {
                repository.getCommentsForPost(postId)
            } else {
                flowOf(emptyList())
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // All comments streamed in real time
    val allComments: StateFlow<List<CommentEntity>> = repository.allComments
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Grouped comments by post ID for immediate feed card display
    val commentsByPost: StateFlow<Map<Long, List<CommentEntity>>> = repository.allComments
        .map { comments -> comments.groupBy { it.postId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    // Target post when user taps comment button
    private val _targetPostForComment = MutableStateFlow<PostEntity?>(null)
    val targetPostForComment: StateFlow<PostEntity?> = _targetPostForComment.asStateFlow()

    // Dialog visibility states
    private val _showVerificationDialog = MutableStateFlow(false)
    val showVerificationDialog: StateFlow<Boolean> = _showVerificationDialog.asStateFlow()

    private val _showCreatePostDialog = MutableStateFlow(false)
    val showCreatePostDialog: StateFlow<Boolean> = _showCreatePostDialog.asStateFlow()

    // Form inputs for verification popup
    val inputName = MutableStateFlow("")
    val inputPhone = MutableStateFlow("")
    val inputInitialComment = MutableStateFlow("")
    val nameError = MutableStateFlow<String?>(null)
    val phoneError = MutableStateFlow<String?>(null)

    // Reply targeting state
    private val _replyingToComment = MutableStateFlow<CommentEntity?>(null)
    val replyingToComment: StateFlow<CommentEntity?> = _replyingToComment.asStateFlow()

    fun setFilter(filter: String) {
        selectedFilter.value = filter
    }

    fun setSearch(query: String) {
        searchQuery.value = query
    }

    fun onPostClicked(post: PostEntity) {
        _expandedPost.value = post
        _activePostForComments.value = post.id
        val remoteId = post.remoteId.removePrefix("pending:").trim()
        if (remoteId.isNotBlank()) {
            viewModelScope.launch {
                repository.refreshCommentsForPost(post.id, remoteId)
            }
        }
    }

    fun closeExpandedPost() {
        _expandedPost.value = null
        _replyingToComment.value = null
        if (!_showVerificationDialog.value) {
            _activePostForComments.value = null
        }
    }

    /**
     * Start a reply to a specific comment.
     * If user is not yet verified in session, opens the verification dialog first.
     */
    fun startReply(comment: CommentEntity) {
        _replyingToComment.value = comment
        val isSessionActive = userSession.value?.isSessionRegistered == true
        if (!isSessionActive && !_isAdminLoggedIn.value) {
            inputName.value = ""
            inputPhone.value = ""
            inputInitialComment.value = ""
            nameError.value = null
            phoneError.value = null
            _showVerificationDialog.value = true
        }
    }

    fun cancelReply() {
        _replyingToComment.value = null
    }

    /**
     * Submit comment or reply for any post (works directly from feed card or from dialog)
     */
    fun submitCommentOrReplyForPost(postId: Long, text: String, targetComment: CommentEntity? = null) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return
        val session = userSession.value
        val isAdmin = _isAdminLoggedIn.value

        if (session?.isSessionRegistered != true && !isAdmin) {
            // Unregistered citizen - set active post and target comment, open verification
            _activePostForComments.value = postId
            viewModelScope.launch {
                val post = allPosts.value.firstOrNull { it.id == postId }
                _targetPostForComment.value = post
            }
            if (targetComment != null) {
                _replyingToComment.value = targetComment
            }
            inputName.value = ""
            inputPhone.value = ""
            inputInitialComment.value = trimmed
            nameError.value = null
            phoneError.value = null
            _showVerificationDialog.value = true
            return
        }

        val name = if (session?.isSessionRegistered == true && session.userName.isNotBlank()) {
            session.userName
        } else {
            session?.userName?.ifBlank { "Admin" } ?: "Admin"
        }
        val phone = if (session?.isSessionRegistered == true) maskPhone(session.userPhone) else ""
        val replyTarget = targetComment ?: _replyingToComment.value
        val parentId = replyTarget?.let { it.parentCommentId ?: it.id }
        val replyToName = replyTarget?.authorName

        viewModelScope.launch {
            val result = repository.submitComment(
                postId = postId,
                authorName = name,
                authorPhone = phone,
                commentText = trimmed,
                parentCommentId = parentId,
                replyToAuthorName = replyToName
            )
            result.onSuccess {
                _replyingToComment.value = null
                _userMessage.emit(
                    if (replyToName != null) "Reply posted to $replyToName!"
                    else "Comment posted successfully!"
                )
                if (!com.vervenest.mnc.ui.components.isTestEnvironment) {
                    val targetPost = allPosts.value.firstOrNull { it.id == postId }
                    if (targetPost != null && targetPost.remoteId.isNotBlank()) {
                        repository.refreshCommentsForPost(postId, targetPost.remoteId)
                    }
                }
            }.onFailure {
                _userMessage.emit("Could not post comment. Please check your connection and try again.")
            }
        }
    }

    /**
     * Submit an inline comment or reply from the full story view or comment thread.
     */
    fun submitInlineCommentOrReply(text: String, targetComment: CommentEntity? = null) {
        val target = _expandedPost.value ?: _targetPostForComment.value ?: return
        submitCommentOrReplyForPost(target.id, text, targetComment)
    }

    /**
     * User clicks the Add Comment prompt on the detail view.
     * Opens verification popup for Name and Phone number when user is not yet verified and not Admin.
     */
    fun onCommentButtonClicked(post: PostEntity) {
        _targetPostForComment.value = post
        _activePostForComments.value = post.id

        val isSessionActive = userSession.value?.isSessionRegistered == true
        if (!isSessionActive && !_isAdminLoggedIn.value) {
            inputName.value = ""
            inputPhone.value = ""
            inputInitialComment.value = ""
            nameError.value = null
            phoneError.value = null
            _showVerificationDialog.value = true
        }
    }

    fun closeVerificationDialog() {
        _showVerificationDialog.value = false
        inputName.value = ""
        inputPhone.value = ""
        inputInitialComment.value = ""
        nameError.value = null
        phoneError.value = null
    }

    /**
     * Completing the verification popup:
     * Submits details to server/database, registers session,
     * clears the form, and immediately closes the popup.
     */
    fun submitVerificationForm() {
        val name = inputName.value.trim()
        val phone = inputPhone.value.trim()
        val initialComment = inputInitialComment.value.trim()

        var hasError = false
        if (name.length < 2) {
            nameError.value = "Please enter your valid name (min 2 chars)"
            hasError = true
        } else {
            nameError.value = null
        }

        val digitsOnly = phone.filter { it.isDigit() }
        if (digitsOnly.length < 8) {
            phoneError.value = "Please enter a valid phone number"
            hasError = true
        } else {
            phoneError.value = null
        }

        if (hasError) return

        viewModelScope.launch {
            // Submit session to server/database
            repository.saveUserSession(name, phone)

            val target = _targetPostForComment.value ?: _expandedPost.value
            // If the user also entered a comment or was replying, submit it
            if (target != null && initialComment.isNotBlank()) {
                val maskedPhone = maskPhone(phone)
                val replyTarget = _replyingToComment.value
                val parentId = replyTarget?.let { it.parentCommentId ?: it.id }
                val replyToName = replyTarget?.authorName

                val commentResult = repository.submitComment(
                    postId = target.id,
                    authorName = name,
                    authorPhone = maskedPhone,
                    commentText = initialComment,
                    parentCommentId = parentId,
                    replyToAuthorName = replyToName
                )
                commentResult.onSuccess {
                    _replyingToComment.value = null
                    _userMessage.emit(
                        if (replyToName != null) "Reply posted as $name!"
                        else "Comment posted as $name!"
                    )
                }.onFailure {
                    _userMessage.emit("Details saved, but comment could not be posted. Please try again.")
                }
            } else {
                _userMessage.emit("Details saved for $name! You can now comment and reply.")
            }

            // Clear the form
            inputName.value = ""
            inputPhone.value = ""
            inputInitialComment.value = ""
            nameError.value = null
            phoneError.value = null

            // Close popup immediately
            _showVerificationDialog.value = false
        }
    }



    fun toggleCommentLike(comment: CommentEntity) {
        viewModelScope.launch {
            repository.toggleCommentLike(comment)
        }
    }

    fun toggleLike(post: PostEntity) {
        viewModelScope.launch {
            val result = repository.toggleLike(post)
            result.onSuccess {
                _remoteServerConfirmed.value = true
                _remoteSyncError.value = null
                if (_expandedPost.value?.id == post.id) {
                    _expandedPost.value = _expandedPost.value?.copy(
                        isLiked = !post.isLiked,
                        likesCount = if (!post.isLiked) post.likesCount + 1 else (post.likesCount - 1).coerceAtLeast(0)
                    )
                }
            }.onFailure { err ->
                val reason = err.localizedMessage ?: "Unable to update like"
                _remoteSyncError.value = reason
            }
        }
    }

    fun onShareClicked(post: PostEntity, onTriggerNativeShare: (String, String) -> Unit) {
        viewModelScope.launch {
            repository.recordPostShare(post)
            val cleanTitle = post.title.trim()
            val cleanContent = post.content.trim()
            val mediaLink = listOf(post.videoUrl.trim(), post.imageUrl.trim())
                .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
            val shareTitle = if (cleanTitle.isNotBlank()) "Mission No Caste: $cleanTitle" else "Mission No Caste"
            val shareText = buildString {
                append("Mission No Caste - Promoting Social Equality & Human Dignity\n\n")
                if (cleanTitle.isNotBlank()) {
                    append("\"$cleanTitle\"\n")
                }
                if (cleanContent.isNotBlank()) {
                    append(if (cleanContent.length > 240) "${cleanContent.take(240)}...\n" else "$cleanContent\n")
                }
                if (!mediaLink.isNullOrBlank()) {
                    append("\n$mediaLink\n")
                }
                append("\nJoin the movement for an egalitarian, caste-free society!\n#MissionNoCaste #EqualityForAll #HumanityFirst")
            }
            onTriggerNativeShare(shareTitle, shareText)
            _userMessage.emit("Post shared! Thank you for spreading the message.")
        }
    }

    fun resetSession() {
        viewModelScope.launch {
            repository.clearUserSession()
        }
    }

    fun openCreatePost() {
        if (!_isAdminLoggedIn.value || (repository.isRemoteEnabled && !repository.hasAdminToken)) {
            _isAdminLoggedIn.value = false
            _adminLoginError.value = "Admin session token required. Please log in."
            openAdminLoginDialog()
            return
        }
        _publishError.value = null
        _showCreatePostDialog.value = true
    }

    fun closeCreatePost() {
        if (!_isPublishingPost.value) {
            _publishError.value = null
            _showCreatePostDialog.value = false
        }
    }

    fun createNewPost(
        title: String,
        content: String,
        category: String,
        imageUrl: String = "",
        videoUrl: String = "",
        duration: String = "",
        allowDuplicate: Boolean = false
    ) {
        if (!_isAdminLoggedIn.value || (repository.isRemoteEnabled && !repository.hasAdminToken)) {
            _isAdminLoggedIn.value = false
            _publishError.value = "Please login as Admin to publish."
            _adminLoginError.value = "Admin session token required. Please log in."
            openAdminLoginDialog()
            return
        }
        if (AdminPublishingCoordinator.isOperationActive.value || _isPublishingPost.value) {
            _publishError.value = "Another Add or Publish operation is currently active. Please wait."
            return
        }
        val session = userSession.value
        val authorName = if (!session?.userName.isNullOrBlank()) session!!.userName else "Community"
        val isVideoPost = videoUrl.isNotBlank()
        val authorRole = if (isVideoPost) "Video Contributor" else "Community Voice"

        viewModelScope.launch {
            _isPublishingPost.value = true
            _uploadProgress.value = null
            _publishError.value = null
            try {
                when (
                    val result = repository.createPost(
                        title = title,
                        content = content,
                        category = category,
                        authorName = authorName,
                        authorRole = authorRole,
                        imageUrl = imageUrl,
                        videoUrl = videoUrl,
                        videoDuration = duration,
                        allowDuplicate = allowDuplicate,
                        onUploadProgress = { progress ->
                            _uploadProgress.value = progress
                        }
                    )
                ) {
                    is CreatePostResult.Created -> {
                        _lastSyncedAt.value = System.currentTimeMillis()
                        _showCreatePostDialog.value = false
                        _publishError.value = null
                        _remoteSyncError.value = null
                        _remoteServerConfirmed.value = result.syncedToRemote
                        if (!com.vervenest.mnc.ui.components.isTestEnvironment) {
                            com.vervenest.mnc.data.ComposerDraftManager.clearDraft(getApplication())
                        }
                        _userMessage.emit("Post published!")
                    }
                    is CreatePostResult.DuplicateBlocked -> {
                        _publishError.value = result.match.reason
                        _userMessage.emit(result.match.reason)
                    }
                    is CreatePostResult.SyncError -> {
                        _publishError.value = result.reason
                        _remoteSyncError.value = result.reason
                        _remoteServerConfirmed.value = false
                        val is401 = result.reason.contains("401") ||
                            result.reason.contains("token", ignoreCase = true) ||
                            result.reason.contains("unauthenticated", ignoreCase = true) ||
                            result.reason.contains("expired", ignoreCase = true)
                        if (is401) {
                            _isAdminLoggedIn.value = false
                            if (!com.vervenest.mnc.ui.components.isTestEnvironment) {
                                EncryptedSessionManager.clearEncryptedAdminToken(getApplication())
                            }
                            _adminLoginError.value = "Admin session expired or token invalid. Please log in again."
                            openAdminLoginDialog()
                        } else {
                            handleAuthFailureIfNeeded(IllegalStateException(result.reason))
                        }
                        _userMessage.emit("Publishing failed: ${result.reason}")
                    }
                }
            } finally {
                _isPublishingPost.value = false
                _uploadProgress.value = null
            }
        }
    }

    private fun maskPhone(phone: String): String {
        val clean = phone.trim()
        return if (clean.length >= 8) {
            val prefix = clean.take(4)
            val suffix = clean.takeLast(3)
            "$prefix****$suffix"
        } else {
            "Verified Phone"
        }
    }

}
