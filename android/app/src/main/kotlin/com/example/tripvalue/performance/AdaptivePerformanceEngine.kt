package com.example.tripvalue.performance

import android.os.Process
import android.util.Log
import com.example.tripvalue.device.DeviceProfile

/**
 * Device-adaptive latency tuning facade. Classification uses RAM, CPU cores,
 * benchmark score, and screen height — never device model names.
 */
object AdaptivePerformanceEngine {
    const val TAG = "TripValuePerfAdapt"

    data class Params(
        val tier: PerformanceTier,
        val isCompactScreen: Boolean,
        val debounceMs: Long,
        val stabilityGateQuietMs: Long,
        val stabilityOfferCardQuietMs: Long,
        val stabilityBurstThreshold: Int,
        val ocrMinIntervalMs: Long,
        val ocrMaxRetriesPerSession: Int,
        val eagerDetectionEnabled: Boolean,
        val threadPriority: Int,
        val skipOcrWhenA11yFresh: Boolean,
        val idleScanIntervalMs: Long,
        val overlayScanIntervalMs: Long,
        val noCardScanIntervalMs: Long,
        val runtimeOcrIntervalNudgeMs: Long = 0L
    ) {
        fun effectiveOcrMinIntervalMs(): Long =
            (ocrMinIntervalMs + runtimeOcrIntervalNudgeMs).coerceIn(
                ocrMinIntervalMs - MAX_INTERVAL_DECREASE_MS,
                ocrMinIntervalMs + MAX_INTERVAL_INCREASE_MS
            )

        fun effectiveIdleScanIntervalMs(): Long =
            maxOf(idleScanIntervalMs, effectiveOcrMinIntervalMs())

        fun effectiveNoCardScanIntervalMs(): Long =
            maxOf(noCardScanIntervalMs, effectiveOcrMinIntervalMs() + 40L)

        fun logSummary(): String = buildString {
            append("tier=$tier compact=$isCompactScreen ")
            append("debounce=${debounceMs}ms stabilityQuiet=${stabilityGateQuietMs}ms ")
            append("stabilityOfferQuiet=${stabilityOfferCardQuietMs}ms ")
            append("burst=$stabilityBurstThreshold ")
            append("ocrMin=${effectiveOcrMinIntervalMs()}ms(max=$ocrMaxRetriesPerSession) ")
            append("eager=$eagerDetectionEnabled skipOcrA11y=$skipOcrWhenA11yFresh ")
            append("threadPri=$threadPriority ")
            append("scan idle=${effectiveIdleScanIntervalMs()} overlay=$overlayScanIntervalMs ")
            append("noCard=${effectiveNoCardScanIntervalMs()} ")
            if (runtimeOcrIntervalNudgeMs != 0L) {
                append("runtimeNudge=${runtimeOcrIntervalNudgeMs}ms ")
            }
        }
    }

    private const val MAX_INTERVAL_INCREASE_MS = 140L
    private const val MAX_INTERVAL_DECREASE_MS = 50L
    private const val SLOW_AVG_MS = 520L
    private const val VERY_SLOW_AVG_MS = 720L
    private const val FAST_AVG_MS = 280L
    private const val INTERVAL_NUDGE_UP_MS = 35L
    private const val INTERVAL_NUDGE_DOWN_MS = 15L

    @Volatile
    private var currentParams: Params? = null

    fun build(profile: PerformanceProfile, device: DeviceProfile): Params {
        val compact = device.isCompactScreen()
        val base = baseForTier(profile.tier, compact)
        currentParams = base
        logParams(base, reason = "initial")
        return base
    }

    fun current(): Params? = currentParams

    fun refresh(profile: PerformanceProfile, device: DeviceProfile, preserveRuntimeNudge: Boolean = true) {
        val nudge = if (preserveRuntimeNudge) currentParams?.runtimeOcrIntervalNudgeMs ?: 0L else 0L
        val rebuilt = baseForTier(profile.tier, device.isCompactScreen())
            .copy(runtimeOcrIntervalNudgeMs = nudge.coerceIn(-MAX_INTERVAL_DECREASE_MS, MAX_INTERVAL_INCREASE_MS))
        currentParams = rebuilt
        logParams(rebuilt, reason = "refresh")
    }

