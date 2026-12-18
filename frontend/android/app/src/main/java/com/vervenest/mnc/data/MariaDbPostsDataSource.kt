package com.vervenest.mnc.data

import android.util.Log
import com.vervenest.mnc.BuildConfig
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class UnauthenticatedException(
    val statusCode: Int = 401,
    message: String = "HTTP 401: Admin session expired or unauthenticated."
) : IllegalStateException(message)

data class MariaDbApiConfig(
    val baseUrl: String,
    var apiKey: String = ""
) {
    val normalizedBaseUrl: String
        get() = baseUrl.trim().trimEnd('/').removeSuffix("/docs").removeSuffix("/docs")

    val hasApiKey: Boolean
        get() = isConfiguredValue(apiKey)

    val isValid: Boolean
        get() {
            val clean = normalizedBaseUrl
            if (!isConfiguredValue(clean)) return false
            val lower = clean.lowercase()
            val isHttps = lower.startsWith("https://")
            if (!isHttps) return false
            if (lower.contains("/phpmyadmin")) return false
            return true
        }

    companion object {
        fun fromBuildConfig(): MariaDbApiConfig {
            return MariaDbApiConfig(
                baseUrl = BuildConfig.MARIADB_API_BASE_URL,
                apiKey = ""
            )
        }

        internal fun isConfiguredValue(value: String): Boolean {
            val trimmed = value.trim()
            return trimmed.isNotBlank() &&
                !trimmed.endsWith("_PLACEHOLDER", ignoreCase = true) &&
                !trimmed.endsWith("_DEFAULT_VALUE", ignoreCase = true)
        }
    }
}

/**
 * RemotePostsDataSource implementation backed by a FastAPI + MySQL/MariaDB REST API (see /backend/mariadb-python).
 * Allows all posts, comments, and citizen contact records to be stored in MySQL/MariaDB and managed
 * in phpMyAdmin while keeping database credentials safely on the server.
 */
