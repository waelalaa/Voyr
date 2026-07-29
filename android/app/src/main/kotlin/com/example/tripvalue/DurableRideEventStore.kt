package com.example.tripvalue

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Keeps accepted rides on disk until Flutter confirms History saved them. */
object DurableRideEventStore {
    private const val PREFS = "TripValueAcceptedRideQueue"
    private const val KEY = "events"
    private const val MAX_EVENTS = 100

    @Synchronized
    fun enqueue(context: Context, event: Map<String, Any?>) {
        val events = read(context).toMutableList()
        val id = event["eventId"]?.toString().orEmpty()
        if (id.isNotEmpty() && events.any { it["eventId"] == id }) return
        if (containsSameRide(context, event)) return
        events.add(event)
        write(context, events.takeLast(MAX_EVENTS))
    }

    @Synchronized
    fun containsSameRide(context: Context, ride: PendingRide): Boolean {
        return read(context).any { event -> sameRide(event, ride) }
    }

    @Synchronized
    fun containsSameRide(context: Context, event: Map<String, Any?>): Boolean {
        return read(context).any { queued -> sameRide(queued, event) }
    }

    @Synchronized
    fun pending(context: Context): List<Map<String, Any?>> = read(context)

    @Synchronized
    fun acknowledge(context: Context, eventId: String) {
        if (eventId.isBlank()) return
        write(context, read(context).filterNot { it["eventId"] == eventId })
    }

    private fun read(context: Context): List<Map<String, Any?>> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val json = array.optJSONObject(index) ?: return@mapNotNull null
                json.keys().asSequence().associateWith { key -> json.opt(key) }
            }
        }.getOrDefault(emptyList())
    }

    private fun write(context: Context, events: List<Map<String, Any?>>) {
        val array = JSONArray()
        events.forEach { event -> array.put(JSONObject(event)) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, array.toString()).commit()
    }

    private fun sameRide(event: Map<String, Any?>, ride: PendingRide): Boolean {
        val fare = event["fare"]?.toString()?.toDoubleOrNull() ?: return false
        val pickup = event["pickup"]?.toString()?.toDoubleOrNull() ?: return false
        val trip = event["trip"]?.toString()?.toDoubleOrNull() ?: return false
        return kotlin.math.abs(fare - ride.fare) <= 0.05 &&
            kotlin.math.abs(pickup - ride.pickup) <= 0.25 &&
            kotlin.math.abs(trip - ride.trip) <= 0.25
    }

    private fun sameRide(first: Map<String, Any?>, second: Map<String, Any?>): Boolean {
        val firstFare = first["fare"]?.toString()?.toDoubleOrNull() ?: return false
        val firstPickup = first["pickup"]?.toString()?.toDoubleOrNull() ?: return false
        val firstTrip = first["trip"]?.toString()?.toDoubleOrNull() ?: return false
        val secondFare = second["fare"]?.toString()?.toDoubleOrNull() ?: return false
        val secondPickup = second["pickup"]?.toString()?.toDoubleOrNull() ?: return false
        val secondTrip = second["trip"]?.toString()?.toDoubleOrNull() ?: return false
        return kotlin.math.abs(firstFare - secondFare) <= 0.05 &&
            kotlin.math.abs(firstPickup - secondPickup) <= 0.25 &&
            kotlin.math.abs(firstTrip - secondTrip) <= 0.25
    }
}
