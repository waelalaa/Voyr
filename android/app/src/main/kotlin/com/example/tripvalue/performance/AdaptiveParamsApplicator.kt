package com.example.tripvalue.performance

import android.util.Log
import com.example.tripvalue.accessibility.EventDebouncer
import com.example.tripvalue.accessibility.UiStabilityGate

/**
 * Central bridge from [PerformanceManager] adaptive params to runtime consumers.
 * Safe no-op when adaptive mode is disabled or params are unavailable.
 */
object AdaptiveParamsApplicator {
    private const val TAG = "TripValuePerfAdapt"

    @Volatile
    private var debouncer: EventDebouncer? = null

    @Volatile
    private var stabilityGate: UiStabilityGate? = null

    fun registerAccessibilityConsumers(
        debouncer: EventDebouncer,
        stabilityGate: UiStabilityGate
    ) {
        this.debouncer = debouncer
        this.stabilityGate = stabilityGate
        applyFromManager()
    }

    fun unregisterAccessibilityConsumers() {
        debouncer = null
        stabilityGate = null
    }

    /** Apply current adaptive params to registered consumers; no-op if disabled/unavailable. */
    fun applyFromManager() {
        if (!PerformanceManager.isAdaptivePerformanceEnabled()) return
        val params = PerformanceManager.getAdaptiveParams() ?: return
        try {
            debouncer?.configureMinIntervalMs(params.debounceMs)
            stabilityGate?.configure(
                burstThreshold = params.stabilityBurstThreshold,
                quietPeriodMs = params.stabilityGateQuietMs
            )
            Log.d(
                TAG,
                "Applied adaptive a11y params debounce=${params.debounceMs}ms " +
                    "burst=${params.stabilityBurstThreshold} quiet=${params.stabilityGateQuietMs}ms"
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to apply adaptive params — keeping current consumer values", e)
        }
    }

    internal fun resetForTests() {
        debouncer = null
        stabilityGate = null
    }
}
