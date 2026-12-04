package com.example.ui.components

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

private val directVideoExtensions = listOf(".mp4", ".mov", ".mkv", ".webm", ".3gp", ".m4v")

fun isLocalOrDirectVideo(url: String): Boolean {
    val clean = url.trim().lowercase()
    return clean.startsWith("content://") ||
        clean.startsWith("file://") ||
        clean.startsWith("/") ||
        clean.contains("ik.imagekit.io") ||
        clean.contains("res.cloudinary.com") ||
        clean.contains("firebasestorage.googleapis.com") ||
        clean.contains("storage.googleapis.com") ||
        directVideoExtensions.any { ext ->
            clean.endsWith(ext) || clean.contains("$ext?") || clean.contains("$ext%")
        }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun RealTimeVideoPlayer(
    videoUrl: String,
    modifier: Modifier = Modifier
) {
    val cleanUrl = videoUrl.trim()
    val isDirectVideo = isLocalOrDirectVideo(cleanUrl)
    val context = LocalContext.current

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(220.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black)
            .testTag("real_time_video_player"),
        contentAlignment = Alignment.Center
    ) {
        key(cleanUrl) {
            if (isDirectVideo) {
                val exoPlayer = remember(cleanUrl) {
                    ExoPlayer.Builder(context).build().apply {
                        setMediaItem(MediaItem.fromUri(cleanUrl))
                        repeatMode = Player.REPEAT_MODE_ONE
                        playWhenReady = true
                        prepare()
                    }
                }

                DisposableEffect(exoPlayer) {
                    onDispose {
                        exoPlayer.release()
                    }
                }

                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            useController = true
                            player = exoPlayer
                        }
                    },
                    update = { view ->
                        if (view.player !== exoPlayer) {
                            view.player = exoPlayer
                        }
                    },
                    onRelease = { view ->
                        view.player = null
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val videoId = when {
                    cleanUrl.contains("v=") -> cleanUrl.substringAfter("v=").substringBefore("&")
                    cleanUrl.contains("youtu.be/") -> cleanUrl.substringAfter("youtu.be/").substringBefore("?")
                    cleanUrl.contains("/embed/") -> cleanUrl.substringAfter("/embed/").substringBefore("?")
                    else -> "S_8qM8QOn_0"
                }

                val embedUrl = "https://www.youtube.com/embed/$videoId?autoplay=1&playsinline=1&controls=1&enablejsapi=1&rel=0&modestbranding=1"

                val webView = remember(embedUrl) {
                    try {
                        val cacheBase = java.io.File(context.cacheDir, "WebView/Default/HTTP Cache/Code Cache")
                        java.io.File(cacheBase, "wasm").mkdirs()
                        java.io.File(cacheBase, "js").mkdirs()
                    } catch (_: Exception) {}

                    WebView(context).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            loadWithOverviewMode = true
                            useWideViewPort = true
                            mediaPlaybackRequiresUserGesture = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            allowFileAccess = true
                            allowContentAccess = true
                            cacheMode = WebSettings.LOAD_DEFAULT
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onPermissionRequest(request: PermissionRequest?) {
                                request?.grant(request.resources)
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            @Deprecated("Deprecated in Java")
                            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                                if (url == null) return false
                                if (url.startsWith("intent:") || url.startsWith("vnd.youtube:") || url.startsWith("market:")) {
                                    return true
                                }
                                return false
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val url = request?.url?.toString() ?: return false
                                if (url.startsWith("intent:") || url.startsWith("vnd.youtube:") || url.startsWith("market:")) {
                                    return true
                                }
                                return false
                            }
                        }

                        loadUrl(embedUrl, mapOf("Referer" to "https://www.youtube.com"))
                    }
                }

                DisposableEffect(webView) {
                    onDispose {
                        webView.stopLoading()
                        webView.onPause()
                        webView.destroy()
                    }
                }

                AndroidView(
                    factory = { webView },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}
