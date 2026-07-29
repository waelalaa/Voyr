package com.example.tripvalue.performance

import android.util.Log

/**
 * Tier-based fare retry crop scales and dp offsets.
 */
data class RetryStrategy(
    val scaleFactors: List<Float>,
    val offsetsDp: List<Int>
) {
    fun logSummary(): String =
        "scales=$scaleFactors offsetsDp=$offsetsDp combinations=${scaleFactors.size * offsetsDp.size * offsetsDp.size}"

    companion object {
        private const val TAG = "TripValueRetryStrategy"

        private val FULL_SCALES = listOf(1.0f, 1.1f, 1.2f, 1.3f)
        private val FULL_OFFSETS = listOf(-10, -5, 0, 5, 10)

        fun forTier(tier: PerformanceTier): RetryStrategy = when (tier) {
            PerformanceTier.LOW -> RetryStrategy(
                scaleFactors = listOf(1.0f),
                offsetsDp = listOf(0)
            )
            PerformanceTier.MEDIUM -> RetryStrategy(
                scaleFactors = listOf(1.0f, 1.1f),
                offsetsDp = listOf(0, 5)
            )
            PerformanceTier.HIGH -> RetryStrategy(
                scaleFactors = listOf(1.0f, 1.1f, 1.2f),
                offsetsDp = listOf(-5, 0, 5)
            )
            PerformanceTier.FLAGSHIP -> RetryStrategy(
                scaleFactors = FULL_SCALES,
                offsetsDp = FULL_OFFSETS
            )
        }

        /** Defaults matching legacy RetryEngine constants when performance module unavailable. */
        fun legacyDefault(): RetryStrategy = RetryStrategy(
            scaleFactors = FULL_SCALES,
            offsetsDp = FULL_OFFSETS
        )

        fun logSelected(strategy: RetryStrategy, tier: PerformanceTier) {
            Log.d(TAG, "RetryStrategy tier=$tier ${strategy.logSummary()}")
        }
    }
}
