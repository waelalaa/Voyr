package com.example.tripvalue.pipeline

import android.os.SystemClock
import android.util.Log
import com.example.tripvalue.MyAccessibilityService
import com.example.tripvalue.PendingRide
import com.example.tripvalue.performance.CPUOptimizer

/**
 * Single entry point for ride detection → overlay → background OCR.
 *
 * Required sequence:
 *   A11Y_* → PENDING_RIDE → TRIP_VALUE → OVERLAY_RENDER → OCR_BACKGROUND_* → OVERLAY_UPDATED
 *
 * Primary full-screen OCR is forbidden before [PipelineState.OVERLAY_RENDERED] when
 * accessibility already has fare + pickup + trip.
 */
enum class PipelineState {
    IDLE,
    WAITING_FOR_RIDE,
    RIDE_DETECTED,
    OVERLAY_RENDERED,
    BACKGROUND_REFINEMENT,
    WAITING_NEXT_RIDE,
}

object RidePipelineCoordinator {
    private const val TAG = "TripValuePipeline"
    private const val CONTENT_HASH_DEDUP_TTL_MS = 2_500L
    private const val FAST_SCAN_BURST_MIN_MS = 250L

    @Volatile
    private var state = PipelineState.WAITING_FOR_RIDE

    @Volatile
    private var currentOfferKey = ""

    @Volatile
    private var lastContentHash = 0

    @Volatile
    private var lastContentHashAtMs = 0L

    @Volatile
    private var backgroundRefinementRequested = false

    @Volatile
    private var backgroundRefinementCompleted = false

    @Volatile
    private var backgroundRefinementOfferKey = ""

    @Volatile
    private var lastFastScanBurstAtMs = 0L

    /**
     * Delegates overlay render and OCR capture to [OcrCaptureService] without
     * rewriting overlay UI or OCR parsers.
     */
    interface Actions {
        fun clearPresentationGates(reason: String)
        fun renderOverlayFromAccessibility(source: String): Boolean
        fun scheduleBackgroundOcrCapture(source: String)
        fun requestPrimaryOcrFallback()
        fun isOverlayVisible(): Boolean
        fun shouldScheduleBackgroundRefinement(): Boolean
        fun invalidateCardCache(reason: String)
    }

    @Volatile
    private var actions: Actions? = null

    fun registerActions(actions: Actions?) {
        this.actions = actions
    }

    fun currentState(): PipelineState = state

    fun isOverlayRenderedOrLater(): Boolean =
        state == PipelineState.OVERLAY_RENDERED ||
            state == PipelineState.BACKGROUND_REFINEMENT

    /**
     * Called from [MyAccessibilityService.cacheAccessibilityOffer] after parsing
     * and session / PendingRide setup.
     */
    fun onAccessibilityOfferDetected(
        ride: PendingRide,
        isNewOffer: Boolean,
        contentHash: Int,
        source: String = "accessibility_offer"
    ) {
        val key = offerKey(ride)
        val sufficient = hasSufficientRideData(ride)
        onContentHashSeen(contentHash, key)

        if (isNewOffer) {
            resetForNewOffer(key, contentHash)
            actions?.invalidateCardCache("new_accessibility_offer")
            actions?.clearPresentationGates("new_accessibility_offer")
            Log.i(TAG, "New offer detected key=$key sufficient=$sufficient session=${com.example.tripvalue.RideSessionManager.currentSessionId()}")
        }

        state = PipelineState.RIDE_DETECTED
        currentOfferKey = key

        if (!sufficient) {
            Log.i(TAG, "RIDE_DETECTED incomplete_a11y key=$key → OCR-primary fallback permitted")
            actions?.requestPrimaryOcrFallback()
            return
        }

        Log.i(TAG, "RIDE_DETECTED sufficient_a11y key=$key → overlay-first")
        tryRenderOverlayAndScheduleBackground(source, isNewOffer)
    }

