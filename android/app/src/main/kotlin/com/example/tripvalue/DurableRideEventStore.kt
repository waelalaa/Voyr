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
        events.add(event)
        write(context, events.takeLast(MAX_EVENTS))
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
}
