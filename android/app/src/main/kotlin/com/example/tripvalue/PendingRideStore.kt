package com.example.tripvalue

import android.os.SystemClock

data class PendingRide(
    val fare: Double,
    val pickup: Double,
    val trip: Double,
    val rate: Double,
    val isGood: Boolean,
    val isReservation: Boolean = false,
    val pickupMinutes: Int? = null,
    val tripMinutes: Int? = null,
    val isCashPayment: Boolean = false,
    val detectedAt: Long = System.currentTimeMillis()
) {
    fun toEvent(): Map<String, Any> = mutableMapOf<String, Any>(
        "fare" to fare,
        "pickup" to pickup,
        "trip" to trip,
        "rate" to rate,
        "isGood" to isGood,
        "isReservation" to isReservation,
        "isCashPayment" to isCashPayment
    ).apply {
        pickupMinutes?.let { put("pickupMinutes", it) }
        tripMinutes?.let { put("tripMinutes", it) }
    }
}

object PendingRideStore {
    // An Uber request card is short-lived. Keeping it for 90 seconds allowed
    // a later Accept/X action to reuse a previous offer after rapid cards or
    // while another trip was active. The decision state copies a card before
    // waiting for Uber's destination screen, so this hand-off cache only
    // needs to cover the visible request itself.
    private const val MAX_AGE_MS = 20_000L
    private var pending: PendingRide? = null

    @Synchronized
    fun update(ride: PendingRide) {
        if (AcceptedRideStore.snapshot() != null) return
        val created = pending == null
        pending = ride
        if (created) {
            RideHistoryWorkflow.logPendingRideCreated(ride)
        } else {
            RideHistoryWorkflow.logPendingRideUpdated(ride)
        }
    }

    @Synchronized
    fun consumeFresh(): PendingRide? {
        val ride = pending ?: return null
        pending = null
        return ride.takeIf {
            System.currentTimeMillis() - it.detectedAt <= MAX_AGE_MS
        }
    }

    @Synchronized
    fun hasFresh(): Boolean {
        val ride = pending ?: return false
        val fresh = System.currentTimeMillis() - ride.detectedAt <= MAX_AGE_MS
        if (!fresh) {
            RideHistoryWorkflow.logExpired("pending_ttl", ride)
            pending = null
        }
        return fresh
    }

    @Synchronized
    fun snapshotFresh(): PendingRide? {
        if (!hasFresh()) return null
        return pending
    }

    @Synchronized
    fun discardSilently() {
        pending = null
    }

    @Synchronized
    fun discard(reason: String = "deleted") {
        val ride = pending
        if (ride != null) {
            when (RideHistoryWorkflow.clearReasonToState(reason)) {
                PendingRideState.EXPIRED ->
                    RideHistoryWorkflow.logExpired(reason, ride)
                PendingRideState.CANCELLED ->
                    RideHistoryWorkflow.logDeleted(reason, ride)
                else ->
                    RideHistoryWorkflow.logDismissed(reason, ride)
            }
        }
        pending = null
    }

    /** Merge early-detected payment into a pending ride when fare arrives later. */
    @Synchronized
    fun applyCachedPaymentIfFresh() {
        val ride = pending ?: return
        val cached = PaymentCache.snapshot() ?: return
        if (ride.isCashPayment == cached.isCash) return
        pending = ride.copy(isCashPayment = cached.isCash)
    }
}

/**
 * Payment method resolved independently of fare/distance parsing.
 * Read by OCR overlay before Tesseract/OCR fallback paths.
 */
object PaymentCache {
    data class CachedPayment(
        val isCash: Boolean,
        val source: String,
        val detectedAtMs: Long = SystemClock.elapsedRealtime(),
        val detectionLatencyMs: Long = 0L,
        val contentHash: Int = 0
    )

    @Volatile
    private var cached: CachedPayment? = null

    @Synchronized
    fun update(
        isCash: Boolean,
        source: String,
        contentHash: Int = 0,
        detectionLatencyMs: Long = 0L
    ) {
        cached = CachedPayment(
            isCash = isCash,
            source = source,
            detectionLatencyMs = detectionLatencyMs,
            contentHash = contentHash
        )
    }

    @Synchronized
    fun snapshot(): CachedPayment? = cached

    @Synchronized
    fun isCashOrNull(): Boolean? = cached?.isCash

    @Synchronized
    fun clear() {
        cached = null
    }
}

/**
 * Keeps the exact values that were presented to the driver.
 *
 * Accessibility is useful for detecting actions, but its flattened text can
 * omit pickup distance or pick a nearby number. It must therefore never
 * replace the OCR values after the decision overlay has been shown.
 */
object PresentedRideStore {
    private const val MAX_AGE_MS = 60_000L
    private var presented: PendingRide? = null

    @Synchronized
    fun update(ride: PendingRide) {
        if (AcceptedRideStore.snapshot() != null) return
        presented = ride
    }

    @Synchronized
    fun snapshotFresh(): PendingRide? {
        val ride = presented ?: return null
        if (System.currentTimeMillis() - ride.detectedAt > MAX_AGE_MS) {
            presented = null
            return null
        }
        return ride
    }

    @Synchronized
    fun snapshotMatching(candidate: PendingRide?): PendingRide? {
        val ride = snapshotFresh() ?: return null
        if (candidate == null) return ride
        val sameCard =
            kotlin.math.abs(ride.fare - candidate.fare) <= 0.05 &&
                kotlin.math.abs(ride.trip - candidate.trip) <= 0.25
        return ride.takeIf { sameCard }
    }

    @Synchronized
    fun discard() {
        presented = null
    }
}
