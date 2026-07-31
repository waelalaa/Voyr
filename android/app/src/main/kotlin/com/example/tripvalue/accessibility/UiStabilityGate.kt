package com.example.tripvalue.accessibility

import android.os.SystemClock

/**
 * Skips accessibility parsing while Uber is emitting rapid content-change bursts
 * (map animations, live updates) until the screen settles.
 */
class UiStabilityGate(
    burstWindowMs: Long = 350L,
    burstThreshold: Int = 6,
    quietPeriodMs: Long = 120L
) {
    @Volatile
    private var burstWindowMs: Long = burstWindowMs

    @Volatile
    private var burstThreshold: Int = burstThreshold

    @Volatile
    private var quietPeriodMs: Long = quietPeriodMs

    private var burstStartAtMs = 0L
    private var burstCount = 0
    private var unstableUntilMs = 0L

    fun configure(
        burstWindowMs: Long? = null,
        burstThreshold: Int? = null,
        quietPeriodMs: Long? = null
    ) {
        burstWindowMs?.let { this.burstWindowMs = it.coerceAtLeast(1L) }
        burstThreshold?.let { this.burstThreshold = it.coerceAtLeast(1) }
        quietPeriodMs?.let { this.quietPeriodMs = it.coerceAtLeast(0L) }
    }

    /** Earliest time processing may resume after a burst block. */
    fun blockedUntilMs(): Long = unstableUntilMs

    /** @return true when the screen is stable enough to parse. */
    fun allowProcessing(nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (nowMs < unstableUntilMs) return false

        if (nowMs - burstStartAtMs > burstWindowMs) {
            burstStartAtMs = nowMs
            burstCount = 0
        }
        burstCount++
        if (burstCount >= burstThreshold) {
            unstableUntilMs = nowMs + quietPeriodMs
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
