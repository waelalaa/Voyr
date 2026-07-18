package com.example.tripvalue

data class PendingRide(
    val fare: Double,
    val pickup: Double,
    val trip: Double,
    val rate: Double,
    val isGood: Boolean,
    val isReservation: Boolean = false,
    val pickupMinutes: Int? = null,
    val tripMinutes: Int? = null,
    val detectedAt: Long = System.currentTimeMillis()
) {
    fun toEvent(): Map<String, Any> = mutableMapOf<String, Any>(
        "fare" to fare,
        "pickup" to pickup,
        "trip" to trip,
        "rate" to rate,
        "isGood" to isGood,
        "isReservation" to isReservation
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
        pending = ride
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
        if (!fresh) pending = null
        return fresh
    }

    @Synchronized
    fun snapshotFresh(): PendingRide? {
        if (!hasFresh()) return null
        return pending
    }

    @Synchronized
    fun discard() {
        pending = null
    }
}
