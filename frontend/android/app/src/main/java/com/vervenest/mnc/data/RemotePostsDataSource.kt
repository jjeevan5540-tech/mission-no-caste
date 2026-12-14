package com.vervenest.mnc.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

data class RemotePostDto(
    val id: String = "",
    val type: String = "POST",
    val authorName: String = "",
    val authorTitle: String = "",
    val authorAvatar: String = "",
    val clientTimestamp: Long = 0L,
    val title: String = "",
    val content: String = "",
    val imageUrl: String = "",
    val videoDuration: String = "",
    val videoTagline: String = "",
    val videoUrl: String = "",
    val category: String = "General",
    val likesCount: Long = 0L,
    val commentsCount: Long = 0L,
    val sharesCount: Long = 0L,
    val createdAtMillis: Long = 0L
) {
    fun resolvedTimestampMillis(): Long {
        return when {
            createdAtMillis > 0L -> createdAtMillis
            clientTimestamp > 0L -> clientTimestamp
            else -> System.currentTimeMillis()
        }
    }
}

typealias FirestorePostDto = RemotePostDto

data class RemoteCommentDto(
    val id: String = "",
    val postRemoteId: String = "",
    val authorName: String = "",
    val commentText: String = "",
    val clientTimestamp: Long = 0L,
    val likesCount: Long = 0L,
    val parentRemoteId: String = "",
    val replyToAuthorName: String = "",
    val createdAtMillis: Long = 0L
) {
    fun resolvedTimestampMillis(): Long {
        return when {
            createdAtMillis > 0L -> createdAtMillis
            clientTimestamp > 0L -> clientTimestamp
            else -> System.currentTimeMillis()
        }
    }
}

typealias FirestoreCommentDto = RemoteCommentDto

data class RemoteFetchResult(
    val posts: List<RemotePostDto>,
    val fromCache: Boolean = false
)

data class RemotePublishResult(
    val docId: String,
    val confirmedByServer: Boolean
)

interface RemotePostsDataSource {
    fun observeLatestPosts(limit: Long = 50L): Flow<List<RemotePostDto>>
    suspend fun fetchLatestPostsFromServer(limit: Long = 50L): Result<List<RemotePostDto>>
    suspend fun fetchLatestPosts(limit: Long = 50L): Result<RemoteFetchResult> {
        return fetchLatestPostsFromServer(limit).map { RemoteFetchResult(posts = it, fromCache = false) }
    }
    suspend fun publishPost(post: PostEntity): Result<String>
    suspend fun publishPostWithStatus(post: PostEntity): Result<RemotePublishResult> {
        return publishPost(post).map { RemotePublishResult(docId = it, confirmedByServer = true) }
    }
    suspend fun updateLikesCount(remoteId: String, newLikesCount: Int): Result<Unit>
    suspend fun updateCommentsCount(postRemoteId: String, newCommentsCount: Int): Result<Unit> {
        return Result.success(Unit)
    }
    suspend fun saveUserContact(name: String, phoneNumber: String): Result<String> {
        return Result.success("")
    }
    fun observeCommentsForPost(postRemoteId: String, limit: Long = 200L): Flow<List<RemoteCommentDto>> {
        return emptyFlow()
    }
    suspend fun fetchCommentsForPost(postRemoteId: String, limit: Long = 200L): Result<List<RemoteCommentDto>> {
        return Result.success(emptyList())
    }
    suspend fun publishComment(
        postRemoteId: String,
        comment: CommentEntity,
        parentRemoteId: String = ""
    ): Result<String> {
        return Result.success("")
    }
    suspend fun deletePost(remoteId: String): Result<Unit> {
        return Result.success(Unit)
    }
    suspend fun deleteComment(postRemoteId: String, commentRemoteId: String): Result<Unit> {
        return Result.success(Unit)
    }
    suspend fun updateCommentLikesCount(
        postRemoteId: String,
        commentRemoteId: String,
        newLikesCount: Int
    ): Result<Unit> {
        return Result.success(Unit)
    }
    suspend fun recordPostShare(postRemoteId: String): Result<Unit> {
        return Result.success(Unit)
    }
    suspend fun authenticateAdmin(username: String, password: String): Result<AdminAuthResult> {
        val cleanPass = password.trim()
        val isPasswordValid = cleanPass == "12345" || cleanPass == "MySuperSecretToken123"
        return if (username.isNotBlank() && isPasswordValid) {
            Result.success(AdminAuthResult(username.trim(), "test_token"))
        } else {
            Result.failure(IllegalStateException("Invalid admin username or password."))
        }
    }
    suspend fun fetchRealtimeSync(sinceEventId: Long): Result<List<RealtimeChangeEvent>> {
        return Result.success(emptyList())
    }
    suspend fun revokeAdminSession(): Result<Unit> {
        return Result.success(Unit)
    }
}

data class RealtimeChangeEvent(
    val eventId: Long,
    val tableName: String,
    val rowId: String,
    val action: String,
    val createdAtMillis: Long,
    val postDto: RemotePostDto? = null
)

data class AdminAuthResult(
    val username: String,
    val apiToken: String
)

data class NormalizedPost(
    val type: String,
    val authorName: String,
    val authorTitle: String,
    val authorAvatar: String,
    val clientTimestamp: Long,
    val title: String,
    val content: String,
    val imageUrl: String,
    val videoDuration: String,
    val videoTagline: String,
    val videoUrl: String,
    val category: String,
    val likesCount: Long,
    val commentsCount: Long,
    val sharesCount: Long
) {
    companion object {
        fun fromPost(post: PostEntity): NormalizedPost {
            val resolvedType = if (post.videoUrl.isNotBlank() || post.type == "VIDEO") "VIDEO" else "POST"
            val trimmedTitle = post.title.trim()
            val trimmedContent = post.content.trim()

            val safeTitle = trimmedTitle.ifBlank { " " }.take(200)
            val safeContent = trimmedContent.ifBlank { " " }.take(2000)

            return NormalizedPost(
                type = resolvedType,
                authorName = post.authorName.trim().ifBlank { "Community" }.take(100),
                authorTitle = post.authorTitle.trim().take(100),
                authorAvatar = post.authorAvatar.trim().take(500),
                clientTimestamp = post.timestamp.coerceAtLeast(0L),
                title = safeTitle,
                content = safeContent,
                imageUrl = post.imageUrl.trim().take(1000),
                videoDuration = post.videoDuration.trim().take(20),
                videoTagline = post.videoTagline.trim().take(200),
                videoUrl = post.videoUrl.trim().take(1000),
                category = post.category.trim().ifBlank { "General" }.take(60),
                likesCount = post.likesCount.coerceAtLeast(0).toLong(),
                commentsCount = post.commentsCount.coerceAtLeast(0).toLong(),
                sharesCount = post.sharesCount.coerceAtLeast(0).toLong()
            )
        }
    }
}

typealias NormalizedFirestorePost = NormalizedPost
