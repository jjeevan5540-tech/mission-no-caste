package com.vervenest.mnc.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "comments")
data class CommentEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val remoteId: String = "",
    val postId: Long,
    val authorName: String,
    val authorPhone: String,
    val commentText: String,
    val timestamp: Long = System.currentTimeMillis(),
    val timeAgo: String = "Just now",
    val likesCount: Int = 0,
    val parentCommentId: Long? = null,
    val parentRemoteId: String = "",
    val replyToAuthorName: String? = null,
    val isLiked: Boolean = false
)
