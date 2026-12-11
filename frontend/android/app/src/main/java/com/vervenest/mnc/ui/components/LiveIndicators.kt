package com.vervenest.mnc.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

internal val isTestEnvironment: Boolean
    get() {
        return try {
            android.os.Build.FINGERPRINT.contains("robolectric", ignoreCase = true) ||
            android.os.Build.HARDWARE == "robolectric" ||
            try { Class.forName("org.robolectric.Robolectric") != null } catch (_: Throwable) { false } ||
            try { Class.forName("androidx.compose.ui.test.junit4.AndroidComposeTestRule") != null } catch (_: Throwable) { false }
        } catch (_: Throwable) {
            false
        }
    }

@Composable
fun LivePulseDot(
    color: Color,
    modifier: Modifier = Modifier,
    dotSize: Dp = 7.dp
) {
    val isInspection = LocalInspectionMode.current || isTestEnvironment
    val haloScale: Float
    val haloAlpha: Float

    if (isInspection) {
        haloScale = 1.5f
        haloAlpha = 0.35f
    } else {
        val transition = rememberInfiniteTransition(label = "livePulse")
        val scaleState by transition.animateFloat(
            initialValue = 1f,
            targetValue = 2.3f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "haloScale"
        )
        val alphaState by transition.animateFloat(
            initialValue = 0.65f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "haloAlpha"
        )
        haloScale = scaleState
        haloAlpha = alphaState
    }

    Box(
        modifier = modifier.size(dotSize * 2.4f),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(dotSize)
                .graphicsLayer {
                    scaleX = haloScale
                    scaleY = haloScale
                    alpha = haloAlpha
                }
                .clip(CircleShape)
                .background(color)
        )
        Box(
            modifier = Modifier
                .size(dotSize)
                .clip(CircleShape)
                .background(color)
        )
    }
}

@Composable
fun rememberLiveClockMillis(intervalMs: Long = 5_000L): State<Long> {
    val isInspection = LocalInspectionMode.current || isTestEnvironment
    return produceState(initialValue = System.currentTimeMillis(), key1 = intervalMs) {
        if (!isInspection) {
            while (true) {
                delay(intervalMs)
                value = System.currentTimeMillis()
            }
        }
    }
}

fun formatRelativeTime(
    timestampMs: Long,
    nowMs: Long = System.currentTimeMillis(),
    fallback: String = "Just now"
): String {
    if (timestampMs <= 0L) return fallback
    val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
    val diffSec = diffMs / 1000L
    val diffMin = diffSec / 60L
    val diffHr = diffMin / 60L
    val diffDays = diffHr / 24L

    return when {
        diffSec < 10L -> "Just now"
        diffSec < 60L -> "${diffSec}s ago"
        diffMin < 60L -> "${diffMin}m ago"
        diffHr < 24L -> "${diffHr}h ago"
        diffDays < 7L -> "${diffDays}d ago"
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(timestampMs))
    }
}
