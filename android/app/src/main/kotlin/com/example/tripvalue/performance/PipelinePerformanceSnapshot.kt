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
            return Regex("""(?:${detailKey}|pipelineMs|durationMs)=(\d+)""")
                .find(raw)
                ?.groupValues
                ?.getOrNull(1)
                ?.toLongOrNull()
                ?: raw.toLongOrNull()
        }

        val overlayFirstPaintMs = pipelineMs("OVERLAY_FIRST_PAINT_MS")
            ?: pipelineMs("PIPELINE_TOTAL_MS")
            ?: pipelineMs("OVERLAY_RENDER", "pipelineMs")
        val ocrEndMs = pipelineMs("OCR_END", "durationMs")
        val ocrBackgroundEndMs = pipelineMs("OCR_BACKGROUND_END", "durationMs")

        val skipOcrReason = listOf(
            "OCR_SKIPPED_A11Y_FRESH",
            "OCR_SKIPPED_IN_FLIGHT"
        ).firstNotNullOfOrNull { key ->
            pipeline[key]?.takeIf { it.isNotBlank() }?.let { key }
        }.orEmpty()

        return linkedMapOf(
            "accessibilityLatencyMs" to overlayFirstPaintMs,
            "ocrLatencyMs" to (ocrBackgroundEndMs ?: ocrEndMs),
            "overlayLatencyMs" to overlayFirstPaintMs,
            "totalPipelineMs" to overlayFirstPaintMs,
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