    /** Fast wake from accessibility burst — never primary OCR when a11y is complete. */
    fun onFastScanBurstRequested() {
        if (CPUOptimizer.shouldReduceBackgroundWork()) return
        val act = actions ?: return
        if (act.isOverlayVisible()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastFastScanBurstAtMs < FAST_SCAN_BURST_MIN_MS) return
        lastFastScanBurstAtMs = now

        if (MyAccessibilityService.hasSufficientFreshAccessibilityOffer()) {
            Log.d(TAG, "FAST_SCAN_BURST overlay-only")
            tryRenderOverlayAndScheduleBackground("fast_scan_a11y", isNewOffer = false)
            return
        }

        Log.d(TAG, "FAST_SCAN_BURST primary OCR fallback")
        act.requestPrimaryOcrFallback()
    }

    /**
     * Scan-loop and capture entry: show overlay immediately when a11y is ready.
     * Returns true when capture should not proceed to primary OCR.
     */
    fun attemptOverlayBeforeOcr(source: String): Boolean {
        if (isOverlayRenderedOrLater()) return false
        if (!MyAccessibilityService.hasSufficientFreshAccessibilityOffer()) return false
        return tryRenderOverlayAndScheduleBackground(source, isNewOffer = false)
    }

    fun onOverlayRendered(offerKey: String) {
        state = PipelineState.OVERLAY_RENDERED
        if (offerKey.isNotEmpty()) {
            currentOfferKey = offerKey
        }
        Log.i(TAG, "OVERLAY_RENDERED key=$currentOfferKey")
    }

    fun onBackgroundOcrStarted() {
        if (isOverlayRenderedOrLater()) {
            state = PipelineState.BACKGROUND_REFINEMENT
            Log.d(TAG, "BACKGROUND_REFINEMENT started key=$currentOfferKey")
        }
    }

    fun onBackgroundOcrCompleted(offerKey: String) {
        backgroundRefinementCompleted = true
        backgroundRefinementOfferKey = offerKey
        backgroundRefinementRequested = false
        if (state == PipelineState.BACKGROUND_REFINEMENT) {
            state = PipelineState.OVERLAY_RENDERED
        }
        Log.d(TAG, "BACKGROUND_REFINEMENT completed key=$offerKey")
    }

    fun onBackgroundOcrRefinementReset() {
        backgroundRefinementCompleted = false
        backgroundRefinementOfferKey = ""
        backgroundRefinementRequested = false
    }

    fun onRideFinished(reason: String) {
        Log.i(TAG, "RIDE_FINISHED reason=$reason prevState=$state")
        state = PipelineState.WAITING_NEXT_RIDE
        currentOfferKey = ""
        lastContentHash = 0
        lastContentHashAtMs = 0L
        backgroundRefinementRequested = false
        backgroundRefinementCompleted = false
        backgroundRefinementOfferKey = ""
        state = PipelineState.WAITING_FOR_RIDE
    }

    fun scheduleBackgroundOcrIfNeeded(source: String) {
        if (!isOverlayRenderedOrLater()) {
            Log.d(TAG, "BACKGROUND_OCR_BLOCKED state=$state source=$source")
            return
        }
        val act = actions ?: return
        if (!act.shouldScheduleBackgroundRefinement() && source != "payment_pending") {
            Log.d(TAG, "BACKGROUND_OCR_SKIP_ALREADY_DONE source=$source")
            return
        }
        backgroundRefinementRequested = true
        act.scheduleBackgroundOcrCapture(source)
        Log.d(TAG, "BACKGROUND_OCR_SCHEDULED source=$source state=$state")
    }

    fun requestBackgroundRefinement(source: String) {
        backgroundRefinementRequested = true
        scheduleBackgroundOcrIfNeeded(source)
    }

    fun markBackgroundRefinementCompleted(offerKey: String) {
        onBackgroundOcrCompleted(offerKey)
    }

    /** Primary OCR is only allowed before overlay when accessibility data is incomplete. */
    fun shouldRunPrimaryOcr(): Boolean {
        if (isOverlayRenderedOrLater()) return false
        if (MyAccessibilityService.hasSufficientFreshAccessibilityOffer()) return false
        return state == PipelineState.RIDE_DETECTED ||
            state == PipelineState.WAITING_FOR_RIDE ||
            state == PipelineState.IDLE
    }

