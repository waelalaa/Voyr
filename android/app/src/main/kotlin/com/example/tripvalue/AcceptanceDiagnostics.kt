package com.example.tripvalue

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AcceptanceDiagnostics {
    private const val PREFERENCES_NAME = "TripValueAcceptanceDiagnostics"
    private const val ENTRIES_KEY = "entries"
    private const val MAX_ENTRIES = 100
    private val lock = Any()

    fun append(context: Context, event: String, details: String) {
        val safeDetails = details.replace(Regex("""\s+"""), " ").trim()
        val timestamp =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val line = "$timestamp | $event | $safeDetails"

        synchronized(lock) {
            val preferences = context.getSharedPreferences(
                PREFERENCES_NAME,
                Context.MODE_PRIVATE
            )
            val entries = preferences
                .getString(ENTRIES_KEY, "")
                .orEmpty()
                .lineSequence()
                .filter { it.isNotBlank() }
                .toList()
                .takeLast(MAX_ENTRIES - 1)
                .toMutableList()
            entries.add(line)
            preferences.edit().putString(ENTRIES_KEY, entries.joinToString("\n")).apply()
        }
    }

    fun read(context: Context): List<String> {
        synchronized(lock) {
            return context
                .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .getString(ENTRIES_KEY, "")
                .orEmpty()
                .lineSequence()
                .filter { it.isNotBlank() }
                .toList()
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            context
                .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(ENTRIES_KEY)
                .apply()
        }
    }
}
