package com.example.tripvalue.profiling

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.example.tripvalue.AcceptanceDiagnostics
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/**
 * Session-scoped timing accumulator for the ride detection → overlay pipeline.
 * Instrumentation only — does not alter control flow.
 */
object RidePipelineProfiler {
    const val TAG = "TripValueProfile"
    private const val SLOW_TOTAL_MS = 300L

    object Stage {
        const val ACCESSIBILITY_EVENT = "Accessibility Event"
        const val TREE_TRAVERSAL = "Tree Traversal"
        const val TEXT_EXTRACTION = "Text Extraction"
        const val OCR = "OCR"
        const val RIDE_DETECTION = "Ride Detection"
        const val RIDE_PARSING = "Ride Parsing"
        const val RIDE_OBJECT_CREATION = "Ride Object Creation"
        const val PAYMENT_DETECTION = "Payment Detection"
        const val VALIDATION = "Validation"
        const val CALCULATION = "Calculation"
        const val NOTIFICATION_BUILD = "Notification Build"
        const val NOTIFICATION_DISPLAY = "Notification Display"
        const val OVERLAY_UPDATE = "Overlay Update"
        const val NOTIFICATION_DISMISSAL = "Notification Dismissal"
    }

    private val orderedStages = listOf(
        Stage.ACCESSIBILITY_EVENT,
        Stage.TREE_TRAVERSAL,
        Stage.TEXT_EXTRACTION,
        Stage.OCR,
        Stage.RIDE_DETECTION,
        Stage.RIDE_PARSING,
        Stage.RIDE_OBJECT_CREATION,
        Stage.PAYMENT_DETECTION,
        Stage.VALIDATION,
        Stage.CALCULATION,
        Stage.NOTIFICATION_BUILD,
        Stage.NOTIFICATION_DISPLAY,
        Stage.OVERLAY_UPDATE,
        Stage.NOTIFICATION_DISMISSAL,
    )

    private val displayStageNames = mapOf(
        Stage.ACCESSIBILITY_EVENT to "Accessibility Event",
        Stage.TREE_TRAVERSAL to "Accessibility Tree Traversal",
        Stage.TEXT_EXTRACTION to "Text Extraction",
        Stage.OCR to "OCR",
        Stage.RIDE_DETECTION to "Ride Detection",
        Stage.RIDE_PARSING to "Ride Parsing",
        Stage.RIDE_OBJECT_CREATION to "Ride Object Creation",
        Stage.PAYMENT_DETECTION to "Payment Method Detection",
        Stage.VALIDATION to "Ride Validation",
        Stage.CALCULATION to "Ride Calculation",
        Stage.NOTIFICATION_BUILD to "Notification Build",
        Stage.NOTIFICATION_DISPLAY to "Notification Display",
        Stage.OVERLAY_UPDATE to "Overlay Update",
        Stage.NOTIFICATION_DISMISSAL to "Notification Dismiss",
    )

    private val accessibilityEventsReceived = AtomicInteger(0)
    private val ocrExecutions = AtomicInteger(0)
    private val debouncerSkips = AtomicInteger(0)
    private val stabilityGateSkips = AtomicInteger(0)
    private val stabilityGateEventNoise = AtomicInteger(0)

    private val lock = Any()

    private data class Session(
        var key: String,
        val pipelineStartNs: Long,
        val stageMs: MutableMap<String, Long> = mutableMapOf(),
        var overlayShownLogged: Boolean = false,
    )

    private var active: Session? = null
    private var offerFirstSeenAtElapsedMs: Long? = null
    private var rideDetectionRecorded = false

    fun onAccessibilityEventReceived() {
        accessibilityEventsReceived.incrementAndGet()
    }

    fun incrementOcrExecutions() {
        ocrExecutions.incrementAndGet()
    }

    fun incrementDebouncerSkips() {
        debouncerSkips.incrementAndGet()
    }

    fun incrementStabilityGateSkips() {
        stabilityGateSkips.incrementAndGet()
    }

    /** Rapid a11y events coalesced while gate is already blocking — not full parse cycles. */
    fun incrementStabilityGateEventNoise() {
        stabilityGateEventNoise.incrementAndGet()
    }

    /** Called when the offer-card heuristic first fires. */
    fun markOfferFirstSeen(elapsedRealtimeMs: Long) {
        synchronized(lock) {
            if (offerFirstSeenAtElapsedMs == null) {
                offerFirstSeenAtElapsedMs = elapsedRealtimeMs
            }
        }
    }

