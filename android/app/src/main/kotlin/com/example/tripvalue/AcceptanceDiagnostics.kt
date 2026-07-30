package com.example.tripvalue

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AcceptanceDiagnostics {
    private const val PREFERENCES_NAME = "TripValueAcceptanceDiagnostics"
    private const val ENTRIES_KEY = "entries"
    // Keep enough history to cover a full working day. The old 100-entry
    // limit could be exhausted in under a minute by repeated accessibility
    // snapshots, which erased the accept/reject evidence we actually need.
    private const val MAX_ENTRIES = 500
    private const val NOISY_DEDUP_WINDOW = 50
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
                .toMutableList()

            // The same visible Uber card can emit many accessibility events.
            // Record its parsed values once in the recent window, while never
            // deduplicating decision events such as RIDE_SENT or REJECT_MATCHED.
            if (
                event == "ACCESSIBILITY_OFFER_CACHED" &&
                entries.takeLast(NOISY_DEDUP_WINDOW).any {
                    it.endsWith("| $event | $safeDetails")
                }
            ) {
                return
            }

            entries.add(line)
            val retained = entries.takeLast(MAX_ENTRIES)
            preferences.edit().putString(ENTRIES_KEY, retained.joinToString("\n")).apply()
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

    /** Multi-line performance report; lines joined with RS so entry storage stays one row. */
    fun appendPerformanceReport(context: Context, report: String) {
        appendMultiLineReport(context, "PERF_DIAGNOSTICS", report)
    }

    /** Multi-line security report; appended on each diagnostics refresh. */
    fun appendSecurityReport(context: Context, report: String) {
        appendMultiLineReport(context, "SEC_DIAGNOSTICS", report)
    }

    private fun appendMultiLineReport(context: Context, event: String, report: String) {
        val body = report.trim().replace("\n", "\u001E")
        append(context, event, body)
    }
}
