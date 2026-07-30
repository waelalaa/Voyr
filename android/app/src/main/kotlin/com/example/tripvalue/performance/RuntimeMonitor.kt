package com.example.tripvalue.performance

import android.util.Log

/**
 * Tracks OCR frame durations and triggers tier adjustment via [PerformanceOptimizer].
 */
object RuntimeMonitor {
    private const val TAG = "TripValuePerfOpt"
    private const val WINDOW_SIZE = 12
    private const val SLOW_FRAME_MS = 900L
    private const val FAST_FRAME_MS = 350L
    private const val DOWNGRADE_SLOW_RATIO = 0.55f
    private const val UPGRADE_FAST_RATIO = 0.75f

    private val recentDurationsMs = ArrayDeque<Long>(WINDOW_SIZE)
    private var downgradeStreak = 0
    private var upgradeStreak = 0

    fun recordOcrFrameDuration(durationMs: Long) {
        if (recentDurationsMs.size >= WINDOW_SIZE) {
            recentDurationsMs.removeFirst()
        }
        recentDurationsMs.addLast(durationMs)
        Log.d(TAG, "RuntimeMonitor ocrFrameMs=$durationMs window=${recentDurationsMs.size}")
        PerformanceOptimizer.adjustIfNeeded(this)
        AdaptivePerformanceEngine.adjustFromRuntime(this)
    }

    internal fun averageDurationMs(): Long {
        if (recentDurationsMs.isEmpty()) return 0L
        return recentDurationsMs.sum() / recentDurationsMs.size
    }

    internal fun slowFrameRatio(): Float {
        if (recentDurationsMs.isEmpty()) return 0f
        val slow = recentDurationsMs.count { it >= SLOW_FRAME_MS }
        return slow.toFloat() / recentDurationsMs.size
    }

    internal fun fastFrameRatio(): Float {
        if (recentDurationsMs.isEmpty()) return 0f
        val fast = recentDurationsMs.count { it <= FAST_FRAME_MS }
        return fast.toFloat() / recentDurationsMs.size
    }

    internal fun hasEnoughSamples(): Boolean = recentDurationsMs.size >= 6

    internal fun noteDowngradeAttempt(success: Boolean) {
        downgradeStreak = if (success) downgradeStreak + 1 else 0
        upgradeStreak = 0
    }

    internal fun noteUpgradeAttempt(success: Boolean) {
        upgradeStreak = if (success) upgradeStreak + 1 else 0
        downgradeStreak = 0
    }

    internal fun resetForTests() {
        recentDurationsMs.clear()
        downgradeStreak = 0
        upgradeStreak = 0
    }
}
