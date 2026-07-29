package com.example.tripvalue

import android.util.Log

enum class PendingRideState {
    PENDING,
    ACCEPTED,
    DISMISSED,
    EXPIRED,
    CANCELLED,
}

/** Gates History persistence and emits the diagnostic log lines from the spec. */
object RideHistoryWorkflow {
    private const val TAG = "TripValueHistory"

    private val historySaveReasons = setOf(
        "explicit_accept_control",
        "screen_confirmed",
    )

    fun canSaveToHistory(reason: String): Boolean = reason in historySaveReasons

    fun logPendingRideCreated(ride: PendingRide) {
        Log.i(
            TAG,
            "Pending Ride Created fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
        )
    }

    fun logPendingRideUpdated(ride: PendingRide) {
        Log.i(
            TAG,
            "Pending Ride Updated fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
        )
    }

    fun logRideAccepted(ride: PendingRide, reason: String) {
        Log.i(
            TAG,
            "Ride Accepted reason=$reason fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
        )
    }

    fun logSavedToHistory(ride: PendingRide, reason: String) {
        Log.i(
            TAG,
            "Saved To History reason=$reason fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
        )
    }

    fun logDismissed(reason: String, ride: PendingRide?) {
        Log.i(TAG, "Dismissed reason=$reason ${rideSummary(ride)}")
    }

    fun logExpired(reason: String, ride: PendingRide?) {
        Log.i(TAG, "Expired reason=$reason ${rideSummary(ride)}")
    }

    fun logDeleted(reason: String, ride: PendingRide?) {
        Log.i(TAG, "Deleted reason=$reason ${rideSummary(ride)}")
    }

    fun logHistorySaveSkipped(reason: String, detail: String) {
        Log.i(TAG, "History Save Skipped reason=$reason detail=$detail")
    }

    fun clearReasonToState(reason: String): PendingRideState = when {
        reason.contains("expir", ignoreCase = true) ||
            reason.contains("ttl", ignoreCase = true) -> PendingRideState.EXPIRED
        reason.contains("replac", ignoreCase = true) ||
            reason.contains("new_offer", ignoreCase = true) -> PendingRideState.CANCELLED
        else -> PendingRideState.DISMISSED
    }

    private fun rideSummary(ride: PendingRide?): String =
        ride?.let { "fare=${it.fare} pickup=${it.pickup} trip=${it.trip}" }.orEmpty()
}

/** Immutable snapshot written to History; OCR must not mutate it afterwards. */
object AcceptedRideStore {
    @Volatile
    private var frozen: PendingRide? = null

    @Synchronized
    fun freeze(ride: PendingRide) {
        frozen = ride.copy()
    }

    @Synchronized
    fun snapshot(): PendingRide? = frozen?.copy()

    @Synchronized
    fun clear() {
        frozen = null
    }
}