class MariaDbPostsDataSource(
    private val config: MariaDbApiConfig,
    private val httpClient: OkHttpClient = defaultHttpClient()
) : RemotePostsDataSource {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun Request.Builder.withCommonHeaders(includeAdminAuth: Boolean = false): Request.Builder {
        header("Accept", "application/json")
        if (includeAdminAuth) {
            val token = config.apiKey.trim().ifBlank { BuildConfig.MARIADB_API_KEY.trim() }
            if (token.isNotBlank() && !token.endsWith("_PLACEHOLDER", ignoreCase = true)) {
                header("Authorization", "Bearer $token")
            }
        }
        return this
    }

    private fun encodedSegment(raw: String): String {
        val clean = raw.removePrefix("pending:").trim()
        return URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
    }

    private fun logWarn(message: String, throwable: Throwable) {
        try {
            Log.w(TAG, message, throwable)
        } catch (_: Throwable) {
            // Safe no-op in pure JVM unit tests where android.util.Log is stubbed.
        }
    }

    override val hasAdminToken: Boolean
        get() {
            val token = config.apiKey.trim().ifBlank { BuildConfig.MARIADB_API_KEY.trim() }
            return MariaDbApiConfig.isConfiguredValue(token) || com.vervenest.mnc.ui.components.isTestEnvironment
        }

    /**
     * REST backends do not push snapshots over gRPC; live updates are handled by the ViewModel's
     * periodic server refresh loop and pull-to-refresh.
     */
    override fun observeLatestPosts(limit: Long): Flow<List<RemotePostDto>> = emptyFlow()

    override fun observeCommentsForPost(postRemoteId: String, limit: Long): Flow<List<RemoteCommentDto>> = emptyFlow()

    override suspend fun fetchLatestPostsFromServer(limit: Long): Result<List<RemotePostDto>> =
        withContext(Dispatchers.IO) {
            if (!config.isValid) {
                return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
            }
            try {
                val safeLimit = limit.coerceIn(1L, 100L)
                val request = Request.Builder()
                    .url("${config.normalizedBaseUrl}/posts?limit=$safeLimit")
                    .withCommonHeaders()
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            handleErrorResponse(response.code, bodyStr)
                        )
                    }
                    if (bodyStr.isBlank()) return@withContext Result.success(emptyList())

                    val postsArray = extractJsonArray(bodyStr, "posts")
                    val parsed = buildList {
                        for (i in 0 until postsArray.length()) {
                            val obj = postsArray.optJSONObject(i) ?: continue
                            val dto = parsePostJson(obj)
                            if (dto != null) add(dto)
                        }
                    }.sortedByDescending { it.resolvedTimestampMillis() }
                    Result.success(parsed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logWarn("fetchLatestPostsFromServer failed", e)
                Result.failure(e)
            }
        }

    override suspend fun publishPost(post: PostEntity): Result<String> = withContext(Dispatchers.IO) {
        if (!config.isValid) {
            return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
        }
        if (!config.hasApiKey && !com.vervenest.mnc.ui.components.isTestEnvironment) {
            return@withContext Result.failure(
                UnauthenticatedException(401, "HTTP 401: Admin authentication token is required before publishing.")
            )
        }
        try {
            val normalized = NormalizedPost.fromPost(post)
            val payload = JSONObject().apply {
                put("type", normalized.type)
                put("authorName", normalized.authorName)
                put("authorTitle", normalized.authorTitle)
                put("authorAvatar", normalized.authorAvatar)
                put("clientTimestamp", normalized.clientTimestamp)
                put("title", normalized.title)
                put("content", normalized.content)
                put("imageUrl", normalized.imageUrl)
                put("videoDuration", normalized.videoDuration)
                put("videoTagline", normalized.videoTagline)
                put("videoUrl", normalized.videoUrl)
                put("category", normalized.category)
                put("likesCount", normalized.likesCount)
                put("commentsCount", normalized.commentsCount)
                put("sharesCount", normalized.sharesCount)
            }

            val request = Request.Builder()
                .url("${config.normalizedBaseUrl}/posts")
                .withCommonHeaders(includeAdminAuth = true)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException(extractApiError(response.code, bodyStr))
                    )
                }
                val json = JSONObject(bodyStr)
                val id = json.optString("id", "").trim()
                    .ifBlank { json.optJSONObject("post")?.optString("id", "").orEmpty().trim() }
                if (id.isBlank()) {
                    return@withContext Result.failure(IllegalStateException("Server did not return a post ID."))
                }
                Result.success(id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn("publishPost failed", e)
            val friendlyMsg = when (e) {
                is java.net.UnknownHostException, is java.net.ConnectException ->
                    "Unable to connect to server (${config.normalizedBaseUrl}). Please check your internet connection."
                is java.net.SocketTimeoutException ->
                    "Connection to server timed out (${config.normalizedBaseUrl}). Please try again."
                else -> e.localizedMessage ?: e.message ?: "Unable to publish post to server."
            }
            Result.failure(IllegalStateException(friendlyMsg, e))
        }
    }

    override suspend fun updateLikesCount(remoteId: String, newLikesCount: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            val cleanId = remoteId.removePrefix("pending:").trim()
            if (cleanId.isBlank()) return@withContext Result.success(Unit)
            if (!config.isValid) {
                return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
            }
            try {
                val payload = JSONObject().put("likesCount", newLikesCount.coerceAtLeast(0))
                val request = Request.Builder()
                    .url("${config.normalizedBaseUrl}/posts/${encodedSegment(cleanId)}/likes")
                    .withCommonHeaders()
                    .patch(payload.toString().toRequestBody(jsonMediaType))
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            handleErrorResponse(response.code, bodyStr)
                        )
                    }
                    Result.success(Unit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logWarn("updateLikesCount failed", e)
                Result.failure(e)
            }
        }

    override suspend fun updateCommentsCount(postRemoteId: String, newCommentsCount: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            val cleanId = postRemoteId.removePrefix("pending:").trim()
            if (cleanId.isBlank()) return@withContext Result.success(Unit)
            if (!config.isValid) {
                return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
            }
            try {
                val payload = JSONObject().put("commentsCount", newCommentsCount.coerceAtLeast(0))
                val request = Request.Builder()
                    .url("${config.normalizedBaseUrl}/posts/${encodedSegment(cleanId)}/comments-count")
                    .withCommonHeaders()
                    .patch(payload.toString().toRequestBody(jsonMediaType))
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            handleErrorResponse(response.code, bodyStr)
                        )
                    }
                    Result.success(Unit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logWarn("updateCommentsCount failed", e)
                Result.failure(e)
            }
        }

    override suspend fun deletePost(remoteId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanId = remoteId.removePrefix("pending:").trim()
        if (cleanId.isBlank()) return@withContext Result.success(Unit)
        if (!config.isValid) {
            return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
        }
        try {
            val request = Request.Builder()
                .url("${config.normalizedBaseUrl}/posts/${encodedSegment(cleanId)}")
                .withCommonHeaders(includeAdminAuth = true)
                .delete()
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful && response.code != 404) {
                    return@withContext Result.failure(
                        IllegalStateException(extractApiError(response.code, bodyStr))
                    )
                }
                Result.success(Unit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn("deletePost failed", e)
            Result.failure(e)
        }
    }

    override suspend fun saveUserContact(name: String, phoneNumber: String): Result<String> =
        withContext(Dispatchers.IO) {
            val cleanName = name.trim().take(100)
            val cleanPhone = phoneNumber.filter { it.isDigit() }.take(20)
            if (cleanName.length < 2 || cleanPhone.length < 8) {
                return@withContext Result.failure(IllegalArgumentException("Valid name and phone number are required."))
            }
            if (!config.isValid) {
                return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
            }
            try {
                val payload = JSONObject().apply {
                    put("name", cleanName)
                    put("phoneNumber", cleanPhone)
                }
                val request = Request.Builder()
                    .url("${config.normalizedBaseUrl}/users")
                    .withCommonHeaders()
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful && response.code != 409) {
                        return@withContext Result.failure(
                            handleErrorResponse(response.code, bodyStr)
                        )
                    }
                    Result.success(cleanPhone)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logWarn("saveUserContact failed", e)
                Result.failure(e)
            }
        }

    override suspend fun fetchCommentsForPost(
        postRemoteId: String,
        limit: Long
    ): Result<List<RemoteCommentDto>> = withContext(Dispatchers.IO) {
        val cleanPostId = postRemoteId.removePrefix("pending:").trim()
        if (cleanPostId.isBlank()) return@withContext Result.success(emptyList())
        if (!config.isValid) {
            return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
        }
        try {
            val safeLimit = limit.coerceIn(1L, 300L)
            val request = Request.Builder()
                .url("${config.normalizedBaseUrl}/posts/${encodedSegment(cleanPostId)}/comments?limit=$safeLimit")
                .withCommonHeaders()
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException(extractApiError(response.code, bodyStr))
                    )
                }
                if (bodyStr.isBlank()) return@withContext Result.success(emptyList())

                val commentsArray = extractJsonArray(bodyStr, "comments")
                val parsed = buildList {
                    for (i in 0 until commentsArray.length()) {
                        val obj = commentsArray.optJSONObject(i) ?: continue
                        val dto = parseCommentJson(obj, cleanPostId)
                        if (dto != null) add(dto)
                    }
                }.sortedBy { it.resolvedTimestampMillis() }
                Result.success(parsed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn("fetchCommentsForPost failed", e)
            Result.failure(e)
        }
    }

    override suspend fun publishComment(
        postRemoteId: String,
        comment: CommentEntity,
        parentRemoteId: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanPostId = postRemoteId.removePrefix("pending:").trim()
        if (cleanPostId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Missing remote post ID."))
        }
        val cleanAuthor = comment.authorName.trim().ifBlank { "Community" }.take(100)
        val cleanText = comment.commentText.trim().take(1000)
        if (cleanText.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Comment cannot be empty."))
        }
        if (!config.isValid) {
            return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
        }
        try {
            val payload = JSONObject().apply {
                put("authorName", cleanAuthor)
                put("commentText", cleanText)
                put("clientTimestamp", comment.timestamp.coerceAtLeast(0L))
                put("parentRemoteId", parentRemoteId.trim().take(120))
                put("replyToAuthorName", comment.replyToAuthorName.orEmpty().trim().take(100))
            }

            val request = Request.Builder()
                .url("${config.normalizedBaseUrl}/posts/${encodedSegment(cleanPostId)}/comments")
                .withCommonHeaders()
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException(extractApiError(response.code, bodyStr))
                    )
                }
                val json = JSONObject(bodyStr)
                val id = json.optString("id", "").trim()
                    .ifBlank { json.optJSONObject("comment")?.optString("id", "").orEmpty().trim() }
                if (id.isBlank()) {
                    return@withContext Result.failure(IllegalStateException("Server did not return a comment ID."))
                }
                Result.success(id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn("publishComment failed", e)
            Result.failure(e)
        }
    }

    override suspend fun deleteComment(postRemoteId: String, commentRemoteId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val cleanPostId = postRemoteId.removePrefix("pending:").trim()
            val cleanCommentId = commentRemoteId.removePrefix("pending:").trim()
            if (cleanPostId.isBlank() || cleanCommentId.isBlank()) return@withContext Result.success(Unit)
            if (!config.isValid) {
                return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
            }
            try {
                val request = Request.Builder()
                    .url("${config.normalizedBaseUrl}/posts/${encodedSegment(cleanPostId)}/comments/${encodedSegment(cleanCommentId)}")
                    .withCommonHeaders(includeAdminAuth = true)
                    .delete()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful && response.code != 404) {
                        return@withContext Result.failure(
                            handleErrorResponse(response.code, bodyStr)
                        )
                    }
                    Result.success(Unit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logWarn("deleteComment failed", e)
                Result.failure(e)
            }
        }

    override suspend fun updateCommentLikesCount(
        postRemoteId: String,
        commentRemoteId: String,
        newLikesCount: Int
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanPostId = postRemoteId.removePrefix("pending:").trim()
        val cleanCommentId = commentRemoteId.removePrefix("pending:").trim()
        if (cleanCommentId.isBlank()) return@withContext Result.success(Unit)
        if (!config.isValid) {
            return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
        }
        try {
            val isLike = newLikesCount > 0
            val endpoint = "${config.normalizedBaseUrl}/posts/${encodedSegment(cleanPostId)}/comments/${encodedSegment(cleanCommentId)}/like"
            val requestBuilder = Request.Builder()
                .url(endpoint)
                .withCommonHeaders()

            val request = if (isLike) {
                requestBuilder.post("".toRequestBody(jsonMediaType)).build()
            } else {
                requestBuilder.delete().build()
            }

            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful && response.code != 404) {
                    return@withContext Result.failure(
                        IllegalStateException(extractApiError(response.code, bodyStr))
                    )
                }
                Result.success(Unit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn("updateCommentLikesCount failed", e)
            Result.failure(e)
        }
    }

    override suspend fun recordPostShare(postRemoteId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanPostId = postRemoteId.removePrefix("pending:").trim()
        if (cleanPostId.isBlank()) return@withContext Result.success(Unit)
        if (!config.isValid) {
            return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
        }
        try {
            val endpoint = "${config.normalizedBaseUrl}/posts/${encodedSegment(cleanPostId)}/share"
            val request = Request.Builder()
                .url(endpoint)
                .withCommonHeaders()
                .post("".toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful && response.code != 404) {
                    return@withContext Result.failure(
                        IllegalStateException(extractApiError(response.code, bodyStr))
                    )
                }
                Result.success(Unit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn("recordPostShare failed", e)
            Result.failure(e)
        }
    }

    override suspend fun authenticateAdmin(
        username: String,
        password: String
    ): Result<AdminAuthResult> = withContext(Dispatchers.IO) {
        val cleanUser = username.trim()
        val cleanPass = password.trim()
        if (cleanUser.isBlank() || cleanPass.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Username and password are required."))
        }
        if (!config.isValid) {
            return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
        }

        try {
            val primaryEndpoint = "${config.normalizedBaseUrl}/admin/login"
            val fallbackEndpoint = "${config.normalizedBaseUrl}/api/admin/login"
            val payload = JSONObject().apply {
                put("username", cleanUser)
                put("password", cleanPass)
            }.toString()

            var request = Request.Builder()
                .url(primaryEndpoint)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            var response = httpClient.newCall(request).execute()
            if (response.code == 404) {
                response.close()
                request = Request.Builder()
                    .url(fallbackEndpoint)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .post(payload.toRequestBody(jsonMediaType))
                    .build()
                response = httpClient.newCall(request).execute()
            }

            response.use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errDetail = extractApiError(resp.code, bodyStr)
                    return@withContext Result.failure(IllegalStateException(errDetail))
                }

                val json = JSONObject(bodyStr)
                val token = json.optString("apiToken", "").ifBlank {
                    json.optString("api_token", "")
                }
                val returnedUser = json.optString("username", cleanUser)

                if (token.isBlank()) {
                    return@withContext Result.failure(IllegalStateException("Server response missing session token."))
                }

                config.apiKey = token
                Result.success(AdminAuthResult(username = returnedUser, apiToken = token))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn("authenticateAdmin failed", e)
            Result.failure(e)
        }
    }

    override suspend fun fetchRealtimeSync(sinceEventId: Long): Result<List<RealtimeChangeEvent>> = withContext(Dispatchers.IO) {
        if (!config.isValid) {
            return@withContext Result.failure(IllegalStateException("Database API URL is not configured."))
        }
        try {
            val endpoint = "${config.normalizedBaseUrl}/api/realtime/sync?since_event_id=$sinceEventId"
            val request = Request.Builder()
                .url(endpoint)
                .withCommonHeaders()
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException(extractApiError(response.code, bodyStr)))
                }

                val json = JSONObject(bodyStr)
                val changesArray = json.optJSONArray("changes") ?: JSONArray()
                val events = buildList {
                    for (i in 0 until changesArray.length()) {
                        val item = changesArray.optJSONObject(i) ?: continue
                        val eventId = item.optLong("eventId", 0L)
                        val tableName = item.optString("tableName", "")
                        val rowId = item.optString("rowId", "")
                        val action = item.optString("action", "")
                        val millis = item.optLong("createdAtMillis", 0L)
                        val postObj = item.optJSONObject("data")
                        val postDto = if (postObj != null) parsePostJson(postObj) else null
                        if (rowId.isNotBlank()) {
                            add(RealtimeChangeEvent(eventId, tableName, rowId, action, millis, postDto))
                        }
                    }
                }
                Result.success(events)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn("fetchRealtimeSync failed", e)
            Result.failure(e)
        }
    }

    override suspend fun revokeAdminSession(): Result<Unit> = withContext(Dispatchers.IO) {
        if (!config.isValid || !config.hasApiKey) {
            config.apiKey = ""
            return@withContext Result.success(Unit)
        }
        try {
            val endpoint = "${config.normalizedBaseUrl}/admin/logout"
            val request = Request.Builder()
                .url(endpoint)
                .withCommonHeaders(includeAdminAuth = true)
                .post("".toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(request).execute().use { _ ->
                config.apiKey = ""
                Result.success(Unit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            config.apiKey = ""
            logWarn("revokeAdminSession failed", e)
            Result.success(Unit)
        }
    }

    private fun extractJsonArray(rawBody: String, key: String): JSONArray {
        val trimmed = rawBody.trim()
        return if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            JSONObject(trimmed).optJSONArray(key) ?: JSONArray()
        }
    }

    private fun resolveAbsoluteMediaUrl(rawUrl: String): String {
        return MediaUploadUtils.resolveMediaUrl(rawUrl, config.normalizedBaseUrl)
    }

    private fun parsePostJson(obj: JSONObject): RemotePostDto? {
        val id = obj.optString("id", "").trim()
        if (id.isBlank()) return null
        return RemotePostDto(
            id = id,
            type = obj.optString("type", "POST").ifBlank { "POST" },
            authorName = obj.optString("authorName", ""),
            authorTitle = obj.optString("authorTitle", ""),
            authorAvatar = resolveAbsoluteMediaUrl(obj.optString("authorAvatar", "")),
            clientTimestamp = obj.optLong("clientTimestamp", 0L),
            title = obj.optString("title", ""),
            content = obj.optString("content", ""),
            imageUrl = resolveAbsoluteMediaUrl(obj.optString("imageUrl", "")),
            videoDuration = obj.optString("videoDuration", ""),
            videoTagline = obj.optString("videoTagline", ""),
            videoUrl = resolveAbsoluteMediaUrl(obj.optString("videoUrl", "")),
            category = obj.optString("category", "General").ifBlank { "General" },
            likesCount = obj.optLong("likesCount", 0L),
            commentsCount = obj.optLong("commentsCount", 0L),
            sharesCount = obj.optLong("sharesCount", 0L),
            createdAtMillis = obj.optLong("createdAtMillis", 0L)
        )
    }

    private fun parseCommentJson(obj: JSONObject, postRemoteId: String): RemoteCommentDto? {
        val id = obj.optString("id", "").trim()
        if (id.isBlank()) return null
        return RemoteCommentDto(
            id = id,
            postRemoteId = postRemoteId,
            authorName = obj.optString("authorName", "").ifBlank { "Community" },
            commentText = obj.optString("commentText", ""),
            clientTimestamp = obj.optLong("clientTimestamp", 0L),
            likesCount = obj.optLong("likesCount", 0L),
            parentRemoteId = obj.optString("parentRemoteId", ""),
            replyToAuthorName = obj.optString("replyToAuthorName", ""),
            createdAtMillis = obj.optLong("createdAtMillis", 0L)
        )
    }

    private fun handleErrorResponse(code: Int, bodyStr: String): Throwable {
        val errDetail = extractApiError(code, bodyStr)
        return if (code == 401) {
            UnauthenticatedException(401, errDetail)
        } else {
            IllegalStateException(errDetail)
        }
    }

    private fun extractApiError(code: Int, body: String): String {
        return try {
            val trimmed = body.trim()
            if (trimmed.isBlank()) return "HTTP $code"
            val json = JSONObject(trimmed)
            val detailObj = json.opt("detail")
            val detailStr = when (detailObj) {
                is JSONArray -> {
                    val messages = mutableListOf<String>()
                    for (i in 0 until detailObj.length()) {
                        val item = detailObj.optJSONObject(i)
                        val msg = item?.optString("msg") ?: item?.toString() ?: ""
                        val loc = item?.optJSONArray("loc")?.let { locArr ->
                            (0 until locArr.length()).map { locArr.optString(it) }.joinToString(".")
                        } ?: ""
                        if (msg.isNotBlank()) {
                            if (loc.isNotBlank()) messages.add("$loc: $msg") else messages.add(msg)
                        }
                    }
                    messages.joinToString("; ")
                }
                is JSONObject -> detailObj.optString("msg", detailObj.toString())
                else -> detailObj?.toString().orEmpty()
            }
            val msg = detailStr.ifBlank {
                json.optString("error", "").ifBlank { json.optString("message", "") }
            }
            if (msg.isNotBlank()) "HTTP $code: $msg" else "HTTP $code"
        } catch (_: Exception) {
            "HTTP $code"
        }
    }

    companion object {
        private const val TAG = "MariaDbPostsDataSource"

        private fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .connectionSpecs(listOf(okhttp3.ConnectionSpec.MODERN_TLS, okhttp3.ConnectionSpec.CLEARTEXT))
                .build()
        }
    }
}
