package com.example.tripvalue.accessibility

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiStabilityGateTest {

    @Test
    fun allowsProcessing_belowBurstThreshold() {
        val gate = UiStabilityGate(burstThreshold = 6, quietPeriodMs = 120L)
        var now = 1_000L
        repeat(5) {
            assertTrue(gate.allowProcessing(nowMs = now))
            now += 10L
        }
    }

    @Test
    fun blocksProcessing_whenBurstThresholdExceeded() {
        val gate = UiStabilityGate(burstThreshold = 4, quietPeriodMs = 100L)
        var now = 2_000L
        repeat(3) {
            assertTrue(gate.allowProcessing(nowMs = now))
            now += 5L
        }
        assertFalse(gate.allowProcessing(nowMs = now))
        assertTrue(gate.blockedUntilMs() >= now + 100L)
    }

    @Test
    fun usesShorterQuietPeriod_whenOfferCardLikely() {
        val gate = UiStabilityGate(
            burstThreshold = 3,
            quietPeriodMs = 120L,
            offerCardQuietPeriodMs = 40L
        )
        var now = 5_000L
        repeat(2) {
            assertTrue(gate.allowProcessing(nowMs = now))
            now += 5L
        }
        assertFalse(gate.allowProcessing(nowMs = now, offerCardLikely = true))
        assertTrue(gate.blockedUntilMs() <= now + 40L)
    }

    @Test
    fun reset_clearsBlockedState() {
        val gate = UiStabilityGate(burstThreshold = 2, quietPeriodMs = 80L)
        assertTrue(gate.allowProcessing(nowMs = 100L))
        assertFalse(gate.allowProcessing(nowMs = 110L))
        gate.reset()
        assertTrue(gate.allowProcessing(nowMs = 120L))
        assertTrue(gate.blockedUntilMs() <= 120L)
    }

    @Test
    fun burstWindow_resetsCountAfterExpiry() {
        val gate = UiStabilityGate(
            burstWindowMs = 100L,
            burstThreshold = 3,
            quietPeriodMs = 50L
        )
        assertTrue(gate.allowProcessing(nowMs = 1_000L))
        assertTrue(gate.allowProcessing(nowMs = 1_010L))
        // Window expired — counter resets; should not block on third event.
        assertTrue(gate.allowProcessing(nowMs = 1_200L))
    }

    @Test
    fun configure_updatesThresholds() {
        val gate = UiStabilityGate(burstThreshold = 6, quietPeriodMs = 120L)
        gate.configure(quietPeriodMs = 55L, burstThreshold = 12, offerCardQuietPeriodMs = 38L)
        var now = 10_000L
        repeat(11) {
            assertTrue(gate.allowProcessing(nowMs = now))
            now += 5L
        }
        assertFalse(gate.allowProcessing(nowMs = now, offerCardLikely = true))
        assertTrue(gate.blockedUntilMs() <= now + 38L)
    }
}
