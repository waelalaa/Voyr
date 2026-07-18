package com.example.tripvalue

data class PendingRide(
    val fare: Double,
    val pickup: Double,
    val trip: Double,
    val rate: Double,
    val isGood: Boolean,
    val pickupMinutes: Int? = null,
    val tripMinutes: Int? = null,
    val detectedAt: Long = System.currentTimeMillis()
) {
    fun toEvent(): Map<String, Any> = mutableMapOf<String, Any>(
        "fare" to fare,
        "pickup" to pickup,
        "trip" to trip,
        "rate" to rate,
        "isGood" to isGood
    ).apply {
        pickupMinutes?.let { put("pickupMinutes", it) }
        tripMinutes?.let { put("tripMinutes", it) }
    }
}

object PendingRideStore {
    private const val MAX_AGE_MS = 25_000L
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
