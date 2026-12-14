package com.vervenest.mnc.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class RemoteRefreshSummary(
    val totalFetched: Int,
    val newPostsAdded: Int,
    val fromCache: Boolean = false,
    val uploadedPendingCount: Int = 0,
    val pendingUploadError: String? = null
)

typealias FirestoreRefreshSummary = RemoteRefreshSummary

class MissionRepository(
    private val dao: MissionDao,
    private val remoteDataSource: RemotePostsDataSource? = null,
    private val mediaUploader: MediaUploader? = null
) {

    val isRemoteEnabled: Boolean
        get() = remoteDataSource != null

    val isFirestoreEnabled: Boolean
        get() = isRemoteEnabled

    private val syncMutex = Mutex()
    private val commentsSyncMutex = Mutex()

    val allPosts: Flow<List<PostEntity>> = dao.getAllPosts()
    val allComments: Flow<List<CommentEntity>> = dao.getAllComments()
    val userSession: Flow<UserSessionEntity?> = dao.getUserSession()

    fun getCommentsForPost(postId: Long): Flow<List<CommentEntity>> = dao.getCommentsForPost(postId)
    fun getPostById(postId: Long): Flow<PostEntity?> = dao.getPostById(postId)

    fun observeRemotePosts(): Flow<List<RemotePostDto>> {
        return remoteDataSource?.observeLatestPosts() ?: emptyFlow()
    }

    fun observeRemoteComments(postRemoteId: String): Flow<List<RemoteCommentDto>> {
        val cleanId = postRemoteId.removePrefix("pending:").trim()
        if (cleanId.isBlank()) return emptyFlow()
        return remoteDataSource?.observeCommentsForPost(cleanId) ?: emptyFlow()
    }

    suspend fun refreshCommentsForPost(postId: Long, postRemoteId: String): Result<Int> {
        val remote = remoteDataSource
            ?: return Result.failure(IllegalStateException("Remote sync unavailable."))
        val cleanId = postRemoteId.removePrefix("pending:").trim()
        if (cleanId.isBlank()) return Result.success(0)

        return try {
            val remoteComments = remote.fetchCommentsForPost(cleanId).getOrElse { error ->
                return Result.failure(error)
            }
            val added = syncRemoteCommentsIntoLocal(postId, remoteComments)
            Result.success(added)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun syncRemoteCommentsIntoLocal(
        postId: Long,
        remoteComments: List<RemoteCommentDto>
    ): Int = withContext(Dispatchers.IO) {
        commentsSyncMutex.withLock {
            val existingLocal = dao.getCommentsForPostOnce(postId)
            val remoteIds = remoteComments.mapNotNull { it.id.takeIf { id -> id.isNotBlank() } }.toSet()

            val idsToDelete = existingLocal
                .filter { it.remoteId.isNotBlank() && it.remoteId !in remoteIds }
                .map { it.id }
            if (idsToDelete.isNotEmpty()) {
                dao.deleteCommentsByIds(idsToDelete)
            }

            var newlyAddedCount = 0
            val sortedRemote = remoteComments.sortedBy { it.resolvedTimestampMillis() }

            sortedRemote.forEach { dto ->
                if (dto.id.isBlank() || dto.commentText.isBlank()) return@forEach

                val existingByRemote = dao.getCommentByRemoteId(dto.id)
                if (existingByRemote != null) {
                    val updated = existingByRemote.copy(
                        postId = postId,
                        authorName = dto.authorName.ifBlank { existingByRemote.authorName },
                        commentText = dto.commentText,
                        likesCount = dto.likesCount.toInt().coerceAtLeast(existingByRemote.likesCount),
                        parentRemoteId = dto.parentRemoteId,
                        replyToAuthorName = dto.replyToAuthorName.ifBlank { null }
                    )
                    if (updated != existingByRemote) {
                        dao.updateComment(updated)
                    }
                    return@forEach
                }

                val currentLocal = dao.getCommentsForPostOnce(postId)
                val optimisticMatch = currentLocal.firstOrNull { local ->
                    local.remoteId.isBlank() &&
                        dto.clientTimestamp > 0L &&
                        local.timestamp == dto.clientTimestamp &&
                        local.authorName == dto.authorName &&
                        local.commentText == dto.commentText
                }
                if (optimisticMatch != null) {
                    dao.updateComment(
                        optimisticMatch.copy(
                            postId = postId,
                            remoteId = dto.id,
                            parentRemoteId = dto.parentRemoteId,
                            replyToAuthorName = dto.replyToAuthorName.ifBlank { optimisticMatch.replyToAuthorName }
                        )
                    )
                    return@forEach
                }

                val parentLocalId = if (dto.parentRemoteId.isNotBlank()) {
                    currentLocal.firstOrNull { it.remoteId == dto.parentRemoteId }?.id
                } else null

                val newComment = CommentEntity(
                    remoteId = dto.id,
                    postId = postId,
                    authorName = dto.authorName.ifBlank { "Community" },
                    authorPhone = "",
                    commentText = dto.commentText,
                    timestamp = dto.resolvedTimestampMillis(),
                    timeAgo = "Just now",
                    likesCount = dto.likesCount.toInt().coerceAtLeast(0),
                    parentCommentId = parentLocalId,
                    parentRemoteId = dto.parentRemoteId,
                    replyToAuthorName = dto.replyToAuthorName.ifBlank { null }
                )
                dao.insertComment(newComment)
                newlyAddedCount++
            }

            val allAfterPass1 = dao.getCommentsForPostOnce(postId)
            val remoteToLocalId = allAfterPass1
                .filter { it.remoteId.isNotBlank() }
                .associate { it.remoteId to it.id }

            allAfterPass1.forEach { comment ->
                if (comment.parentRemoteId.isNotBlank()) {
                    val resolvedParentId = remoteToLocalId[comment.parentRemoteId]
                    if (resolvedParentId != null && resolvedParentId != comment.parentCommentId) {
                        dao.updateComment(comment.copy(parentCommentId = resolvedParentId))
                    }
                }
            }

            if (remoteComments.isNotEmpty() || idsToDelete.isNotEmpty()) {
                dao.updatePostCommentsCount(postId, allAfterPass1.size)
            }

            newlyAddedCount
        }
    }

    suspend fun refreshPostsFromRemote(): Result<RemoteRefreshSummary> {
        val remote = remoteDataSource
            ?: return Result.failure(IllegalStateException("Remote datasource is not initialized."))

        return try {
            val fetchResult = remote.fetchLatestPosts()
            val remoteResult = fetchResult.getOrElse { error ->
                return Result.failure(error)
            }
            val newlyAdded = syncRemotePostsIntoLocal(remoteResult.posts, removeMissingRemotePosts = true)

            Result.success(
                RemoteRefreshSummary(
                    totalFetched = remoteResult.posts.size,
                    newPostsAdded = newlyAdded,
                    fromCache = remoteResult.fromCache
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun refreshPostsFromFirestore(): Result<RemoteRefreshSummary> = refreshPostsFromRemote()

    suspend fun syncRemotePostsIntoLocal(
        remotePosts: List<RemotePostDto>,
        removeMissingRemotePosts: Boolean = true
    ): Int =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                val existingLocalPosts = dao.getAllPostsOnce()
                val remoteIds = remotePosts.mapNotNull { it.id.takeIf { id -> id.isNotBlank() } }.toSet()

            if (removeMissingRemotePosts) {
                val idsToDelete = existingLocalPosts
                    .filter { local ->
                        !local.authorTitle.contains("Verified Channel") &&
                            (local.remoteId.isBlank() ||
                                local.remoteId.startsWith("pending:") ||
                                local.remoteId !in remoteIds)
                    }
                    .map { it.id }
                if (idsToDelete.isNotEmpty()) {
                    dao.deletePostsByIds(idsToDelete)
                }
            }

            if (remotePosts.isEmpty()) return@withContext 0

            val remainingLocalPosts = dao.getAllPostsOnce()
            var newlyAddedCount = 0

            remotePosts.sortedBy { it.resolvedTimestampMillis() }.forEach { dto ->
                if (dto.id.isBlank()) return@forEach

                val existingByRemote = dao.getPostByRemoteId(dto.id)
                    ?: dao.getPostByRemoteId("pending:${dto.id}")
                if (existingByRemote != null) {
                    val updated = existingByRemote.copy(
                        remoteId = dto.id,
                        type = dto.type.ifBlank { existingByRemote.type },
                        authorName = dto.authorName.ifBlank { existingByRemote.authorName },
                        authorTitle = dto.authorTitle.ifBlank { existingByRemote.authorTitle },
                        title = dto.title.trim(),
                        content = dto.content.trim(),
                        imageUrl = dto.imageUrl.ifBlank { existingByRemote.imageUrl },
                        videoUrl = dto.videoUrl.ifBlank { existingByRemote.videoUrl },
                        videoDuration = dto.videoDuration.ifBlank { existingByRemote.videoDuration },
                        videoTagline = dto.videoTagline.ifBlank { existingByRemote.videoTagline },
                        category = dto.category.ifBlank { existingByRemote.category },
                        likesCount = dto.likesCount.toInt().coerceAtLeast(0),
                        commentsCount = dto.commentsCount.toInt().coerceAtLeast(0),
                        sharesCount = dto.sharesCount.toInt().coerceAtLeast(existingByRemote.sharesCount)
                    )
                    if (updated != existingByRemote) {
                        dao.updatePost(updated)
                    }
                    return@forEach
                }

                val optimisticMatch = remainingLocalPosts.firstOrNull { local ->
                    (local.remoteId.isBlank() || local.remoteId.startsWith("pending:")) &&
                        dto.clientTimestamp > 0L &&
                        local.timestamp == dto.clientTimestamp &&
                        local.title == dto.title &&
                        local.content == dto.content
                }
                if (optimisticMatch != null) {
                    dao.updateRemoteId(optimisticMatch.id, dto.id)
                    return@forEach
                }

                val newEntity = PostEntity(
                    remoteId = dto.id,
                    type = dto.type.ifBlank { if (dto.videoUrl.isNotBlank()) "VIDEO" else "POST" },
                    authorName = dto.authorName.ifBlank { "Community" },
                    authorTitle = dto.authorTitle.ifBlank { "Community Voice" },
                    authorAvatar = dto.authorAvatar,
                    timestamp = dto.resolvedTimestampMillis(),
                    timeAgo = "Live Feed",
                    title = dto.title.trim(),
                    content = dto.content.trim(),
                    imageUrl = dto.imageUrl,
                    videoDuration = dto.videoDuration,
                    videoTagline = dto.videoTagline,
                    videoUrl = dto.videoUrl,
                    category = dto.category.ifBlank { "General" },
                    likesCount = dto.likesCount.toInt().coerceAtLeast(0),
                    commentsCount = dto.commentsCount.toInt().coerceAtLeast(0),
                    sharesCount = dto.sharesCount.toInt().coerceAtLeast(0),
                    isLiked = false
                )
                dao.insertPost(newEntity)
                newlyAddedCount++
                }
                newlyAddedCount
            }
        }

    suspend fun initializeSeedDataIfNeeded() {
        // Intentionally empty
    }

    suspend fun saveUserSession(name: String, phone: String): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        val cleanPhone = phone.trim()
        val current = dao.getUserSessionOnce()
        val session = (current ?: UserSessionEntity()).copy(
            id = 1,
            isSessionRegistered = true,
            userName = cleanName,
            userPhone = cleanPhone,
            registeredAt = System.currentTimeMillis()
        )
        dao.saveUserSession(session)

        val remote = remoteDataSource ?: return@withContext Result.success(Unit)
        return@withContext remote.saveUserContact(name = cleanName, phoneNumber = cleanPhone).map { Unit }
    }

    suspend fun clearUserSession() = withContext(Dispatchers.IO) {
        val current = dao.getUserSessionOnce()
        if (current != null) {
            val session = current.copy(
                isSessionRegistered = false,
                userName = "",
                userPhone = ""
            )
            dao.saveUserSession(session)
        } else {
            dao.clearUserSession()
        }
    }

    suspend fun saveAdminSession(isAdmin: Boolean) = withContext(Dispatchers.IO) {
        val current = dao.getUserSessionOnce()
        val session = (current ?: UserSessionEntity()).copy(
            id = 1,
            isAdmin = isAdmin
        )
        dao.saveUserSession(session)
    }

    suspend fun authenticateAdmin(username: String, password: String): Result<AdminAuthResult> = withContext(Dispatchers.IO) {
        val remote = remoteDataSource
        if (remote == null) {
            return@withContext Result.failure(IllegalStateException("Remote backend server is not connected."))
        }
        val result = remote.authenticateAdmin(username, password)
        result.onSuccess {
            saveAdminSession(true)
        }
        result
    }

    suspend fun revokeAdminSession(): Result<Unit> = withContext(Dispatchers.IO) {
        saveAdminSession(false)
        val remote = remoteDataSource ?: return@withContext Result.success(Unit)
        remote.revokeAdminSession()
    }

    suspend fun submitComment(
        postId: Long,
        authorName: String,
        authorPhone: String,
        commentText: String,
        parentCommentId: Long? = null,
        replyToAuthorName: String? = null
    ): Result<Long> = withContext(Dispatchers.IO) {
        val cleanAuthor = authorName.trim().ifBlank { "Community" }
        val cleanText = commentText.trim()
        if (cleanText.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Comment cannot be empty."))
        }

        val post = dao.getPostByIdOnce(postId)
        val parentComment = parentCommentId?.let { dao.getCommentByIdOnce(it) }
        val parentRemoteId = parentComment?.remoteId.orEmpty()

        val comment = CommentEntity(
            postId = postId,
            authorName = cleanAuthor,
            authorPhone = authorPhone.trim(),
            commentText = cleanText,
            timestamp = System.currentTimeMillis(),
            timeAgo = "Just now",
            likesCount = 0,
            parentCommentId = parentCommentId,
            parentRemoteId = parentRemoteId,
            replyToAuthorName = replyToAuthorName?.trim()?.ifBlank { null }
        )

        val remote = remoteDataSource
        val postRemoteId = post?.remoteId?.removePrefix("pending:")?.trim().orEmpty()

        if (remote != null && postRemoteId.isNotBlank()) {
            val publishRes = remote.publishComment(
                postRemoteId = postRemoteId,
                comment = comment,
                parentRemoteId = parentRemoteId
            )
            val err = publishRes.exceptionOrNull()
            if (err != null) {
                return@withContext Result.failure(err)
            }
            val remoteCommentId = publishRes.getOrDefault("")
            val localId = commentsSyncMutex.withLock {
                val existing = if (remoteCommentId.isNotBlank()) {
                    dao.getCommentByRemoteId(remoteCommentId)
                } else {
                    null
                }
                existing?.id ?: dao.insertComment(
                    comment.copy(remoteId = remoteCommentId)
                )
            }
            val syncedCount = dao.getCommentCountForPost(postId)
                .coerceAtLeast((post?.commentsCount ?: 0) + 1)
            dao.updatePostCommentsCount(postId, syncedCount)
            remote.updateCommentsCount(postRemoteId, syncedCount)
            return@withContext Result.success(localId)
        }

        val id = dao.insertComment(comment)
        dao.incrementCommentsCount(postId)
        Result.success(id)
    }

    suspend fun toggleLike(post: PostEntity): Result<Unit> {
        val newIsLiked = !post.isLiked
        val newLikesCount = if (newIsLiked) post.likesCount + 1 else (post.likesCount - 1).coerceAtLeast(0)
        val remote = remoteDataSource
        if (remote != null && post.remoteId.isNotBlank()) {
            val remoteResult = remote.updateLikesCount(post.remoteId, newLikesCount)
            if (remoteResult.isFailure) {
                return Result.failure(
                    remoteResult.exceptionOrNull()
                        ?: IllegalStateException("Unable to sync like to server.")
                )
            }
        }
        dao.updatePostLikes(post.id, newLikesCount, newIsLiked)
        return Result.success(Unit)
    }

    suspend fun recordShare(postId: Long) {
        dao.incrementShares(postId)
    }

    suspend fun deletePost(post: PostEntity): Result<Unit> = withContext(Dispatchers.IO) {
        val remote = remoteDataSource
        val remoteId = post.remoteId.removePrefix("pending:").trim()
        if (remote != null && remoteId.isNotBlank()) {
            val remoteResult = remote.deletePost(remoteId)
            if (remoteResult.isFailure) {
                return@withContext Result.failure(
                    remoteResult.exceptionOrNull()
                        ?: IllegalStateException("Unable to delete post from server.")
                )
            }
        }
        syncMutex.withLock {
            dao.deleteCommentsForPost(post.id)
            dao.deletePostById(post.id)
        }
        Result.success(Unit)
    }

    suspend fun deletePostByRemoteId(remoteId: String) = withContext(Dispatchers.IO) {
        val cleanId = remoteId.removePrefix("pending:").trim()
        if (cleanId.isNotBlank()) {
            syncMutex.withLock {
                val post = dao.getPostByRemoteId(cleanId)
                if (post != null) {
                    dao.deleteCommentsForPost(post.id)
                    dao.deletePostById(post.id)
                } else {
                    dao.deletePostByRemoteId(cleanId)
                }
            }
        }
    }

    suspend fun deleteCommentByRemoteId(remoteId: String) = withContext(Dispatchers.IO) {
        val cleanId = remoteId.removePrefix("pending:").trim()
        if (cleanId.isNotBlank()) {
            syncMutex.withLock {
                val comment = dao.getCommentByRemoteId(cleanId)
                if (comment != null) {
                    val remainingCount = (dao.getCommentCountForPost(comment.postId) - 1).coerceAtLeast(0)
                    dao.deleteCommentByRemoteId(cleanId)
                    dao.updatePostCommentsCount(comment.postId, remainingCount)
                } else {
                    dao.deleteCommentByRemoteId(cleanId)
                }
            }
        }
    }

    suspend fun processRealtimeSync(lastEventId: Long): Long = withContext(Dispatchers.IO) {
        val remote = remoteDataSource ?: return@withContext lastEventId
        val res = remote.fetchRealtimeSync(lastEventId).getOrNull() ?: return@withContext lastEventId
        var highestId = lastEventId
        for (event in res) {
            highestId = maxOf(highestId, event.eventId)
            if (event.action == "DELETE") {
                if (event.tableName == "posts") {
                    deletePostByRemoteId(event.rowId)
                } else if (event.tableName == "comments") {
                    deleteCommentByRemoteId(event.rowId)
                }
            } else if (event.postDto != null) {
                syncRemotePostsIntoLocal(listOf(event.postDto), removeMissingRemotePosts = false)
            }
        }
        highestId
    }

    suspend fun toggleCommentLike(comment: CommentEntity): Result<Unit> = withContext(Dispatchers.IO) {
        val parentPost = dao.getPostByIdOnce(comment.postId)
        val postRemoteId = parentPost?.remoteId?.removePrefix("pending:")?.trim().orEmpty()
        val commentRemoteId = comment.remoteId.removePrefix("pending:").trim()

        val newIsLiked = !comment.isLiked
        val newLikes = if (newIsLiked) comment.likesCount + 1 else (comment.likesCount - 1).coerceAtLeast(0)

        val remote = remoteDataSource
        if (remote != null && postRemoteId.isNotBlank() && commentRemoteId.isNotBlank()) {
            val remoteResult = remote.updateCommentLikesCount(postRemoteId, commentRemoteId, if (newIsLiked) 1 else 0)
            if (remoteResult.isFailure) {
                return@withContext Result.failure(
                    remoteResult.exceptionOrNull() ?: IllegalStateException("Unable to sync comment like.")
                )
            }
        }
        dao.updateCommentLikes(comment.id, newLikes, newIsLiked)
        Result.success(Unit)
    }

    suspend fun deleteComment(comment: CommentEntity): Result<Unit> = withContext(Dispatchers.IO) {
        val remote = remoteDataSource
        val parentPost = dao.getPostByIdOnce(comment.postId)
        val postRemoteId = parentPost?.remoteId?.removePrefix("pending:")?.trim().orEmpty()

        val allPostComments = dao.getCommentsForPostOnce(comment.postId)
        val childReplies = allPostComments.filter { it.parentCommentId == comment.id }
        val targets = listOf(comment) + childReplies

        if (remote != null && postRemoteId.isNotBlank()) {
            for (target in targets) {
                val commentRemoteId = target.remoteId.removePrefix("pending:").trim()
                if (commentRemoteId.isNotBlank()) {
                    val remoteResult = remote.deleteComment(postRemoteId, commentRemoteId)
                    if (remoteResult.isFailure) {
                        return@withContext Result.failure(
                            remoteResult.exceptionOrNull()
                                ?: IllegalStateException("Unable to delete comment from server.")
                        )
                    }
                }
            }
        }

        val remainingCount = syncMutex.withLock {
            dao.deleteCommentsByIds(targets.map { it.id })
            val count = dao.getCommentCountForPost(comment.postId)
            dao.updatePostCommentsCount(comment.postId, count)
            count
        }

        if (remote != null && postRemoteId.isNotBlank()) {
            remote.updateCommentsCount(postRemoteId, remainingCount)
        }

        Result.success(Unit)
    }

    suspend fun recordPostShare(post: PostEntity): Result<Unit> = withContext(Dispatchers.IO) {
        val remote = remoteDataSource
        val postRemoteId = post.remoteId.removePrefix("pending:").trim()
        if (remote != null && postRemoteId.isNotBlank()) {
            remote.recordPostShare(postRemoteId)
        }
        dao.incrementShares(post.id)
        Result.success(Unit)
    }

    suspend fun checkDuplicatePost(
        title: String,
        content: String,
        imageUrl: String,
        videoUrl: String
    ): DuplicateMatch = withContext(Dispatchers.IO) {
        val existing = dao.getAllPostsOnce()
        DuplicatePostChecker.check(
            title = title,
            content = content,
            imageUrl = imageUrl,
            videoUrl = videoUrl,
            existingPosts = existing
        )
    }

    suspend fun createPost(
        title: String,
        content: String,
        category: String,
        authorName: String,
        authorRole: String,
        imageUrl: String = "",
        videoUrl: String = "",
        videoDuration: String = "",
        allowDuplicate: Boolean = false,
        onUploadProgress: (Float) -> Unit = {}
    ): CreatePostResult {
        val opType = when {
            videoUrl.isNotBlank() -> AdminOperationType.PUBLISH_VIDEO
            imageUrl.contains("poster", ignoreCase = true) || category.equals("Poster", ignoreCase = true) -> AdminOperationType.PUBLISH_POSTER
            imageUrl.isNotBlank() -> AdminOperationType.PUBLISH_POST
            else -> AdminOperationType.PUBLISH_POST
        }

        val acquired = AdminPublishingCoordinator.tryAcquire(opType)
        if (!acquired) {
            return CreatePostResult.SyncError("Another Add or Publish operation is currently active. Please wait.")
        }

        try {
            if (!allowDuplicate) {
                val match = checkDuplicatePost(
                    title = title,
                    content = content,
                    imageUrl = imageUrl,
                    videoUrl = videoUrl
                )
                if (match.isDuplicate) {
                    return CreatePostResult.DuplicateBlocked(match)
                }
            }

            var resolvedImageUrl = imageUrl.trim()
            var resolvedVideoUrl = videoUrl.trim()
            val remote = remoteDataSource

            if (remote != null && mediaUploader != null) {
                val needsImageUpload = resolvedImageUrl.isNotBlank() &&
                    !resolvedImageUrl.startsWith("http://") &&
                    !resolvedImageUrl.startsWith("https://")
                val needsVideoUpload = resolvedVideoUrl.isNotBlank() &&
                    !resolvedVideoUrl.startsWith("http://") &&
                    !resolvedVideoUrl.startsWith("https://")

                if (needsImageUpload) {
                    val isPoster = category.equals("Poster", ignoreCase = true) ||
                        category.equals("Story", ignoreCase = true) ||
                        resolvedImageUrl.contains("poster", ignoreCase = true)
                    val uploadRes = if (isPoster) {
                        mediaUploader.uploadPoster(resolvedImageUrl) { fraction ->
                            val scaled = if (needsVideoUpload) fraction * 0.5f else fraction
                            onUploadProgress(scaled)
                        }
                    } else {
                        mediaUploader.uploadImage(resolvedImageUrl) { fraction ->
                            val scaled = if (needsVideoUpload) fraction * 0.5f else fraction
                            onUploadProgress(scaled)
                        }
                    }
                    val err = uploadRes.exceptionOrNull()
                    if (err != null) {
                        return CreatePostResult.SyncError(
                            err.localizedMessage ?: err.message ?: "Image/Poster upload failed."
                        )
                    }
                    resolvedImageUrl = uploadRes.getOrDefault("")
                }

                if (needsVideoUpload) {
                    val uploadRes = mediaUploader.uploadVideo(resolvedVideoUrl) { fraction ->
                        val scaled = if (needsImageUpload) 0.5f + (fraction * 0.5f) else fraction
                        onUploadProgress(scaled)
                    }
                    val err = uploadRes.exceptionOrNull()
                    if (err != null) {
                        return CreatePostResult.SyncError(
                            err.localizedMessage ?: err.message ?: "Video upload failed."
                        )
                    }
                    resolvedVideoUrl = uploadRes.getOrDefault("")
                }
            }

            val resolvedType = if (resolvedVideoUrl.isNotBlank()) "VIDEO" else "POST"
            val createdAtMillis = System.currentTimeMillis()
            val newPost = PostEntity(
                type = resolvedType,
                authorName = authorName,
                authorTitle = authorRole,
                timestamp = createdAtMillis,
                timeAgo = "Just now",
                title = title.trim(),
                content = content.trim(),
                imageUrl = resolvedImageUrl,
                videoDuration = videoDuration.trim(),
                videoTagline = if (resolvedType == "VIDEO") "Community Video" else "",
                videoUrl = resolvedVideoUrl,
                category = category,
                likesCount = 1,
                commentsCount = 0,
                sharesCount = 0,
                isLiked = true
            )
            if (remote == null) {
                val postId = dao.insertPost(newPost)
                return CreatePostResult.Created(
                    postId = postId,
                    syncedToRemote = false
                )
            }

            val publishResult = remote.publishPostWithStatus(newPost)
            val error = publishResult.exceptionOrNull()
            if (error != null) {
                return CreatePostResult.SyncError(
                    error.localizedMessage ?: error.message ?: "Unable to write to server."
                )
            }
            val pub = publishResult.getOrNull()
            if (pub == null || !pub.confirmedByServer) {
                return CreatePostResult.SyncError(
                    "Server did not confirm upload. Check internet connection."
                )
            }

            val normalized = NormalizedPost.fromPost(newPost)
            val postId = syncMutex.withLock {
                val existing = dao.getPostByRemoteId(pub.docId)
                existing?.id ?: dao.insertPost(
                    newPost.copy(
                        remoteId = pub.docId,
                        title = newPost.title.trim(),
                        content = newPost.content.trim(),
                        authorName = normalized.authorName,
                        category = normalized.category
                    )
                )
            }

            return CreatePostResult.Created(
                postId = postId,
                syncedToRemote = true
            )
        } finally {
            AdminPublishingCoordinator.release(opType)
        }
    }
}
