package com.example.tripvalue.performance

/**
 * Flags for reducing non-critical background work on constrained devices.
 */
data class CPUOptimizerSettings(
    val reduceBackgroundWork: Boolean,
    val deferDebugScreenshots: Boolean,
    val lengthenIdleScanInterval: Boolean
) {
    companion object {
        fun forTier(tier: PerformanceTier): CPUOptimizerSettings = when (tier) {
            PerformanceTier.LOW -> CPUOptimizerSettings(
                reduceBackgroundWork = true,
                deferDebugScreenshots = true,
                lengthenIdleScanInterval = true
            )
            PerformanceTier.MEDIUM -> CPUOptimizerSettings(
                reduceBackgroundWork = true,
                deferDebugScreenshots = false,
                lengthenIdleScanInterval = true
            )
            PerformanceTier.HIGH -> CPUOptimizerSettings(
                reduceBackgroundWork = false,
                deferDebugScreenshots = false,
                lengthenIdleScanInterval = false
            )
            PerformanceTier.FLAGSHIP -> CPUOptimizerSettings(
                reduceBackgroundWork = false,
                deferDebugScreenshots = false,
                lengthenIdleScanInterval = false
            )
        }
    }
}

object CPUOptimizer {
    @Volatile
    private var settings: CPUOptimizerSettings = CPUOptimizerSettings(
        reduceBackgroundWork = false,
        deferDebugScreenshots = false,
        lengthenIdleScanInterval = false
    )

    fun apply(tier: PerformanceTier) {
        settings = CPUOptimizerSettings.forTier(tier)
    }

    fun shouldReduceBackgroundWork(): Boolean = settings.reduceBackgroundWork

    fun shouldDeferDebugScreenshots(): Boolean = settings.deferDebugScreenshots

    fun shouldLengthenIdleScanInterval(): Boolean = settings.lengthenIdleScanInterval

    internal fun resetForTests() {
        settings = CPUOptimizerSettings.forTier(PerformanceTier.MEDIUM)
    }
}
