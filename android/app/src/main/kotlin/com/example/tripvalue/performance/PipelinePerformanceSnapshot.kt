package com.example.tripvalue.performance

import android.content.Context
import com.example.tripvalue.AcceptanceDiagnostics
import com.example.tripvalue.OcrCaptureService

/**
 * Live pipeline + adaptive performance metrics for the Diagnostics Performance UI.
 */
object PipelinePerformanceSnapshot {

    fun collect(context: Context): Map<String, Any?> {
        val pipeline = AcceptanceDiagnostics.latestPipelineMetrics(context)
        val profile = PerformanceManager.getProfile()
        val adaptive = PerformanceManager.getAdaptiveParams()
        val optimizer = PerformanceManager.getEffectiveOptimizerSettings()

        fun pipelineMs(event: String, detailKey: String = ""): Long? {
            val raw = pipeline[event].orEmpty()
            if (raw.isBlank()) return null
            if (detailKey.isNotEmpty()) {
                Regex("""(?:^|\s)${Regex.escape(detailKey)}=(\d+)""")
                    .find(raw)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.toLongOrNull()
                    ?.let { return it }
            }
            return Regex("""(?:pipelineMs|durationMs|elapsedMs|a11yLatencyMs|overlayLatencyMs)=(\d+)""")
                .findAll(raw)
                .mapNotNull { it.groupValues.getOrNull(1)?.toLongOrNull() }
                .firstOrNull()
                ?: raw.trim().toLongOrNull()
        }

        val accessibilityLatencyMs = pipelineMs("ACCESSIBILITY_COMPLETE", "a11yLatencyMs")
            ?: pipelineMs("ACCESSIBILITY_COMPLETE", "elapsedMs")
            ?: pipelineMs("A11Y_OFFER_DETECTED", "elapsedMs")
            ?: pipelineMs("A11Y_DETECTED", "elapsedMs")
        val overlayLatencyMs = pipelineMs("OVERLAY_RENDER", "overlayLatencyMs")
            ?: pipelineMs("OVERLAY_FIRST_PAINT_MS", "overlayLatencyMs")
            ?: pipelineMs("OVERLAY_READY", "elapsedMs")
        val totalPipelineMs = pipelineMs("PIPELINE_TOTAL_MS")
            ?: pipelineMs("OVERLAY_FIRST_PAINT_MS", "pipelineMs")
            ?: pipelineMs("OVERLAY_RENDER", "pipelineMs")
            ?: pipelineMs("OVERLAY_RENDER", "elapsedMs")
            ?: pipelineMs("TRIP_VALUE_CALCULATED", "elapsedMs")
        val ocrBackgroundEndMs = pipelineMs("OCR_BACKGROUND_END", "durationMs")
        val ocrEndMs = pipelineMs("OCR_END", "durationMs")

        val skipOcrReason = listOf(
            "OCR_SKIPPED_A11Y_FRESH",
            "OCR_SKIPPED_IN_FLIGHT",
            "OCR_SKIPPED_UNCHANGED_SCREEN",
            "SKIPPED_DUPLICATE_RIDE",
            "SKIPPED_DUPLICATE_SCREEN"
        ).firstNotNullOfOrNull { key ->
            pipeline[key]?.takeIf { it.isNotBlank() }?.let { key }
        }.orEmpty()

        return linkedMapOf(
            "accessibilityLatencyMs" to accessibilityLatencyMs,
            "ocrLatencyMs" to (ocrBackgroundEndMs ?: ocrEndMs),
            "overlayLatencyMs" to overlayLatencyMs,
            "totalPipelineMs" to totalPipelineMs,
            "deviceTier" to (profile?.tier?.name ?: adaptive?.tier?.name ?: "UNKNOWN"),
            "performanceProfile" to profile?.logSummary().orEmpty(),
            "adaptiveParams" to adaptive?.logSummary().orEmpty(),
            "skipOcrWhenA11yFresh" to PerformanceManager.skipOcrWhenA11yFresh(),
            "skipOcrDecision" to skipOcrReason,
            "backgroundOcrStatus" to OcrCaptureService.backgroundOcrStatus(),
            "ocrInFlight" to OcrCaptureService.isOcrInFlight(),
            "idleScanIntervalMs" to optimizer?.idleScanIntervalMs,
            "overlayScanIntervalMs" to optimizer?.overlayScanIntervalMs,
            "pipelineMarkers" to pipeline,
        )
    }
}