    fun adjustFromRuntime(monitor: RuntimeMonitor = RuntimeMonitor) {
        val params = currentParams ?: return
        if (!monitor.hasEnoughSamples()) return

        val avgMs = monitor.averageDurationMs()
        val currentNudge = params.runtimeOcrIntervalNudgeMs
        val newNudge = when {
            avgMs >= VERY_SLOW_AVG_MS && monitor.slowFrameRatio() >= 0.45f ->
                (currentNudge + INTERVAL_NUDGE_UP_MS).coerceAtMost(MAX_INTERVAL_INCREASE_MS)
            avgMs >= SLOW_AVG_MS && monitor.slowFrameRatio() >= 0.35f ->
                (currentNudge + INTERVAL_NUDGE_UP_MS / 2).coerceAtMost(MAX_INTERVAL_INCREASE_MS)
            avgMs <= FAST_AVG_MS && monitor.fastFrameRatio() >= 0.65f ->
                (currentNudge - INTERVAL_NUDGE_DOWN_MS).coerceAtLeast(-MAX_INTERVAL_DECREASE_MS)
            else -> currentNudge
        }
        if (newNudge == currentNudge) return

        val adjusted = params.copy(runtimeOcrIntervalNudgeMs = newNudge)
        currentParams = adjusted
        Log.i(
            TAG,
            "Runtime interval adjust avgOcrMs=$avgMs slowRatio=${monitor.slowFrameRatio()} " +
                "fastRatio=${monitor.fastFrameRatio()} nudge=${newNudge}ms " +
                "effectiveOcrMin=${adjusted.effectiveOcrMinIntervalMs()}ms"
        )
    }

    fun logParams(params: Params, reason: String) {
        Log.i(TAG, "Adaptive params ($reason) ${params.logSummary()}")
    }

    internal fun resetForTests() {
        currentParams = null
    }

    private fun baseForTier(tier: PerformanceTier, compact: Boolean): Params {
        val debounceMs: Long
        val stabilityQuietMs: Long
        val stabilityOfferQuietMs: Long
        val burstThreshold: Int
        val ocrMinIntervalMs: Long
        val maxRetries: Int
        val eager: Boolean
        val threadPriority: Int
        val skipOcr: Boolean
        val idle: Long
        val overlay: Long
        val noCard: Long

        when (tier) {
            PerformanceTier.LOW -> {
                debounceMs = if (compact) 35L else 45L
                stabilityQuietMs = if (compact) 55L else 75L
                stabilityOfferQuietMs = if (compact) 38L else 45L
                burstThreshold = if (compact) 12 else 10
                ocrMinIntervalMs = if (compact) 300L else 260L
                maxRetries = if (compact) 2 else 3
                eager = compact
                threadPriority = Process.THREAD_PRIORITY_BACKGROUND
                skipOcr = true
                idle = if (compact) 200L else 180L
                overlay = if (compact) 160L else 140L
                noCard = if (compact) 360L else 320L
            }
            PerformanceTier.MEDIUM -> {
                debounceMs = 55L
                stabilityQuietMs = if (compact) 80L else 95L
                stabilityOfferQuietMs = if (compact) 42L else 48L
                burstThreshold = if (compact) 10 else 8
                ocrMinIntervalMs = if (compact) 240L else 200L
                maxRetries = 4
                eager = false
                threadPriority = Process.THREAD_PRIORITY_BACKGROUND
                skipOcr = compact
                idle = 150L
                overlay = 120L
                noCard = if (compact) 300L else 260L
            }
            PerformanceTier.HIGH -> {
                debounceMs = 50L
                stabilityQuietMs = 100L
                stabilityOfferQuietMs = 45L
                burstThreshold = 8
                ocrMinIntervalMs = 150L
                maxRetries = 6
                eager = false
                threadPriority = Process.THREAD_PRIORITY_DEFAULT
                skipOcr = compact
                idle = 130L
                overlay = 100L
                noCard = 240L
            }
            PerformanceTier.FLAGSHIP -> {
                debounceMs = 45L
                stabilityQuietMs = 90L
                stabilityOfferQuietMs = 40L
                burstThreshold = 10
                ocrMinIntervalMs = 120L
                maxRetries = 8
                eager = false
                threadPriority = Process.THREAD_PRIORITY_DEFAULT
                skipOcr = false
                idle = 120L
                overlay = 100L
                noCard = 220L
            }
        }

        return Params(
            tier = tier,
            isCompactScreen = compact,
            debounceMs = debounceMs,
            stabilityGateQuietMs = stabilityQuietMs,
            stabilityOfferCardQuietMs = stabilityOfferQuietMs,
            stabilityBurstThreshold = burstThreshold,
            ocrMinIntervalMs = ocrMinIntervalMs,
            ocrMaxRetriesPerSession = maxRetries,
            eagerDetectionEnabled = eager,
            threadPriority = threadPriority,
            skipOcrWhenA11yFresh = skipOcr,
            idleScanIntervalMs = idle,
            overlayScanIntervalMs = overlay,
            noCardScanIntervalMs = noCard
        )
    }
}
