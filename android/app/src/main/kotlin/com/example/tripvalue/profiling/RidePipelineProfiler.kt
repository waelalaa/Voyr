package com.example.tripvalue.profiling

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.example.tripvalue.AcceptanceDiagnostics
import java.util.concurrent.atomic.AtomicInteger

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
        const val RIDE_PARSING = "Ride Parsing"
        const val PAYMENT_DETECTION = "Payment Detection"
        const val VALIDATION = "Validation"
        const val CALCULATION = "Calculation"
        const val NOTIFICATION_BUILD = "Notification Build"
        const val NOTIFICATION_DISPLAY = "Notification Display"
        const val NOTIFICATION_DISMISSAL = "Notification Dismissal"
    }

    private val orderedStages = listOf(
        Stage.ACCESSIBILITY_EVENT,
        Stage.TREE_TRAVERSAL,
        Stage.TEXT_EXTRACTION,
        Stage.OCR,
        Stage.RIDE_PARSING,
        Stage.PAYMENT_DETECTION,
        Stage.VALIDATION,
        Stage.CALCULATION,
        Stage.NOTIFICATION_BUILD,
        Stage.NOTIFICATION_DISPLAY,
        Stage.NOTIFICATION_DISMISSAL,
    )

    private val displayStageNames = mapOf(
        Stage.ACCESSIBILITY_EVENT to "Accessibility Event",
        Stage.TREE_TRAVERSAL to "Accessibility Tree Traversal",
        Stage.TEXT_EXTRACTION to "Text Extraction",
        Stage.OCR to "OCR",
        Stage.RIDE_PARSING to "Ride Parsing",
        Stage.PAYMENT_DETECTION to "Payment Method Detection",
        Stage.VALIDATION to "Ride Validation",
        Stage.CALCULATION to "Ride Calculation",
        Stage.NOTIFICATION_BUILD to "Notification Build",
        Stage.NOTIFICATION_DISPLAY to "Notification Display",
        Stage.NOTIFICATION_DISMISSAL to "Notification Dismiss",
    )

    private val accessibilityEventsReceived = AtomicInteger(0)
    private val ocrExecutions = AtomicInteger(0)
    private val debouncerSkips = AtomicInteger(0)
    private val stabilityGateSkips = AtomicInteger(0)
    private val stabilityGateEventNoise = AtomicInteger(0)

    private val lock = Any()

    private data class Session(
        val key: String,
        val pipelineStartNs: Long,
        val stageMs: MutableMap<String, Long> = mutableMapOf(),
        var overlayShownLogged: Boolean = false,
    )

    private var active: Session? = null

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

    fun beginRideSession(offerKey: String) {
        synchronized(lock) {
            active = Session(
                key = offerKey,
                pipelineStartNs = System.nanoTime(),
            )
            Log.d(TAG, "Ride session started key=$offerKey")
        }
    }

    /** Ensures overlay completion always has a session even on OCR-only paths. */
    fun ensureRideSession(offerKey: String) {
        synchronized(lock) {
            if (active == null) {
                beginRideSession(offerKey)
            }
        }
    }

    fun addStageDuration(stage: String, durationMs: Long) {
        if (durationMs <= 0L) return
        synchronized(lock) {
            val session = active ?: return
            session.stageMs.merge(stage, durationMs) { accumulated, added -> accumulated + added }
        }
    }

    inline fun <T> measure(stage: String, block: () -> T): T {
        val startNs = System.nanoTime()
        try {
            return block()
        } finally {
            addStageDuration(stage, (System.nanoTime() - startNs) / 1_000_000L)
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

            val totalMs = (System.nanoTime() - session.pipelineStartNs) / 1_000_000L
            val logReport = buildLogReport(session, reason, totalMs)
            Log.i(TAG, logReport)

            context?.let { ctx ->
                AcceptanceDiagnostics.appendPerformanceReport(
                    ctx,
                    buildPerformanceDiagnosticsReport(session, reason, totalMs, ctx),
                )
            }

            if (reason.contains("dismiss", ignoreCase = true)) {
                active = null
            }
        }
    }

    fun logAggregateCounters(trigger: String = "periodic") {
        Log.i(TAG, "=== Aggregate Counters ($trigger) ===\n${aggregateCountersBlock()}")
    }

    private fun buildLogReport(session: Session, reason: String, totalMs: Long): String =
        buildString {
            appendLine("=== Ride Pipeline Report ($reason) key=${session.key} ===")
            orderedStages.forEach { stage -> appendStageLine(this, session, stage) }
            appendLine("Total Latency: $totalMs ms")
            append(aggregateCountersBlock())
        }

    private fun buildPerformanceDiagnosticsReport(
        session: Session,
        reason: String,
        totalMs: Long,
        context: Context,
    ): String {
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
            appendLine("Total Latency: $totalMs")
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
                appendLine("Latency Note: ${explainHighLatency(totalMs, slowest, session.stageMs)}")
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
        Stage.TREE_TRAVERSAL -> "walking the accessibility node tree is expensive on large Uber layouts"
        Stage.TEXT_EXTRACTION -> "collecting visible text from many nodes adds traversal overhead"
        Stage.ACCESSIBILITY_EVENT -> "accessibility event handling blocked before downstream work"
        Stage.RIDE_PARSING -> "regex and fare parsing on large OCR payloads"
        Stage.PAYMENT_DETECTION -> "payment label resolution required extra OCR or tree reads"
        Stage.VALIDATION -> "ride validation rules ran longer than usual"
        Stage.CALCULATION -> "value calculation or history lookup added latency"
        Stage.NOTIFICATION_BUILD -> "overlay layout inflation on main thread"
        Stage.NOTIFICATION_DISPLAY -> "WindowManager addView blocked on UI thread"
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

