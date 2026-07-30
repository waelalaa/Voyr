package com.example.tripvalue.accessibility

import android.os.SystemClock
import com.example.tripvalue.profiling.RidePipelineProfiler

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

    fun setMinIntervalMs(ms: Long) {
        minIntervalMs = ms.coerceAtLeast(20L)
    }

    /** @return true when this content should be processed (not a duplicate). */
    fun shouldProcess(contentHash: Int, nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (contentHash == lastContentHash && nowMs - lastProcessedAtMs < minIntervalMs) {
            RidePipelineProfiler.incrementDebouncerSkips()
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