    /** Background OCR only after first overlay paint. */
    fun shouldRunBackgroundOcr(): Boolean {
        if (!isOverlayRenderedOrLater()) return false
        if (backgroundRefinementRequested) return true
        return actions?.shouldScheduleBackgroundRefinement() == true
    }

    /** Throttled card-gone watch while overlay is visible (no primary OCR). */
    fun shouldRunCardVisibilityCheck(): Boolean {
        return actions?.isOverlayVisible() == true && !backgroundRefinementRequested
    }

    fun shouldRunOcr(): Boolean =
        shouldRunPrimaryOcr() || shouldRunBackgroundOcr()

    fun shouldBlockPrimaryOcrForA11yComplete(): Boolean =
        MyAccessibilityService.hasSufficientFreshAccessibilityOffer() &&
            !isOverlayRenderedOrLater()

    fun shouldSkipOcrForUnchangedContent(contentHash: Int, offerKey: String): Boolean {
        if (backgroundRefinementRequested) return false

        val now = SystemClock.elapsedRealtime()
        val hashUnchanged = contentHash != 0 &&
            contentHash == lastContentHash &&
            now - lastContentHashAtMs < CONTENT_HASH_DEDUP_TTL_MS
        val offerUnchanged = offerKey.isNotEmpty() && offerKey == currentOfferKey
        val overlayVisible = actions?.isOverlayVisible() == true

        if (overlayVisible && hashUnchanged && offerUnchanged) {
            Log.d(TAG, "OCR_SKIPPED_UNCHANGED overlay hash=$contentHash key=$offerKey")
            return true
        }
        if (!overlayVisible && hashUnchanged) {
            Log.d(TAG, "OCR_SKIPPED_UNCHANGED idle hash=$contentHash")
            return true
        }

        if (contentHash != 0) {
            lastContentHash = contentHash
            lastContentHashAtMs = now
        }
        return false
    }

    fun noteContentHash(contentHash: Int) {
        if (contentHash == 0) return
        if (contentHash != lastContentHash) {
            lastContentHash = contentHash
            lastContentHashAtMs = SystemClock.elapsedRealtime()
            backgroundRefinementCompleted = false
        }
    }

    fun isBackgroundRefinementRequested(): Boolean = backgroundRefinementRequested

    fun setBackgroundRefinementRequested(requested: Boolean) {
        backgroundRefinementRequested = requested
    }

    private fun tryRenderOverlayAndScheduleBackground(source: String, isNewOffer: Boolean): Boolean {
        val act = actions ?: return false
        val renderSource = if (isNewOffer) source else "${source}_refresh"
        if (!act.renderOverlayFromAccessibility(renderSource)) {
            if (act.isOverlayVisible()) {
                onOverlayRendered(currentOfferKey)
                scheduleBackgroundOcrIfNeeded(source)
                return true
            }
            return false
        }
        val key = MyAccessibilityService.getAccessibilityOfferKey().ifEmpty { currentOfferKey }
        onOverlayRendered(key)
        scheduleBackgroundOcrIfNeeded(source)
        return true
    }

    private fun resetForNewOffer(key: String, contentHash: Int) {
        currentOfferKey = key
        if (contentHash != 0) {
            lastContentHash = contentHash
            lastContentHashAtMs = SystemClock.elapsedRealtime()
        }
        backgroundRefinementRequested = false
        backgroundRefinementCompleted = false
        backgroundRefinementOfferKey = ""
    }

    private fun onContentHashSeen(contentHash: Int, offerKey: String) {
        if (contentHash != 0 && contentHash != lastContentHash) {
            lastContentHash = contentHash
            lastContentHashAtMs = SystemClock.elapsedRealtime()
            backgroundRefinementCompleted = false
        }
        if (offerKey.isNotEmpty()) {
            currentOfferKey = offerKey
        }
    }

    private fun offerKey(ride: PendingRide): String =
        "${ride.fare}-${ride.pickup}-${ride.trip}"

    private fun hasSufficientRideData(ride: PendingRide): Boolean =
        ride.fare > 0.0 && ride.pickup > 0.0 && ride.trip > 0.0
}
