package com.example.tripvalue.accessibility

import android.os.SystemClock

/**
 * Skips accessibility parsing while Uber is emitting rapid content-change bursts
 * (map animations, live updates) until the screen settles.
 */
class UiStabilityGate(
    private val burstWindowMs: Long = 350L,
    burstThreshold: Int = 6,
    quietPeriodMs: Long = 120L,
    offerCardQuietPeriodMs: Long = 45L
) {
    @Volatile
    private var burstThreshold: Int = burstThreshold
    @Volatile
    private var quietPeriodMs: Long = quietPeriodMs
    @Volatile
    private var offerCardQuietPeriodMs: Long = offerCardQuietPeriodMs
    private var burstStartAtMs = 0L
    private var burstCount = 0
    private var unstableUntilMs = 0L

    fun configure(
        quietPeriodMs: Long? = null,
        burstThreshold: Int? = null,
        offerCardQuietPeriodMs: Long? = null
    ) {
        quietPeriodMs?.let { this.quietPeriodMs = it.coerceAtLeast(40L) }
        burstThreshold?.let { this.burstThreshold = it.coerceAtLeast(4) }
        offerCardQuietPeriodMs?.let { this.offerCardQuietPeriodMs = it.coerceIn(30L, 80L) }
    }

    /** Earliest time processing may resume after a burst block. */
    fun blockedUntilMs(): Long = unstableUntilMs

    /**
     * @param offerCardLikely when true, use a shorter quiet period after a burst
     *        so a visible offer card is parsed sooner.
     * @return true when the screen is stable enough to parse.
     */
    fun allowProcessing(
        nowMs: Long = SystemClock.elapsedRealtime(),
        offerCardLikely: Boolean = false
    ): Boolean {
        if (nowMs < unstableUntilMs) {
            return false
        }

        if (nowMs - burstStartAtMs > burstWindowMs) {
            burstStartAtMs = nowMs
            burstCount = 0
        }
        burstCount++
        if (burstCount >= burstThreshold) {
            val quiet = if (offerCardLikely) offerCardQuietPeriodMs else quietPeriodMs
            unstableUntilMs = nowMs + quiet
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
