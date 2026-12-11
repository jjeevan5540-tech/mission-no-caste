package com.vervenest.mnc.data

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class AdminOperationType {
    ADD_POSTER,
    ADD_IMAGE,
    ADD_VIDEO,
    PUBLISH_POST,
    PUBLISH_POSTER,
    PUBLISH_VIDEO
}

/**
 * Thread-safe, application-wide concurrency coordinator enforcing SINGLE-OPERATION EXECUTION
 * across all Admin Add and Publish operations in Mission No Caste (MNC).
 */
object AdminPublishingCoordinator {
    private const val TAG = "AdminPublishingCoordinator"
    private val mutex = Mutex()

    private val _isOperationActive = MutableStateFlow(false)
    val isOperationActive: StateFlow<Boolean> = _isOperationActive.asStateFlow()

    private val _activeOperation = MutableStateFlow<AdminOperationType?>(null)
    val activeOperation: StateFlow<AdminOperationType?> = _activeOperation.asStateFlow()

    /**
     * Attempts atomic acquisition of the global operation lock.
     * Returns true if acquired, or false if another operation is currently active.
     */
    suspend fun tryAcquire(type: AdminOperationType): Boolean {
        mutex.withLock {
            if (_isOperationActive.value) {
                Log.w(
                    TAG,
                    "Rejected operation '${type.name}'. Active operation '${_activeOperation.value?.name}' currently owns the lock."
                )
                return false
            }
            _isOperationActive.value = true
            _activeOperation.value = type
            Log.d(TAG, "Acquired global lock for operation '${type.name}'.")
            return true
        }
    }

    /**
     * Executes the given suspending block with guaranteed atomic lock acquisition and safe release.
     * Returns null if lock acquisition failed due to another active operation.
     */
    suspend fun <T> runWithLock(
        type: AdminOperationType,
        block: suspend () -> T
    ): T? {
        val acquired = tryAcquire(type)
        if (!acquired) return null

        try {
            return block()
        } finally {
            release(type)
        }
    }

    /**
     * Safely releases the lock for the given operation type.
     */
    suspend fun release(type: AdminOperationType) {
        mutex.withLock {
            if (_activeOperation.value == type || _isOperationActive.value) {
                Log.d(TAG, "Released global lock for operation '${type.name}'.")
                _isOperationActive.value = false
                _activeOperation.value = null
            }
        }
    }

    /**
     * Force resets the coordinator state (for testing or recovery).
     */
    suspend fun resetState() {
        mutex.withLock {
            _isOperationActive.value = false
            _activeOperation.value = null
            Log.d(TAG, "Reset coordinator state.")
        }
    }
}