    /** Records first-seen → parse-start wait once per ride session. */
    fun recordRideDetectionToParseStart() {
        synchronized(lock) {
            if (rideDetectionRecorded) return
            val firstSeen = offerFirstSeenAtElapsedMs ?: return
            val gapMs = SystemClock.elapsedRealtime() - firstSeen
            rideDetectionRecorded = true
            if (gapMs > 0L) {
                mergeStageDurationLocked(Stage.RIDE_DETECTION, gapMs)
            }
        }
    }

    fun beginRideSession(offerKey: String) {
        synchronized(lock) {
            val existing = active
            if (existing != null) {
                existing.key = offerKey
                Log.d(TAG, "Ride session key updated key=$offerKey")
            } else {
                active = Session(
                    key = offerKey,
                    pipelineStartNs = System.nanoTime(),
                )
                Log.d(TAG, "Ride session started key=$offerKey")
            }
        }
    }

    fun updateSessionKey(offerKey: String) {
        synchronized(lock) {
            active?.key = offerKey
        }
    }

    /** Ensures overlay completion always has a session even on OCR-only paths. */
    fun ensureRideSession(offerKey: String) {
        synchronized(lock) {
            if (active == null) {
                active = Session(
                    key = offerKey,
                    pipelineStartNs = System.nanoTime(),
                )
                Log.d(TAG, "Ride session ensured key=$offerKey")
            }
        }
    }

    @PublishedApi
    internal fun addStageDuration(stage: String, durationMs: Long) {
        val normalized = normalizeElapsedMs(durationMs)
        if (normalized <= 0L) return
        synchronized(lock) {
            mergeStageDurationLocked(stage, normalized)
        }
    }

    inline fun <T> measure(stage: String, block: () -> T): T {
        ensureRideSession("measure_$stage")
        val startNs = System.nanoTime()
        try {
            return block()
        } finally {
            addStageDuration(stage, elapsedMs(startNs))
        }
    }

    fun finishAndLogReport(reason: String, context: Context? = null) {
        synchronized(lock) {
            val session = active ?: run {
                logAggregateCounters(reason)
                context?.let { ctx ->
                    AcceptanceDiagnostics.appendPerformanceReport(
                        ctx,
                        buildNoSessionPerformanceReport(reason, ctx),
                    )
                }
                return
            }
            if (reason == "overlay_shown" && session.overlayShownLogged) return
            if (reason == "overlay_shown") session.overlayShownLogged = true

            val totalMs = elapsedMs(session.pipelineStartNs)
            val logReport = buildLogReport(session, reason, totalMs)
            Log.i(TAG, logReport)

            context?.let { ctx ->
                AcceptanceDiagnostics.appendPerformanceReport(
                    ctx,
                    buildPerformanceDiagnosticsReport(session, reason, totalMs, ctx),
                )
            }

            if (reason.contains("dismiss", ignoreCase = true)) {
                clearSessionLocked()
            }
        }
    }

    fun logAggregateCounters(trigger: String = "periodic") {
        Log.i(TAG, "=== Aggregate Counters ($trigger) ===\n${aggregateCountersBlock()}")
    }

    /** Test-only reset. */
    internal fun resetForTests() {
        synchronized(lock) {
            clearSessionLocked()
            accessibilityEventsReceived.set(0)
            ocrExecutions.set(0)
            debouncerSkips.set(0)
            stabilityGateSkips.set(0)
            stabilityGateEventNoise.set(0)
        }
    }

    /** Test-only snapshot of accumulated stage timings for the active session. */
    internal fun stageMsSnapshotForTests(): Map<String, Long> =
        synchronized(lock) { active?.stageMs?.toMap() ?: emptyMap() }

    /** Test-only wall-clock latency for the active session. */
    internal fun totalLatencyMsForTests(): Long =
        synchronized(lock) {
            active?.let { elapsedMs(it.pipelineStartNs) } ?: 0L
        }

    /** Test-only measured sum for the active session. */
    internal fun measuredSumMsForTests(): Long =
        synchronized(lock) { active?.let { sumMeasuredStagesMs(it) } ?: 0L }

    private fun clearSessionLocked() {
        active = null
        offerFirstSeenAtElapsedMs = null
        rideDetectionRecorded = false
    }

    private fun mergeStageDurationLocked(stage: String, durationMs: Long) {
        val session = active ?: run {
            active = Session(
                key = "implicit_$stage",
                pipelineStartNs = System.nanoTime(),
            )
            active!!
        }
        session.stageMs.merge(stage, durationMs) { accumulated, added -> accumulated + added }
    }

    private fun normalizeElapsedMs(durationMs: Long): Long =
        if (durationMs <= 0L) 0L else max(1L, durationMs)

    @PublishedApi
    internal fun elapsedMs(startNs: Long, endNs: Long = System.nanoTime()): Long {
        val nano = endNs - startNs
        if (nano <= 0L) return 0L
        return max(1L, nano / 1_000_000L)
    }

