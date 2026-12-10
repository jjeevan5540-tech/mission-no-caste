package com.vervenest.mnc.data

enum class DuplicateMatchType {
    NONE,
    DUPLICATE_POSTER,
    DUPLICATE_VIDEO,
    DUPLICATE_CONTENT,
    DUPLICATE_HEADLINE
}

data class DuplicateMatch(
    val isDuplicate: Boolean = false,
    val matchedPostId: Long? = null,
    val matchType: DuplicateMatchType = DuplicateMatchType.NONE,
    val reason: String = ""
)

sealed class CreatePostResult {
    data class Created(
        val postId: Long,
        val syncedToRemote: Boolean = false,
        val cloudError: String? = null
    ) : CreatePostResult() {
        val syncedToFirestore: Boolean get() = syncedToRemote
    }
    data class DuplicateBlocked(val match: DuplicateMatch) : CreatePostResult()
    data class SyncError(val reason: String) : CreatePostResult()
}

object DuplicatePostChecker {

    private val whitespaceRegex = Regex("\\s+")
    private val deterministicMediaTokenRegex = Regex("(poster|video)_[0-9a-fA-F]{16}", RegexOption.IGNORE_CASE)

    fun normalizeText(value: String): String {
        return value.trim().replace(whitespaceRegex, " ").lowercase()
    }

    /**
     * Extracts a stable media token so deterministic persisted files
     * (e.g. poster_<sha16>.jpg), uploaded server media URLs
     * (e.g. .../poster_<sha16>_abc123.jpg), or YouTube IDs match reliably across uploads.
     */
    fun mediaFingerprint(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return ""
        val lower = trimmed.lowercase()
        // Match deterministic composer_media & cloud filenames: poster_<sha16>[_suffix].ext or video_<sha16>[_suffix].ext
        val fileName = lower.substringAfterLast('/').substringBefore('?')
        deterministicMediaTokenRegex.find(fileName)?.let { return it.value }
        if ((fileName.startsWith("poster_") || fileName.startsWith("video_")) && fileName.contains('.')) {
            return fileName.substringBeforeLast('.')
        }
        // Match YouTube video IDs if present
        if (lower.contains("youtube.com/") || lower.contains("youtu.be/")) {
            val ytId = when {
                trimmed.contains("v=") -> trimmed.substringAfter("v=").substringBefore("&")
                trimmed.contains("youtu.be/") -> trimmed.substringAfter("youtu.be/").substringBefore("?")
                trimmed.contains("/embed/") -> trimmed.substringAfter("/embed/").substringBefore("?")
                else -> ""
            }
            if (ytId.isNotBlank()) return "yt:$ytId"
        }
        return trimmed
    }

    fun check(
        title: String,
        content: String,
        imageUrl: String,
        videoUrl: String,
        existingPosts: List<PostEntity>
    ): DuplicateMatch {
        if (existingPosts.isEmpty()) return DuplicateMatch()

        val imageKey = mediaFingerprint(imageUrl)
        val videoKey = mediaFingerprint(videoUrl)
        val normalizedContent = normalizeText(content)
        val normalizedTitle = normalizeText(title)

        // 1. Check duplicate poster / image
        if (imageKey.isNotBlank()) {
            val matched = existingPosts.firstOrNull { post ->
                val existingImageKey = mediaFingerprint(post.imageUrl)
                existingImageKey.isNotBlank() && existingImageKey == imageKey
            }
            if (matched != null) {
                return DuplicateMatch(
                    isDuplicate = true,
                    matchedPostId = matched.id,
                    matchType = DuplicateMatchType.DUPLICATE_POSTER,
                    reason = "Duplicate poster image detected — this poster is already in the feed."
                )
            }
        }

        // 2. Check duplicate video
        if (videoKey.isNotBlank()) {
            val matched = existingPosts.firstOrNull { post ->
                val existingVideoKey = mediaFingerprint(post.videoUrl)
                existingVideoKey.isNotBlank() && existingVideoKey == videoKey
            }
            if (matched != null) {
                return DuplicateMatch(
                    isDuplicate = true,
                    matchedPostId = matched.id,
                    matchType = DuplicateMatchType.DUPLICATE_VIDEO,
                    reason = "Duplicate video detected — this video is already posted in the feed."
                )
            }
        }

        // 3. Check duplicate text content
        if (normalizedContent.isNotBlank()) {
            val matched = existingPosts.firstOrNull { post ->
                normalizeText(post.content) == normalizedContent
            }
            if (matched != null) {
                return DuplicateMatch(
                    isDuplicate = true,
                    matchedPostId = matched.id,
                    matchType = DuplicateMatchType.DUPLICATE_CONTENT,
                    reason = "Duplicate content detected — a post with this exact text already exists."
                )
            }
        }

        // 4. Check duplicate headline when only headline is provided
        if (normalizedTitle.isNotBlank() && normalizedContent.isBlank() && imageKey.isBlank() && videoKey.isBlank()) {
            val matched = existingPosts.firstOrNull { post ->
                normalizeText(post.title) == normalizedTitle
            }
            if (matched != null) {
                return DuplicateMatch(
                    isDuplicate = true,
                    matchedPostId = matched.id,
                    matchType = DuplicateMatchType.DUPLICATE_HEADLINE,
                    reason = "Duplicate headline detected — a post with this title already exists."
                )
            }
        }

        return DuplicateMatch()
    }
}
