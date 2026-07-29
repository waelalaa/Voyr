package com.example.tripvalue.performance

import android.util.Log

/**
 * Tier-based OCR tuning. Does not alter fare validation — only retry budget and scan scope.
 */
data class OCRStrategy(
    val maxRetries: Int,
    val useFullScreenScan: Boolean,
    val cropScale: Float,
    val useCachedCalibrationFirst: Boolean
) {
    fun logSummary(): String =
        "maxRetries=$maxRetries fullScreen=$useFullScreenScan cropScale=$cropScale " +
            "cachedCalibrationFirst=$useCachedCalibrationFirst"

    companion object {
        private const val TAG = "TripValueOCRStrategy"

        fun forTier(tier: PerformanceTier): OCRStrategy = when (tier) {
            PerformanceTier.LOW -> OCRStrategy(
                maxRetries = 1,
                useFullScreenScan = false,
                cropScale = 0.85f,
                useCachedCalibrationFirst = true
            )
            PerformanceTier.MEDIUM -> OCRStrategy(
                maxRetries = 2,
                useFullScreenScan = true,
                cropScale = 0.95f,
                useCachedCalibrationFirst = true
            )
            PerformanceTier.HIGH -> OCRStrategy(
                maxRetries = 4,
                useFullScreenScan = true,
                cropScale = 1.0f,
                useCachedCalibrationFirst = true
            )
            PerformanceTier.FLAGSHIP -> OCRStrategy(
                maxRetries = 6,
                useFullScreenScan = true,
                cropScale = 1.0f,
                useCachedCalibrationFirst = false
            )
        }

        fun logSelected(strategy: OCRStrategy, tier: PerformanceTier) {
            Log.d(TAG, "OCRStrategy tier=$tier ${strategy.logSummary()}")
        }
    }
}
