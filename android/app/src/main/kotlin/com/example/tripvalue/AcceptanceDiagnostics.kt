package com.example.tripvalue

import android.content.Context
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AcceptanceDiagnostics {
    private const val PREFERENCES_NAME = "TripValueAcceptanceDiagnostics"
    private const val ENTRIES_KEY = "entries"
    /** Survives entry-buffer eviction; always the most recent completed ride profile. */
    private const val LATEST_PERF_KEY = "latest_perf_diagnostics"
    // Keep enough history to cover a full working day. The old 100-entry
    // limit could be exhausted in under a minute by repeated accessibility
    // snapshots, which erased the accept/reject evidence we actually need.
    private const val MAX_ENTRIES = 500
    private const val NOISY_DEDUP_WINDOW = 50
    private val lock = Any()

    @Volatile
    private var pipelineOfferFirstSeenAtMs: Long = 0L

    @Volatile
    private var pipelineAccessibilityCompleteAtMs: Long = 0L

    @Volatile
    private var pipelineSessionStartedAtMs: Long = 0L

    /** Marks the start of an offer pipeline for total-latency reporting. */
    fun markA11yOfferDetected(
        context: Context,
        fare: Double,
        pickup: Double,
        trip: Double
    ) {
        val now = SystemClock.elapsedRealtime()
        pipelineOfferFirstSeenAtMs = now
        pipelineAccessibilityCompleteAtMs = 0L
        pipelineSessionStartedAtMs = now
        val details = "fare=$fare pickup=$pickup trip=$trip elapsedMs=0 a11yLatencyMs=0"
        append(context, "A11Y_OFFER_DETECTED", details)
        append(context, "A11Y_DETECTED", details)
    }

    fun markOcrStart(context: Context) {
        append(context, "OCR_START", "")
    }

    fun markOcrEnd(context: Context, durationMs: Long) {
        append(context, "OCR_END", "durationMs=$durationMs")
    }

    fun markOcrSkipped(context: Context, reason: String) {
        append(context, reason, "")
    }

    fun markAccessibilityComplete(
        context: Context,
        fare: Double,
        pickup: Double,
        trip: Double
    ) {
        val now = SystemClock.elapsedRealtime()
        pipelineAccessibilityCompleteAtMs = now
        val a11yLatencyMs = pipelineOfferFirstSeenAtMs.takeIf { it > 0L }?.let { start ->
            now - start
        }
        val latencySuffix = a11yLatencyMs?.let { " a11yLatencyMs=$it" }.orEmpty()
        append(
            context,
            "ACCESSIBILITY_COMPLETE",
            "fare=$fare pickup=$pickup trip=$trip$latencySuffix elapsedMs=${a11yLatencyMs ?: 0L}"
        )
    }

    fun markSkippedDuplicateRide(context: Context, key: String, source: String = "") {
        append(
            context,
            "SKIPPED_DUPLICATE_RIDE",
            "key=$key source=$source".trim()
        )
    }

    fun markSkippedDuplicateScreen(context: Context, hash: Int, key: String = "") {
        append(
            context,
            "SKIPPED_DUPLICATE_SCREEN",
            "hash=$hash key=$key".trim()
        )
    }

    fun markOverlayReady(context: Context) {
        val elapsedMs = pipelineOfferFirstSeenAtMs.takeIf { it > 0L }?.let { start ->
            SystemClock.elapsedRealtime() - start
        } ?: 0L
        append(context, "OVERLAY_READY", "elapsedMs=$elapsedMs")
    }

    fun markOcrBackgroundStart(context: Context) {
        append(context, "OCR_BACKGROUND_START", "")
    }

    fun markOcrBackgroundEnd(context: Context, durationMs: Long) {
        append(context, "OCR_BACKGROUND_END", "durationMs=$durationMs")
    }

    fun markOverlayUpdated(context: Context, reason: String) {
        append(context, "OVERLAY_UPDATED", "reason=$reason")
    }

    fun markPendingRideCreated(
        context: Context,
        fare: Double,
        pickup: Double,
        trip: Double
    ) {
        append(
            context,
            "PENDING_RIDE_CREATED",
            "fare=$fare pickup=$pickup trip=$trip"
        )
    }

    fun markTripValueCalculated(
        context: Context,
        rate: Double,
        isGood: Boolean
    ) {
        val elapsedMs = pipelineOfferFirstSeenAtMs.takeIf { it > 0L }?.let { start ->
            SystemClock.elapsedRealtime() - start
        } ?: 0L
        append(
            context,
            "TRIP_VALUE_CALCULATED",
            "rate=$rate isGood=$isGood elapsedMs=$elapsedMs"
        )
    }

    fun markOverlayRender(context: Context) {
        val now = SystemClock.elapsedRealtime()
        val pipelineMs = pipelineOfferFirstSeenAtMs.takeIf { it > 0L }?.let { firstSeen ->
            now - firstSeen
        }
        val overlayLatencyMs = pipelineAccessibilityCompleteAtMs.takeIf { it > 0L }?.let { completeAt ->
            now - completeAt
        }
        val details = buildString {
            pipelineMs?.let { append("pipelineMs=$it ") }
            overlayLatencyMs?.let { append("overlayLatencyMs=$it ") }
            append("elapsedMs=${pipelineMs ?: 0L}")
        }.trim()
        append(context, "OVERLAY_RENDER", details)
        pipelineMs?.let {
            append(context, "PIPELINE_TOTAL_MS", "pipelineMs=$it elapsedMs=$it")
            append(context, "OVERLAY_FIRST_PAINT_MS", "overlayLatencyMs=${overlayLatencyMs ?: it} pipelineMs=$it elapsedMs=$it")
        }
    }

    private val pipelineMetricEvents = setOf(
        "A11Y_OFFER_DETECTED",
        "A11Y_DETECTED",
        "ACCESSIBILITY_COMPLETE",
        "PENDING_RIDE_CREATED",
        "TRIP_VALUE_CALCULATED",
        "OVERLAY_READY",
        "OVERLAY_RENDER",
        "OVERLAY_FIRST_PAINT_MS",
        "PIPELINE_TOTAL_MS",
        "OCR_START",
        "OCR_END",
        "OCR_BACKGROUND_START",
        "OCR_BACKGROUND_END",
        "OCR_SKIPPED_A11Y_FRESH",
        "OCR_SKIPPED_IN_FLIGHT",
        "OCR_SKIPPED_UNCHANGED_SCREEN",
        "SKIPPED_DUPLICATE_RIDE",
        "SKIPPED_DUPLICATE_SCREEN"
    )

    /** Latest pipeline markers for live Performance UI (most recent ride session). */
    fun latestPipelineMetrics(context: Context): Map<String, String> {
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
            val metrics = mutableMapOf<String, String>()
            var sessionBoundarySeen = false
            for (line in entries.asReversed()) {
                val parts = line.split(" | ", limit = 3)
                if (parts.size < 2) continue
                val event = parts[1].trim()
                val details = parts.getOrNull(2).orEmpty().trim()
                if (event == "A11Y_OFFER_DETECTED" || event == "A11Y_DETECTED") {
                    if (sessionBoundarySeen) break
                    sessionBoundarySeen = true
                }
                if (!sessionBoundarySeen) continue
                if (event in pipelineMetricEvents && !metrics.containsKey(event)) {
                    metrics[event] = details
                }
                if (metrics.size >= 18) break
            }
            return metrics
        }
    }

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
                (event == "ACCESSIBILITY_OFFER_CACHED" || event == "ACCESSIBILITY_COMPLETE") &&
                entries.takeLast(NOISY_DEDUP_WINDOW).any {
                    it.endsWith("| $event | $safeDetails")
                }
            ) {
                return
            }
            if (
                (event == "OCR_BACKGROUND_START" || event == "OCR_BACKGROUND_END") &&
                entries.takeLast(8).any { it.contains("| $event |") }
            ) {
                return
            }
            if (
                (event == "PAYMENT_SCAN_STARTED" || event == "PAYMENT_NOT_FOUND") &&
                entries.takeLast(NOISY_DEDUP_WINDOW).any {
                    it.endsWith("| $event | $safeDetails")
                }
            ) {
                return
            }
            if (
                (event == "OCR_SKIPPED_IN_FLIGHT" || event == "OCR_SKIPPED_A11Y_FRESH") &&
                entries.takeLast(8).any { it.contains("| $event |") }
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
            val preferences = context.getSharedPreferences(
                PREFERENCES_NAME,
                Context.MODE_PRIVATE
            )
            val entries = preferences
                .getString(ENTRIES_KEY, "")
                .orEmpty()
                .lineSequence()
                .filter { it.isNotBlank() }
                .filterNot { isPerfDiagnosticsLine(it) }
                .toMutableList()

            val latestPerf = preferences.getString(LATEST_PERF_KEY, null)?.trim().orEmpty()
            if (latestPerf.isNotEmpty()) {
                entries.add(0, formatLatestPerfEntry(latestPerf))
            }
            return entries
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            context
                .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(ENTRIES_KEY)
                .remove(LATEST_PERF_KEY)
                .apply()
            pipelineOfferFirstSeenAtMs = 0L
            pipelineAccessibilityCompleteAtMs = 0L
            pipelineSessionStartedAtMs = 0L
        }
    }

    /** Multi-line performance report; lines joined with RS so entry storage stays one row. */
    fun appendPerformanceReport(context: Context, report: String) {
        val trimmed = report.trim()
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            val preferences = context.getSharedPreferences(
                PREFERENCES_NAME,
                Context.MODE_PRIVATE
            )
            preferences.edit().putString(LATEST_PERF_KEY, trimmed).apply()

            val entries = preferences
                .getString(ENTRIES_KEY, "")
                .orEmpty()
                .lineSequence()
                .filter { it.isNotBlank() }
                .filterNot { isPerfDiagnosticsLine(it) }
                .toMutableList()
            entries.add(formatPerfEntry(trimmed))
            val retained = entries.takeLast(MAX_ENTRIES)
            preferences.edit().putString(ENTRIES_KEY, retained.joinToString("\n")).apply()
        }
    }

    /** Multi-line security report; appended on each diagnostics refresh. */
    fun appendSecurityReport(context: Context, report: String) {
        appendMultiLineReport(context, "SEC_DIAGNOSTICS", report)
    }

    private fun appendMultiLineReport(context: Context, event: String, report: String) {
        val body = report.trim().replace("\n", "\u001E")
        append(context, event, body)
    }

    private fun isPerfDiagnosticsLine(line: String): Boolean =
        line.contains("| PERF_DIAGNOSTICS |")

    private fun formatPerfEntry(report: String): String {
        val timestamp =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val body = report.replace("\n", "\u001E")
        return "$timestamp | PERF_DIAGNOSTICS | $body"
    }

    /** Latest ride perf is pinned at index 0 when diagnostics are read. */
    private fun formatLatestPerfEntry(report: String): String {
        val timestamp =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val body = report.replace("\n", "\u001E")
        return "$timestamp | LATEST_PERF_DIAGNOSTICS | $body"
    }
}
