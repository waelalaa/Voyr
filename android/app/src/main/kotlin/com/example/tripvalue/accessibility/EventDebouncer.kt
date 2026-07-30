package com.example.tripvalue.accessibility

import android.os.SystemClock

/**
 * Coalesces duplicate accessibility refreshes using content hash and minimum interval.
 */
class EventDebouncer(
    private val minIntervalMs: Long = 60L
) {
    private var lastContentHash = 0
    private var lastProcessedAtMs = 0L

    /** @return true when this content should be processed (not a duplicate). */
    fun shouldProcess(contentHash: Int, nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (contentHash == lastContentHash && nowMs - lastProcessedAtMs < minIntervalMs) {
            return false
        }
        lastContentHash = contentHash
        lastProcessedAtMs = nowMs
        return true
    }

    fun reset() {
        lastContentHash = 0
        lastProcessedAtMs = 0L
    }
}
