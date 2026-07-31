package com.example.tripvalue.accessibility

import android.os.SystemClock

/**
 * Coalesces duplicate accessibility refreshes using content hash and minimum interval.
 */
class EventDebouncer(
    minIntervalMs: Long = 60L
) {
    @Volatile
    private var minIntervalMs: Long = minIntervalMs

    private var lastContentHash = 0
    private var lastProcessedAtMs = 0L

    fun configureMinIntervalMs(intervalMs: Long) {
        minIntervalMs = intervalMs.coerceAtLeast(0L)
    }

    fun getMinIntervalMs(): Long = minIntervalMs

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
