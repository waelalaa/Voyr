package com.example.tripvalue.detection

import android.util.Log

/**
 * Validates fare / pickup / trip against spec ranges and legacy rate heuristics.
 */
object ValidationEngine {
    private const val TAG = "TripValueValidation"

    const val MIN_FARE = 5.0
    const val MAX_FARE = 10_000.0
    const val MIN_PICKUP = 0.0
    const val MAX_PICKUP = 100.0
    const val MIN_TRIP = 0.0
    const val MAX_TRIP = 500.0

    enum class Field { FARE, PICKUP, TRIP }

    data class ValidationResult(
        val accepted: Boolean,
        val rejectedFields: List<Field>,
        val reason: String
    )

    fun validateFare(fare: Double): ValidationResult =
        validateField(fare, MIN_FARE, MAX_FARE, Field.FARE)

    fun validatePickup(pickup: Double): ValidationResult =
        validateField(pickup, MIN_PICKUP, MAX_PICKUP, Field.PICKUP)

    fun validateTrip(trip: Double): ValidationResult =
        validateField(trip, MIN_TRIP, MAX_TRIP, Field.TRIP)

    private fun validateField(
        value: Double,
        min: Double,
        max: Double,
        field: Field
    ): ValidationResult {
        val ok = value in min..max
        val reason = if (ok) {
            "ACCEPTED_${field.name}=$value"
        } else {
            "REJECTED_${field.name}=$value range=[$min,$max]"
        }
        Log.d(TAG, reason)
        return ValidationResult(ok, if (ok) emptyList() else listOf(field), reason)
    }

    fun validateDistances(pickup: Double, trip: Double): ValidationResult {
        val pickupResult = validatePickup(pickup)
        val tripResult = validateTrip(trip)
        val rejected = pickupResult.rejectedFields + tripResult.rejectedFields
        val accepted = rejected.isEmpty() && pickup + trip > 0.0
        val reason = when {
            !accepted && pickup + trip <= 0.0 -> "REJECTED_DISTANCES_ZERO pickup=$pickup trip=$trip"
            !accepted -> "REJECTED_DISTANCES pickup=$pickup trip=$trip"
            else -> "ACCEPTED_DISTANCES pickup=$pickup trip=$trip"
        }
        Log.d(TAG, reason)
        return ValidationResult(accepted, rejected, reason)
    }

    /**
     * Full ride validation: spec ranges plus legacy EGP/km rate plausibility
     * (keeps behavior on phones that already worked).
     */
    fun validateRide(fare: Double, pickup: Double, trip: Double): ValidationResult {
        val fareResult = validateFare(fare)
        val distanceResult = validateDistances(pickup, trip)
        val rejected = (fareResult.rejectedFields + distanceResult.rejectedFields).distinct()
        if (rejected.isNotEmpty()) {
            return ValidationResult(false, rejected, "REJECTED_RANGE fare=$fare pickup=$pickup trip=$trip")
        }
        if (!isPlausibleRate(fare, pickup, trip)) {
            Log.d(TAG, "REJECTED_RATE fare=$fare pickup=$pickup trip=$trip")
            return ValidationResult(false, listOf(Field.FARE), "REJECTED_RATE")
        }
        Log.d(TAG, "ACCEPTED_RIDE fare=$fare pickup=$pickup trip=$trip")
        return ValidationResult(true, emptyList(), "ACCEPTED_RIDE")
    }

    fun isFarePlausible(fare: Double, pickup: Double, trip: Double): Boolean =
        validateFare(fare).accepted && isPlausibleRate(fare, pickup, trip)

    fun distancesOkButFareWrong(fare: Double?, pickup: Double, trip: Double): Boolean {
        val distances = validateDistances(pickup, trip)
        if (!distances.accepted) return false
        return fare == null || !validateFare(fare).accepted || !isPlausibleRate(fare, pickup, trip)
    }

    private fun isPlausibleRate(fare: Double, pickup: Double, trip: Double): Boolean {
        val total = pickup + trip
        if (total <= 0.0) return false
        if (pickup <= 0.0 || trip <= 0.0) return false
        // Legacy OCR gate used tighter pickup/trip caps; keep for backward compat
        // when both distances are present in the Arabic card path.
        if (pickup > 25.0 || trip > 100.0) return false

        val rate = fare / total
        if (rate < 3.0 || rate > 45.0) return false
        if (total > 20.0 && rate > 22.0) return false
        if (total > 40.0 && rate > 12.5) return false
        return true
    }
}
