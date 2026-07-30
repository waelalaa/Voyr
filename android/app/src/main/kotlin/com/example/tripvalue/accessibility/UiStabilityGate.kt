package com.example.tripvalue.accessibility

import android.os.SystemClock
import com.example.tripvalue.profiling.RidePipelineProfiler

/**
 * Skips accessibility parsing while Uber is emitting rapid content-change bursts
 * (map animations, live updates) until the screen settles.
 */
class UiStabilityGate(
    private val burstWindowMs: Long = 350L,
    burstThreshold: Int = 6,
    quietPeriodMs: Long = 120L
) {
    @Volatile
    private var burstThreshold: Int = burstThreshold
    @Volatile
    private var quietPeriodMs: Long = quietPeriodMs
    private var burstStartAtMs = 0L
    private var burstCount = 0
    private var unstableUntilMs = 0L

    fun configure(quietPeriodMs: Long? = null, burstThreshold: Int? = null) {
        quietPeriodMs?.let { this.quietPeriodMs = it.coerceAtLeast(40L) }
        burstThreshold?.let { this.burstThreshold = it.coerceAtLeast(4) }
    }

    /** Earliest time processing may resume after a burst block. */
    fun blockedUntilMs(): Long = unstableUntilMs

    /** @return true when the screen is stable enough to parse. */
    fun allowProcessing(nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (nowMs < unstableUntilMs) {
            RidePipelineProfiler.incrementStabilityGateSkips()
            return false
        }

        if (nowMs - burstStartAtMs > burstWindowMs) {
            burstStartAtMs = nowMs
            burstCount = 0
        }
        burstCount++
        if (burstCount >= burstThreshold) {
            unstableUntilMs = nowMs + quietPeriodMs
            RidePipelineProfiler.incrementStabilityGateSkips()
            return false
        }
        return true
    }

    fun reset() {
        burstStartAtMs = 0L
        burstCount = 0
        unstableUntilMs = 0L
    }
}
