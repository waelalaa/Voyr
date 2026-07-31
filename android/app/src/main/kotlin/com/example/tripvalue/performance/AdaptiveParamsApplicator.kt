package com.example.tripvalue.performance

import android.os.HandlerThread
import android.os.Process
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

    @Volatile
    private var ocrThread: HandlerThread? = null

    @Volatile
    private var a11yThread: HandlerThread? = null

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

    fun registerOcrThread(thread: HandlerThread) {
        ocrThread = thread
        applyThreadPriorityFromManager()
    }

    fun registerA11yThread(thread: HandlerThread) {
        a11yThread = thread
        applyThreadPriorityFromManager()
    }

    /** Apply current adaptive params to registered consumers; no-op if disabled/unavailable. */
    fun applyFromManager() {
        if (!PerformanceManager.isAdaptivePerformanceEnabled()) return
        val params = PerformanceManager.getAdaptiveParams() ?: return
        try {
            debouncer?.configureMinIntervalMs(params.debounceMs)
            stabilityGate?.configure(
                burstThreshold = params.stabilityBurstThreshold,
                quietPeriodMs = params.stabilityGateQuietMs,
                offerCardQuietPeriodMs = params.stabilityOfferCardQuietMs
            )
            applyThreadPriorityFromManager()
            Log.d(
                TAG,
                "Applied adaptive a11y params debounce=${params.debounceMs}ms " +
                    "burst=${params.stabilityBurstThreshold} " +
                    "quiet=${params.stabilityGateQuietMs}ms " +
                    "offerQuiet=${params.stabilityOfferCardQuietMs}ms " +
                    "threadPri=${params.threadPriority}"
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to apply adaptive params — keeping current consumer values", e)
        }
    }

    private fun applyThreadPriorityFromManager() {
        if (!PerformanceManager.isAdaptivePerformanceEnabled()) return
        try {
            val priority = PerformanceManager.threadPriority()
            ocrThread?.takeIf { it.isAlive }?.let {
                Process.setThreadPriority(it.threadId, priority)
            }
            a11yThread?.takeIf { it.isAlive }?.let {
                Process.setThreadPriority(it.threadId, priority)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to apply thread priority — keeping OS default", e)
        }
    }

    internal fun resetForTests() {
        debouncer = null
        stabilityGate = null
        ocrThread = null
        a11yThread = null
    }
}
