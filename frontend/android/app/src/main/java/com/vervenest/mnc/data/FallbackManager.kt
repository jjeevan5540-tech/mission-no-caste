package com.vervenest.mnc.data

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

class FallbackManager(
    private val maxAttempts: Int = 3,
    private val timeoutMs: Long = 15_000,
    private val cooldownMs: Long = 30_000
) {
    private var fallbackSince: Long? = null

    val isInFallbackMode: Boolean
        get() {
            val since = fallbackSince ?: return false
            return SystemClock.elapsedRealtime() - since < cooldownMs
        }

    suspend fun <T> execute(
        primary: suspend () -> T,
        fallback: suspend () -> T
    ): T {
        // Stay in fallback during the cooldown, then try primary again
        fallbackSince?.let {
            if (SystemClock.elapsedRealtime() - it < cooldownMs) {
                Log.d("FALLBACK", "In cooldown period (${cooldownMs / 1000}s). Serving fallback data.")
                return fallback()
            }
        }

        for (attempt in 1..maxAttempts) {
            try {
                val result = withTimeout(timeoutMs) { primary() }
                if (fallbackSince != null) {
                    Log.d("FALLBACK", "Primary execution succeeded. Recovered from fallback mode.")
                }
                fallbackSince = null
                return result
            } catch (e: TimeoutCancellationException) {
                Log.e("FALLBACK", "Attempt $attempt timed out after $timeoutMs ms", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("FALLBACK", "Attempt $attempt failed: ${e.message}", e)
            }
            if (attempt < maxAttempts) delay(1_000L * attempt)
        }

        fallbackSince = SystemClock.elapsedRealtime()
        Log.e("FALLBACK", "All $maxAttempts attempts failed. Entering fallback mode for ${cooldownMs / 1000}s.")
        return fallback()
    }
}
