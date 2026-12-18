package com.vervenest.mnc.data

import android.content.Context
import android.content.SharedPreferences

data class ComposerDraft(
    val title: String = "",
    val content: String = "",
    val category: String = "General",
    val imageUrl: String = "",
    val videoUrl: String = "",
    val videoDuration: String = ""
) {
    val hasContent: Boolean
        get() = title.isNotBlank() || content.isNotBlank() || imageUrl.isNotBlank() || videoUrl.isNotBlank()
}

object ComposerDraftManager {
    private const val PREFS_NAME = "_composer_draft_prefs"
    private const val KEY_TITLE = "draft_title"
    private const val KEY_CONTENT = "draft_content"
    private const val KEY_CATEGORY = "draft_category"
    private const val KEY_IMAGE_URL = "draft_image_url"
    private const val KEY_VIDEO_URL = "draft_video_url"
    private const val KEY_VIDEO_DURATION = "draft_video_duration"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun saveDraft(
        context: Context,
        title: String,
        content: String,
        category: String,
        imageUrl: String,
        videoUrl: String,
        videoDuration: String
    ) {
        getPrefs(context).edit()
            .putString(KEY_TITLE, title.trim())
            .putString(KEY_CONTENT, content.trim())
            .putString(KEY_CATEGORY, category.ifBlank { "General" })
            .putString(KEY_IMAGE_URL, imageUrl.trim())
            .putString(KEY_VIDEO_URL, videoUrl.trim())
            .putString(KEY_VIDEO_DURATION, videoDuration.trim())
            .apply()
    }

    fun getDraft(context: Context): ComposerDraft {
        val prefs = getPrefs(context)
        return ComposerDraft(
            title = prefs.getString(KEY_TITLE, "").orEmpty(),
            content = prefs.getString(KEY_CONTENT, "").orEmpty(),
            category = prefs.getString(KEY_CATEGORY, "General").orEmpty(),
            imageUrl = prefs.getString(KEY_IMAGE_URL, "").orEmpty(),
            videoUrl = prefs.getString(KEY_VIDEO_URL, "").orEmpty(),
            videoDuration = prefs.getString(KEY_VIDEO_DURATION, "").orEmpty()
        )
    }

    fun clearDraft(context: Context) {
        getPrefs(context).edit().clear().apply()
    }
}