    private fun sumMeasuredStagesMs(session: Session): Long =
        orderedStages.sumOf { session.stageMs[it] ?: 0L }

    private fun buildLogReport(session: Session, reason: String, totalMs: Long): String {
        val measuredSumMs = sumMeasuredStagesMs(session)
        val gapMs = (totalMs - measuredSumMs).coerceAtLeast(0L)
        return buildString {
            appendLine("=== Ride Pipeline Report ($reason) key=${session.key} ===")
            orderedStages.forEach { stage -> appendStageLine(this, session, stage) }
            appendLine("Measured Stages Sum: $measuredSumMs ms")
            appendLine("Unaccounted/Gap: $gapMs ms")
            appendLine("Total Latency (wall-clock): $totalMs ms")
            append(aggregateCountersBlock())
        }
    }

    private fun buildPerformanceDiagnosticsReport(
        session: Session,
        reason: String,
        totalMs: Long,
        context: Context,
    ): String {
        val measuredSumMs = sumMeasuredStagesMs(session)
        val gapMs = (totalMs - measuredSumMs).coerceAtLeast(0L)
        val slowest = findSlowestStage(session.stageMs)
        val bottleneck = buildBottleneckExplanation(totalMs, slowest, session.stageMs)
        return buildString {
            appendLine("===== Performance Diagnostics ($reason) key=${session.key} =====")
            appendLine("Device Model: ${Build.MODEL.orEmpty()}")
            appendLine("Android Version: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("CPU ABI: ${Build.SUPPORTED_ABIS.firstOrNull().orEmpty()}")
            appendLine("Available Memory: ${readAvailableMemoryMb(context)} MB")
            appendLine("--- Timing (ms) ---")
            orderedStages.forEach { stage ->
                val label = displayStageNames[stage] ?: stage
                val ms = session.stageMs[stage] ?: 0L
                appendLine("$label: $ms")
            }
            appendLine("Measured Stages Sum: $measuredSumMs")
            appendLine("Unaccounted/Gap: $gapMs")
            appendLine("Total Latency (wall-clock): $totalMs")
            appendLine("--- Counters ---")
            appendLine("Accessibility Events Received: ${accessibilityEventsReceived.get()}")
            appendLine("Duplicate Events Ignored: ${debouncerSkips.get()}")
            appendLine("OCR Execution Count: ${ocrExecutions.get()}")
            appendLine("Processing Cycles Skipped: ${stabilityGateSkips.get()}")
            appendLine("Stability Gate Event Noise (coalesced): ${stabilityGateEventNoise.get()}")
            appendLine("--- Analysis ---")
            appendLine("Slowest Stage: ${slowest?.let { "${displayStageNames[it.first] ?: it.first} (${it.second} ms)" } ?: "n/a"}")
            appendLine("Performance Bottleneck: $bottleneck")
            if (totalMs > SLOW_TOTAL_MS) {
                appendLine("Latency Note: ${explainHighLatency(totalMs, slowest, session.stageMs, gapMs)}")
            }
        }.trimEnd()
    }

    private fun readAvailableMemoryMb(context: Context): Int {
        val memInfo = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .getMemoryInfo(memInfo)
        return (memInfo.availMem / (1024 * 1024)).toInt()
    }

    private fun findSlowestStage(stageMs: Map<String, Long>): Pair<String, Long>? =
        stageMs.filterValues { it > 0L }.maxByOrNull { it.value }?.toPair()

    private fun buildBottleneckExplanation(
        totalMs: Long,
        slowest: Pair<String, Long>?,
        stageMs: Map<String, Long>,
    ): String {
        if (slowest == null || slowest.second <= 0L) {
            return if (totalMs > SLOW_TOTAL_MS) {
                "Total latency ${totalMs}ms exceeds ${SLOW_TOTAL_MS}ms but no stage breakdown recorded"
            } else {
                "No measurable stage cost"
            }
        }
        val label = displayStageNames[slowest.first] ?: slowest.first
        val sharePct = (slowest.second * 100L / totalMs.coerceAtLeast(1L)).coerceIn(0L, 100L)
        return if (totalMs > SLOW_TOTAL_MS) {
            "$label (${slowest.second} ms, $sharePct% of total) — ${stageBottleneckHint(slowest.first)}"
        } else {
            "$label (${slowest.second} ms)"
        }
    }

    private fun explainHighLatency(
        totalMs: Long,
        slowest: Pair<String, Long>?,
        stageMs: Map<String, Long>,
        gapMs: Long,
    ): String {
        if (slowest == null) {
            return "Total ${totalMs}ms > ${SLOW_TOTAL_MS}ms with no stage timings captured"
        }
        val label = displayStageNames[slowest.first] ?: slowest.first
        val ocrMs = stageMs[Stage.OCR] ?: 0L
        val a11yMs = (stageMs[Stage.ACCESSIBILITY_EVENT] ?: 0L) +
            (stageMs[Stage.TREE_TRAVERSAL] ?: 0L) +
            (stageMs[Stage.TEXT_EXTRACTION] ?: 0L)
        val parts = mutableListOf<String>()
        parts += "Total ${totalMs}ms exceeds ${SLOW_TOTAL_MS}ms target"
        parts += "slowest=$label (${slowest.second}ms)"
        if (gapMs > 0L) {
            parts += "${gapMs}ms unaccounted (thread scheduling / waits between stages)"
        }
        if (ocrMs >= SLOW_TOTAL_MS / 2) {
            parts += "OCR contributed ${ocrMs}ms"
        }
        if (a11yMs >= SLOW_TOTAL_MS / 2) {
            parts += "accessibility path contributed ${a11yMs}ms"
        }
        val skipped = stabilityGateSkips.get()
        if (skipped > 0) {
            parts += "$skipped UI stability waits deferred processing"
        }
        return parts.joinToString("; ")
    }

    private fun stageBottleneckHint(stage: String): String = when (stage) {
        Stage.OCR -> "screen capture and ML Kit text recognition dominate pipeline cost"
        Stage.RIDE_DETECTION -> "offer card was visible before parsing started"
        Stage.TREE_TRAVERSAL -> "walking the accessibility node tree is expensive on large Uber layouts"
        Stage.TEXT_EXTRACTION -> "collecting visible text from many nodes adds traversal overhead"
        Stage.ACCESSIBILITY_EVENT -> "accessibility event handling blocked before downstream work"
        Stage.RIDE_PARSING -> "regex and fare parsing on large OCR payloads"
        Stage.RIDE_OBJECT_CREATION -> "building ParsedRide from extracted fields"
        Stage.PAYMENT_DETECTION -> "payment label resolution required extra OCR or tree reads"
        Stage.VALIDATION -> "ride validation rules ran longer than usual"
        Stage.CALCULATION -> "value calculation or history lookup added latency"
        Stage.NOTIFICATION_BUILD -> "overlay layout inflation on main thread"
        Stage.NOTIFICATION_DISPLAY -> "WindowManager addView blocked on UI thread"
        Stage.OVERLAY_UPDATE -> "payment badge refresh on visible overlay"
        Stage.NOTIFICATION_DISMISSAL -> "overlay removal blocked on UI thread"
        else -> "stage dominated end-to-end latency"
    }

    private fun appendStageLine(builder: StringBuilder, session: Session, stage: String) {
        val ms = session.stageMs[stage] ?: 0L
        builder.appendLine("$stage: $ms ms")
    }

    private fun buildNoSessionPerformanceReport(reason: String, context: Context): String =
        buildString {
            appendLine("===== Performance Diagnostics ($reason) =====")
            appendLine("Device Model: ${Build.MODEL.orEmpty()}")
            appendLine("Android Version: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("CPU ABI: ${Build.SUPPORTED_ABIS.firstOrNull().orEmpty()}")
            appendLine("Available Memory: ${readAvailableMemoryMb(context)} MB")
            appendLine("--- Timing (ms) ---")
            appendLine("Note: no active ride session — stage timings unavailable")
            appendLine("--- Counters ---")
            appendLine("Accessibility Events Received: ${accessibilityEventsReceived.get()}")
            appendLine("Duplicate Events Ignored: ${debouncerSkips.get()}")
            appendLine("OCR Execution Count: ${ocrExecutions.get()}")
            appendLine("Processing Cycles Skipped: ${stabilityGateSkips.get()}")
            appendLine("Stability Gate Event Noise (coalesced): ${stabilityGateEventNoise.get()}")
            appendLine("--- Analysis ---")
            appendLine("Slowest Stage: n/a")
            appendLine("Performance Bottleneck: session not started before overlay")
        }.trimEnd()

    private fun aggregateCountersBlock(): String = buildString {
        appendLine("Accessibility events received: ${accessibilityEventsReceived.get()}")
        appendLine("OCR executions: ${ocrExecutions.get()}")
        appendLine("Duplicate events ignored (EventDebouncer): ${debouncerSkips.get()}")
        appendLine("Skipped processing cycles (UiStabilityGate): ${stabilityGateSkips.get()}")
        appendLine("Stability gate event noise (coalesced): ${stabilityGateEventNoise.get()}")
    }
}
