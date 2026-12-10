package com.vervenest.mnc.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "posts")
data class PostEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val remoteId: String = "",
    val type: String, // "POST" or "VIDEO"
    val authorName: String,
    val authorTitle: String,
    val authorAvatar: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val timeAgo: String = "Just now",
    val title: String,
    val content: String,
    val imageUrl: String = "",
    val videoDuration: String = "", // e.g. "04:12"
    val videoTagline: String = "",
    val videoUrl: String = "",
    val category: String, // e.g. "Equality Dialogues", "Youth Reform", "Stories of Unity", "Legal Rights"
    val likesCount: Int = 0,
    val commentsCount: Int = 0,
    val sharesCount: Int = 0,
    val isLiked: Boolean = false,
    val isBookmarked: Boolean = false
)
