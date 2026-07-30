package com.example.tripvalue.performance

import android.util.Log

/**
 * Tier-based runtime settings and adaptive downgrade/upgrade driven by [RuntimeMonitor].
 */
object PerformanceOptimizer {
    private const val TAG = "TripValuePerfOpt"

    data class Settings(
        val tier: PerformanceTier,
        val ocrStrategy: OCRStrategy,
        val retryStrategy: RetryStrategy,
        val cpuSettings: CPUOptimizerSettings,
        val idleScanIntervalMs: Long,
        val overlayScanIntervalMs: Long,
        val noCardScanIntervalMs: Long
    )

    @Volatile
    private var currentTier: PerformanceTier = PerformanceTier.MEDIUM

    @Volatile
    private var settings: Settings = buildSettings(PerformanceTier.MEDIUM)

    fun apply(profile: PerformanceProfile) {
        currentTier = profile.tier
        settings = buildSettings(profile.tier)
        CPUOptimizer.apply(profile.tier)
        Log.d(TAG, "PerformanceOptimizer applied tier=${profile.tier} ${settings.ocrStrategy.logSummary()}")
    }

    fun getSettings(): Settings = settings

    fun getOcrStrategy(): OCRStrategy = settings.ocrStrategy

    fun getRetryStrategy(): RetryStrategy = settings.retryStrategy

    fun getCurrentTier(): PerformanceTier = currentTier

    fun adjustIfNeeded(monitor: RuntimeMonitor = RuntimeMonitor) {
        if (!monitor.hasEnoughSamples()) return

        val slowRatio = monitor.slowFrameRatio()
        val fastRatio = monitor.fastFrameRatio()
        val avgMs = monitor.averageDurationMs()

        when {
            slowRatio >= DOWNGRADE_SLOW_RATIO && currentTier != PerformanceTier.LOW -> {
                val next = downgrade(currentTier)
                if (next != currentTier) {
                    currentTier = next
                    settings = buildSettings(next)
                    CPUOptimizer.apply(next)
                    monitor.noteDowngradeAttempt(true)
                    Log.w(
                        TAG,
                        "Runtime downgrade tier=$next avgMs=$avgMs slowRatio=$slowRatio"
                    )
                    PerformanceManager.refreshAdaptiveParams()
                }
            }
            fastRatio >= UPGRADE_FAST_RATIO && currentTier != PerformanceTier.FLAGSHIP -> {
                val next = upgrade(currentTier)
                if (next != currentTier) {
                    currentTier = next
                    settings = buildSettings(next)
                    CPUOptimizer.apply(next)
                    monitor.noteUpgradeAttempt(true)
                    Log.i(
                        TAG,
                        "Runtime upgrade tier=$next avgMs=$avgMs fastRatio=$fastRatio"
                    )
                    PerformanceManager.refreshAdaptiveParams()
                }
            }
            else -> {
                monitor.noteDowngradeAttempt(false)
                monitor.noteUpgradeAttempt(false)
            }
        }
    }

    private fun downgrade(tier: PerformanceTier): PerformanceTier = when (tier) {
        PerformanceTier.FLAGSHIP -> PerformanceTier.HIGH
        PerformanceTier.HIGH -> PerformanceTier.MEDIUM
        PerformanceTier.MEDIUM -> PerformanceTier.LOW
        PerformanceTier.LOW -> PerformanceTier.LOW
    }

    private fun upgrade(tier: PerformanceTier): PerformanceTier = when (tier) {
        PerformanceTier.LOW -> PerformanceTier.MEDIUM
        PerformanceTier.MEDIUM -> PerformanceTier.HIGH
        PerformanceTier.HIGH -> PerformanceTier.FLAGSHIP
        PerformanceTier.FLAGSHIP -> PerformanceTier.FLAGSHIP
    }

    private fun buildSettings(tier: PerformanceTier): Settings {
        val ocr = OCRStrategy.forTier(tier)
        val retry = RetryStrategy.forTier(tier)
        val cpu = CPUOptimizerSettings.forTier(tier)
        val (idle, overlay, noCard) = scanIntervalsFor(tier)
        return Settings(
            tier = tier,
            ocrStrategy = ocr,
            retryStrategy = retry,
            cpuSettings = cpu,
            idleScanIntervalMs = idle,
            overlayScanIntervalMs = overlay,
            noCardScanIntervalMs = noCard
        )
    }

    private fun scanIntervalsFor(tier: PerformanceTier): Triple<Long, Long, Long> = when (tier) {
        PerformanceTier.LOW -> Triple(180L, 140L, 320L)
        PerformanceTier.MEDIUM -> Triple(150L, 120L, 260L)
        PerformanceTier.HIGH -> Triple(130L, 100L, 240L)
        PerformanceTier.FLAGSHIP -> Triple(120L, 100L, 220L)
    }

    internal fun resetForTests() {
        currentTier = PerformanceTier.MEDIUM
        settings = buildSettings(PerformanceTier.MEDIUM)
        CPUOptimizer.resetForTests()
    }

    private const val DOWNGRADE_SLOW_RATIO = 0.55f
    private const val UPGRADE_FAST_RATIO = 0.75f
}
