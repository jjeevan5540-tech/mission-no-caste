package com.vervenest.mnc.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface MissionDao {

    @Query("SELECT * FROM posts ORDER BY id DESC")
    fun getAllPosts(): Flow<List<PostEntity>>

    @Query("SELECT * FROM posts ORDER BY id DESC")
    suspend fun getAllPostsOnce(): List<PostEntity>

    @Query("SELECT * FROM posts WHERE id = :postId LIMIT 1")
    fun getPostById(postId: Long): Flow<PostEntity?>

    @Query("SELECT * FROM posts WHERE id = :postId LIMIT 1")
    suspend fun getPostByIdOnce(postId: Long): PostEntity?

    @Query("SELECT * FROM posts WHERE remoteId = :remoteId LIMIT 1")
    suspend fun getPostByRemoteId(remoteId: String): PostEntity?

    @Query("SELECT * FROM posts WHERE remoteId = '' OR remoteId LIKE 'pending:%' ORDER BY id ASC")
    suspend fun getUnsyncedLocalPosts(): List<PostEntity>

    @Query("UPDATE posts SET remoteId = :remoteId WHERE id = :postId")
    suspend fun updateRemoteId(postId: Long, remoteId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPosts(posts: List<PostEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPost(post: PostEntity): Long

    @Update
    suspend fun updatePost(post: PostEntity)

    @Query("DELETE FROM posts WHERE id IN (:ids)")
    suspend fun deletePostsByIds(ids: List<Long>)

    @Query("DELETE FROM posts WHERE id = :postId")
    suspend fun deletePostById(postId: Long)

    @Query("DELETE FROM posts WHERE remoteId = :remoteId")
    suspend fun deletePostByRemoteId(remoteId: String)

    @Query("DELETE FROM comments WHERE remoteId = :remoteId")
    suspend fun deleteCommentByRemoteId(remoteId: String)

    @Query("DELETE FROM comments WHERE postId = :postId")
    suspend fun deleteCommentsForPost(postId: Long)

    @Query("UPDATE posts SET likesCount = :newLikes, isLiked = :isLiked WHERE id = :postId")
    suspend fun updatePostLikes(postId: Long, newLikes: Int, isLiked: Boolean)

    @Query("UPDATE posts SET sharesCount = sharesCount + 1 WHERE id = :postId")
    suspend fun incrementShares(postId: Long)

    @Query("UPDATE posts SET commentsCount = commentsCount + 1 WHERE id = :postId")
    suspend fun incrementCommentsCount(postId: Long)

    @Query("UPDATE posts SET commentsCount = :count WHERE id = :postId")
    suspend fun updatePostCommentsCount(postId: Long, count: Int)

    @Query("SELECT * FROM comments WHERE postId = :postId ORDER BY timestamp ASC, id ASC")
    fun getCommentsForPost(postId: Long): Flow<List<CommentEntity>>

    @Query("SELECT * FROM comments WHERE postId = :postId ORDER BY timestamp ASC, id ASC")
    suspend fun getCommentsForPostOnce(postId: Long): List<CommentEntity>

    @Query("SELECT * FROM comments WHERE id = :commentId LIMIT 1")
    suspend fun getCommentByIdOnce(commentId: Long): CommentEntity?

    @Query("SELECT * FROM comments WHERE remoteId = :remoteId LIMIT 1")
    suspend fun getCommentByRemoteId(remoteId: String): CommentEntity?

    @Query("SELECT * FROM comments ORDER BY timestamp ASC, id ASC")
    fun getAllComments(): Flow<List<CommentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertComment(comment: CommentEntity): Long

    @Update
    suspend fun updateComment(comment: CommentEntity)

    @Query("DELETE FROM comments WHERE id IN (:ids)")
    suspend fun deleteCommentsByIds(ids: List<Long>)

    @Query("UPDATE comments SET likesCount = :newLikes, isLiked = :isLiked WHERE id = :commentId")
    suspend fun updateCommentLikes(commentId: Long, newLikes: Int, isLiked: Boolean)

    @Query("SELECT COUNT(*) FROM comments")
    suspend fun getCommentCount(): Int

    @Query("SELECT COUNT(*) FROM comments WHERE postId = :postId")
    suspend fun getCommentCountForPost(postId: Long): Int

    @Query("UPDATE posts SET commentsCount = (SELECT COUNT(*) FROM comments WHERE comments.postId = posts.id)")
    suspend fun syncAllPostCommentCounts()

    @Query("SELECT * FROM user_session WHERE id = 1 LIMIT 1")
    fun getUserSession(): Flow<UserSessionEntity?>

    @Query("SELECT * FROM user_session WHERE id = 1 LIMIT 1")
    suspend fun getUserSessionOnce(): UserSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveUserSession(session: UserSessionEntity)

    @Query("DELETE FROM user_session")
    suspend fun clearUserSession()

    @Query("SELECT COUNT(*) FROM posts")
    suspend fun getPostCount(): Int
}
