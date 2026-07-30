package com.example.tripvalue

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import com.example.tripvalue.accessibility.AccessibilityNodeReader
import com.example.tripvalue.accessibility.EventDebouncer
import com.example.tripvalue.accessibility.UiStabilityGate
import com.example.tripvalue.detection.AccessibilityParser
import com.example.tripvalue.device.ProfileManager
import com.example.tripvalue.performance.PerformanceManager
import com.example.tripvalue.profiling.RidePipelineProfiler
import android.os.Process
import kotlin.math.max

class MyAccessibilityService : AccessibilityService() {
    private data class PendingDecision(
        val token: Long,
        val ride: PendingRide,
        val acceptedTripWasAlreadyActive: Boolean,
        val userInitiatedAccept: Boolean,
        val createdAtMs: Long
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val a11yThread = HandlerThread("TripValueA11y").apply { start() }
    private val a11yHandler = Handler(a11yThread.looper)
    private val screenDebouncer = EventDebouncer(minIntervalMs = 60L)
    private val uiStabilityGate = UiStabilityGate()
    private var decisionToken = 0L
    private var pendingDecision: PendingDecision? = null
    private val pendingDecisionCallbacks = mutableListOf<Runnable>()
    private var lastSentKey = ""
    private var lastSentAt = 0L
    private var watchedOfferRide: PendingRide? = null
    private var offerWatchStartedAt = 0L
    private var offerMissingChecks = 0
    private var accessibilityOfferRide: PendingRide? = null
    private var accessibilityOfferObservedAt = 0L
    private var accessibilityOfferKey = ""
    private var accessibilityOfferWasOverActiveTrip = false
    private var stableScreenWasAcceptedTrip = false
    private var recentlyGoneRide: PendingRide? = null
    private var recentlyGoneAtMs = 0L
    private var lastAcceptLikeClickAtMs = 0L
    private var nonClickRefreshQueued = false
    private var lastNonClickRefreshAtMs = 0L
    private var offerCardFirstSeenAtMs = 0L
    private var stabilityDeferredRetries = 0
    private var lastPaymentContentHash = 0
    private var lastParsedContentHash = 0
    @Volatile
    private var cachedPayment: Boolean? = null
    @Volatile
    private var a11yCompleteOffer = false
    private val nonClickRefreshRunnable = Runnable {
        nonClickRefreshQueued = false
        lastNonClickRefreshAtMs = android.os.SystemClock.elapsedRealtime()
        a11yHandler.post { processNonClickUberScreenBackground() }
    }
    private var lastUberA11yEventAtMs = 0L
    private val inactivityWatchdogRunnable = Runnable { checkInactivityTimeout() }

    /** No cached offer yet — parse eagerly instead of waiting for map bursts to settle. */
    private fun isEagerOfferDetection(): Boolean {
        val adaptive = PerformanceManager.getAdaptiveParams()
        if (adaptive?.eagerDetectionEnabled == true) {
            return !OcrCaptureService.isDecisionOverlayVisible()
        }
        return !OcrCaptureService.isDecisionOverlayVisible() &&
            !PendingRideStore.hasFresh() &&
            pendingDecision == null &&
            accessibilityOfferRide == null
    }

    private fun isOfferCardLikelyVisible(screenText: String): Boolean =
        screenText.isNotBlank() && (
            hasVisibleOfferCard(screenText) ||
                isOfferScreen(screenText) ||
                isReservationScreen(screenText)
            )

    /**
     * Bypass stability waits when an offer card is visible or the session is
     * actively detecting a new card — even if overlay was recently dismissed.
     */
    private fun shouldBypassStabilityGate(screenText: String = latestUberScreenText): Boolean {
        if (isEagerOfferDetection()) {
            Log.d(TAG, "STABILITY_BYPASS_EAGER reason=eager_detection")
            return true
        }
        if (offerCardFirstSeenAtMs > 0L && RideSessionManager.isActive() &&
            !OcrCaptureService.isDecisionOverlayVisible()
        ) {
            Log.d(TAG, "STABILITY_BYPASS_EAGER reason=offer_session_active")
            return true
        }
        if (isOfferCardLikelyVisible(screenText) && !OcrCaptureService.isDecisionOverlayVisible()) {
            Log.d(TAG, "STABILITY_BYPASS_EAGER reason=offer_card_visible")
            return true
        }
        return false
    }

    private fun applyAdaptivePerformanceParams() {
        val params = PerformanceManager.getAdaptiveParams() ?: return
        screenDebouncer.setMinIntervalMs(params.debounceMs)
        uiStabilityGate.configure(
            quietPeriodMs = params.stabilityGateQuietMs,
            burstThreshold = params.stabilityBurstThreshold,
            offerCardQuietPeriodMs = params.stabilityOfferCardQuietMs
        )
        Process.setThreadPriority(a11yThread.threadId, params.threadPriority)
    }

    private fun scheduleNonClickRefresh(preferredDelayMs: Long? = null) {
        val elapsed = android.os.SystemClock.elapsedRealtime() - lastNonClickRefreshAtMs
        val stabilityRemaining =
            (uiStabilityGate.blockedUntilMs() - android.os.SystemClock.elapsedRealtime())
                .coerceAtLeast(0L)
        val delayMs = preferredDelayMs ?: when {
            shouldBypassStabilityGate() -> 0L
            stabilityRemaining > 0L -> stabilityRemaining.coerceAtMost(200L)
            else -> (80L - elapsed).coerceAtLeast(0L)
        }
        // Coalesce bursts: one parse runnable per stability window.
        nonClickRefreshQueued = true
        mainHandler.removeCallbacks(nonClickRefreshRunnable)
        mainHandler.postDelayed(nonClickRefreshRunnable, delayMs)
    }
    private val overlayShownReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_DECISION_OVERLAY_SHOWN) return
            Log.d(TAG, "OVERLAY_WATCH_SIGNAL_RECEIVED")
            // OCR owns disappearance confirmation. Uber's accessibility tree
            // frequently omits a still-visible offer card.
        }
    }
    private val offerCardWatch = object : Runnable {
        override fun run() {
            if (!OcrCaptureService.isDecisionOverlayVisible()) {
                watchedOfferRide = null
                offerMissingChecks = 0
                return
            }

            val elapsed = android.os.SystemClock.elapsedRealtime() - offerWatchStartedAt
            if (elapsed < 400L) {
                mainHandler.postDelayed(this, 100L)
                return
            }

            val screenText = latestUberScreenText
            if (screenText.isBlank()) {
                mainHandler.postDelayed(this, 100L)
                return
            }
            if (hasVisibleOfferCard(screenText)) {
                offerMissingChecks = 0
                mainHandler.postDelayed(this, 150L)
                return
            }

            offerMissingChecks += 1
            if (offerMissingChecks < 2) {
                mainHandler.postDelayed(this, 100L)
                return
            }

            val ride = watchedOfferRide
            watchedOfferRide = null
            val uberIsForeground =
                rootInActiveWindow?.packageName?.toString() == UBER_DRIVER_PACKAGE
            OcrCaptureService.dismissDecisionOverlay()
            Log.d(TAG, "OVERLAY_POLL_HIDE_CARD_GONE")
            AcceptanceDiagnostics.append(
                this@MyAccessibilityService,
                "OVERLAY_POLL_HIDE_CARD_GONE",
                "screen=${screenText.take(180)}"
            )

            if (ride != null && uberIsForeground) {
                cancelPendingDecision()
                clearAccessibilityOffer(discardPendingRide = true)
                AcceptanceDiagnostics.append(
                    this@MyAccessibilityService,
                    "CARD_GONE_IGNORED",
                    "source=accessibility_poll fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
                )
            } else if (!uberIsForeground) {
                // Screenshots opened in Gallery/Photos are useful OCR tests,
                // but can never represent an accepted Uber request.
                clearAccessibilityOffer(discardPendingRide = true)
                AcceptanceDiagnostics.append(
                    this@MyAccessibilityService,
                    "NON_UBER_TEST_CARD_DISCARDED",
                    "foreground=${rootInActiveWindow?.packageName}"
                )
            }
        }
    }
    private val offerVisibilityCheck = Runnable {
        if (!OcrCaptureService.isDecisionOverlayVisible()) return@Runnable
        val screenText = latestUberScreenText
        if (screenText.isBlank()) return@Runnable
        if (!hasVisibleOfferCard(screenText)) {
            OcrCaptureService.dismissDecisionOverlay()
            Log.d(TAG, "OVERLAY_HIDE_OFFER_CARD_GONE")
            AcceptanceDiagnostics.append(
                this,
                "OVERLAY_HIDE_OFFER_CARD_GONE",
                "screen=${screenText.take(180)}"
            )
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        RidePipelineProfiler.onAccessibilityEventReceived()
        // Adding our TYPE_APPLICATION_OVERLAY window emits accessibility events
        // from TripValue itself. Those events are not evidence that the Uber
        // request card disappeared; dismissing here made a freshly shown banner
        // remove itself almost immediately. Only Uber events may drive the
        // accept/reject state machine. Card disappearance is confirmed by OCR.
        if (event.packageName?.toString() != UBER_DRIVER_PACKAGE) return
        markUberA11yActivity()
        // Heal the in-process shortcut after package updates/service reconnects.
        activeInstance = this

        if (event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) {
            // OCR owns card-gone confirmation while the overlay is up and
            // accessibility already parsed a complete offer for this card.
            if (a11yCompleteOffer && OcrCaptureService.isDecisionOverlayVisible()) {
                return
            }
            // Uber can emit hundreds of content-change events for one live map
            // frame. Parse off the main looper and skip duplicate/rapid bursts.
            // A new ringing card must not wait for the live-map burst to end —
            // that was adding ~4 s before the first parse on compact phones.
            if (!shouldBypassStabilityGate()) {
                val offerLikely = isOfferCardLikelyVisible(latestUberScreenText)
                if (!uiStabilityGate.allowProcessing(offerCardLikely = offerLikely)) {
                    RidePipelineProfiler.incrementStabilityGateEventNoise()
                    val remaining =
                        uiStabilityGate.blockedUntilMs() - android.os.SystemClock.elapsedRealtime()
                    if (remaining > 0L) {
                        if (stabilityDeferredRetries >= MAX_STABILITY_DEFERRED_RETRIES) {
                            Log.d(TAG, "STABILITY_DEFER_CAP retries=$stabilityDeferredRetries forcing parse")
                            stabilityDeferredRetries = 0
                            scheduleNonClickRefresh(0L)
                        } else {
                            stabilityDeferredRetries++
                            val deferCap = if (offerLikely) 50L else 200L
                            if (offerLikely) {
                                Log.d(
                                    TAG,
                                    "STABILITY_DEFERRED_SHORT remaining=${remaining.coerceAtMost(deferCap)} " +
                                        "retries=$stabilityDeferredRetries"
                                )
                            }
                            scheduleNonClickRefresh(remaining.coerceAtMost(deferCap))
                        }
                    }
                    return
                }
            }
            scheduleNonClickRefresh()
            return
        }

        val className = event.className?.toString().orEmpty()
        val hadPendingRide = PendingRideStore.hasFresh() || pendingDecision != null
        val overlayWasVisible = OcrCaptureService.isDecisionOverlayVisible()
        // Preserve the exact values shown before the immediate hide path can
        // remove the overlay and before Accessibility reparses the new screen.
        val presentedRideAtClick = if (overlayWasVisible) {
            PresentedRideStore.snapshotFresh() ?: PendingRideStore.snapshotFresh()
        } else null
        val metrics = resources.displayMetrics
        val clickSnapshot = AccessibilityNodeReader.collectClickSnapshot(
            event = event,
            className = className,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels
        )
        val quickEventText = clickSnapshot.eventText
        val quickBounds = clickSnapshot.bounds
        val quickBlankAccept = isLikelyEmptyAcceptButton(
            text = quickEventText,
            className = className,
            bounds = quickBounds,
            hasPendingRide = hadPendingRide,
            offerContextConfirmed = overlayWasVisible || pendingDecision != null
        )
        val quickBlankReject = isLikelyEmptyRejectButton(
            text = quickEventText,
            className = className,
            bounds = quickBounds,
            hasPendingRide = hadPendingRide
        )
        // Uber reports opening a reservation from its list as a FrameLayout
        // click whose text contains the entire booking. That is navigation to
        // the card, not Accept/X, and must not suppress the overlay before OCR
        // gets a chance to display it. Real empty FrameLayout controls still
        // take the immediate path; labelled Accept/Match is handled below.
        val isWholeReservationCardClick =
            className.contains("FrameLayout", ignoreCase = true) &&
                quickEventText.length >= 40

        if (isWholeReservationCardClick) {
            val reservationPreview = parseReservationListCard(quickEventText)
            if (reservationPreview != null) {
                OcrCaptureService.showReservationFromAccessibility(
                    fare = reservationPreview.first,
                    trip = reservationPreview.second
                )
            } else {
                OcrCaptureService.onReservationCardOpened()
            }
        }

        // Close TripValue before collecting text or walking Uber's node tree.
        // On some Uber screens those operations take 1-2 seconds.
        if (
            isPotentialOfferControl(className) &&
            !isWholeReservationCardClick &&
            (isAcceptAction(quickEventText) ||
                isRejectAction(quickEventText) ||
                isReservationAcceptAction(quickEventText) ||
                isReservationBackAction(quickEventText) ||
                isNavigationAction(quickEventText) ||
                quickBlankAccept ||
                quickBlankReject) &&
            (hadPendingRide ||
                OcrCaptureService.isDecisionOverlayVisible() ||
                OcrCaptureService.wasDecisionOverlayRecentlyShown())
        ) {
            Log.d(TAG, "OVERLAY_FAST_HIDE_ENTRY class=$className")
            OcrCaptureService.dismissDecisionOverlay()
            Log.d(
                TAG,
                "OVERLAY_FAST_HIDE class=$className pending=$hadPendingRide " +
                    "visible=${OcrCaptureService.isDecisionOverlayVisible()}"
            )
        }

        // Tree walk + parsing off main thread; overlay fast-hide above stays immediate.
        a11yHandler.post {
            RidePipelineProfiler.measure(RidePipelineProfiler.Stage.ACCESSIBILITY_EVENT) {
                val activeScreenText = readActiveWindowText()
                mainHandler.post {
                    processUberClickDecision(
                        clickSnapshot = clickSnapshot,
                        activeScreenText = activeScreenText,
                        presentedRideAtClick = presentedRideAtClick,
                        overlayWasVisible = overlayWasVisible
                    )
                }
            }
        }
    }

    private fun processUberClickDecision(
        clickSnapshot: AccessibilityNodeReader.ClickSnapshot,
        activeScreenText: String,
        presentedRideAtClick: PendingRide?,
        overlayWasVisible: Boolean
    ) {
        val className = clickSnapshot.className
        val clickedText = clickSnapshot.clickedText
        val bounds = clickSnapshot.bounds

        latestUberScreenText = activeScreenText
        scanPaymentFromScreenText(activeScreenText)
        cacheAccessibilityOffer(activeScreenText)
        confirmPendingDecisionFromCurrentScreen("accessibility_event", activeScreenText)
        val accessibilityRide = freshAccessibilityOffer()
        val goneRide = freshRecentlyGoneRide()
        val exactPresentedRide = accessibilityRide?.let(PresentedRideStore::snapshotMatching)
        val pendingRide = presentedRideAtClick ?: exactPresentedRide
            ?: pendingDecision?.ride?.copy()
            ?: PendingRideStore.snapshotFresh() ?: accessibilityRide ?: goneRide
        val hasPendingRide = pendingRide != null
        val activeOfferScreen = isOfferScreen(activeScreenText)
        val acceptedTripScreen = isAcceptedTripScreen(activeScreenText)
        val offerContextConfirmed =
            overlayWasVisible || activeOfferScreen || acceptedTripScreen ||
                goneRide != null || accessibilityRide != null || pendingDecision != null
        val likelyEmptyAcceptButton = isLikelyEmptyAcceptButton(
            text = clickedText,
            className = className,
            bounds = bounds,
            hasPendingRide = hasPendingRide,
            offerContextConfirmed = offerContextConfirmed
        )
        val likelyEmptyRejectButton = isLikelyEmptyRejectButton(
            text = clickedText,
            className = className,
            bounds = bounds,
            hasPendingRide = hasPendingRide
        )
        val navigationAction =
            isNavigationAction(clickedText) &&
                pendingDecision?.let {
                    android.os.SystemClock.elapsedRealtime() - it.createdAtMs <= 8_000L
                } == true
        val clickedOfferCard = isOfferCardAction(clickedText, className)
        val ambiguousEmptyOfferAction =
            hasPendingRide &&
                clickedText.isBlank() &&
                isPotentialOfferControl(className)
        val reservationAcceptAction =
            pendingRide?.isReservation == true && isReservationAcceptAction(clickedText)
        val reservationBackAction =
            pendingRide?.isReservation == true && isReservationBackAction(clickedText)
        val acceptAction =
            isAcceptAction(clickedText) || reservationAcceptAction ||
                likelyEmptyAcceptButton || navigationAction
        val rejectAction =
            isRejectAction(clickedText) || reservationBackAction || likelyEmptyRejectButton
        val offerDecisionAction =
            clickedOfferCard ||
                (hasPendingRide &&
                    activeOfferScreen &&
                    isPotentialOfferControl(className) &&
                    acceptAction)

        // Samsung/Uber can report an empty zero-bounds Button only after the
        // offer card has disappeared. OCR has already preserved the last card
        // for this short hand-off window. Defer the decision to the next Uber
        // screen: accepted trip saves, Home/X discards.
        val delayedEmptyDecision =
            goneRide != null &&
                clickedText.isBlank() &&
                isPotentialOfferControl(className) &&
                !likelyEmptyAcceptButton &&
                !likelyEmptyRejectButton

        Log.d(TAG, "UBER_CLICK text=$clickedText class=$className bounds=$bounds")
        AcceptanceDiagnostics.append(
            this,
            "UBER_CLICK",
            "class=$className text=${clickedText.ifBlank { "<empty>" }} bounds=$bounds"
        )

        // Uber frequently reports its X/Match controls as empty FrameLayout or
        // generic View nodes. Any control click while a fresh offer is visible
        // must hide TripValue immediately; saving/rejecting is decided below.
        if (
            hasPendingRide &&
            isPotentialOfferControl(className) &&
            (activeOfferScreen || ambiguousEmptyOfferAction)
        ) {
            AcceptanceDiagnostics.append(
                this,
                "OVERLAY_HIDE_ON_OFFER_CONTROL",
                "class=$className text=${clickedText.ifBlank { "<empty>" }} " +
                    "ambiguous=$ambiguousEmptyOfferAction"
            )
        }

        // If Uber is already back on Home, this was a close/skip/timeout, not
        // an acceptance. Clear both OCR and Accessibility candidates before an
        // unrelated empty button can reuse them.
        if (
            pendingDecision == null &&
            !acceptAction &&
            isUberHomeScreen(activeScreenText) &&
            !activeOfferScreen
        ) {
            cancelPendingDecision()
            clearAccessibilityOffer(discardPendingRide = true)
            PresentedRideStore.discard()
            RideSessionManager.finishSession("uber_home")
        }

        if (delayedEmptyDecision) {
            OcrCaptureService.dismissDecisionOverlay()
            recentlyGoneRide = null
            recentlyGoneAtMs = 0L
            beginPendingDecision(
                goneRide.copy(),
                "card_gone_empty_control",
                userInitiatedAccept = true
            )
            return
        }

        if (!offerDecisionAction && !acceptAction && !rejectAction) return

        if (acceptAction || offerDecisionAction) {
            lastAcceptLikeClickAtMs = android.os.SystemClock.elapsedRealtime()
        }

        // Both accepting and closing an offer must hide TripValue immediately.
        OcrCaptureService.dismissDecisionOverlay()

        if (rejectAction) {
            cancelPendingDecision()
            clearAccessibilityOffer(discardPendingRide = true)
            PresentedRideStore.discard()
            RideSessionManager.finishSession("reject_action")
            AcceptanceDiagnostics.append(
                this,
                "REJECT_MATCHED",
                "reason=${if (likelyEmptyRejectButton) "empty_small_button" else "text"} " +
                    "text=${clickedText.ifBlank { "<empty>" }} bounds=$bounds"
            )
            return
        }

        if (acceptAction && !clickedOfferCard) {
            // Freeze the values shown at click time. Later OCR/Accessibility
            // updates must not change what gets saved to History.
            val acceptedRide = (presentedRideAtClick ?: pendingRide)?.copy()
                ?: parseRideFromOfferCard(activeScreenText)?.copy()
                ?: parseReservationFromScreen(activeScreenText)?.copy()
                ?: parseRideFromOfferCard(clickedText)?.copy()
                ?: parseReservationFromScreen(clickedText)?.copy()
            if (acceptedRide != null) {
                cancelPendingDecision()
                clearAccessibilityOffer(discardPendingRide = true)
                sendRideOnce(acceptedRide, "explicit_accept_control")
            } else {
                AcceptanceDiagnostics.append(this, "DECISION_NO_RIDE", "explicit accept")
            }
            return
        }

        val offerText = if (clickedOfferCard) clickedText else activeScreenText
        val ride = if (offerDecisionAction) {
            pendingRide ?: parseRideFromOfferCard(offerText)
                ?: parseReservationFromScreen(offerText)
        } else {
            pendingRide
        }

        if (ride == null) {
            AcceptanceDiagnostics.append(
                this,
                "DECISION_NO_RIDE",
                "class=$className text=${clickedText.ifBlank { "<empty>" }}"
            )
            return
        }

        // A CardView click can be either Match or X. Never add it immediately.
        // Uber's next screen is the authoritative confirmation.
        beginPendingDecision(
            ride = ride.copy(),
            reason = if (clickedOfferCard) "offer_card" else "offer_screen_control",
            userInitiatedAccept = true
        )
    }

    private fun processNonClickUberScreenBackground() {
        RidePipelineProfiler.measure(RidePipelineProfiler.Stage.ACCESSIBILITY_EVENT) {
            val cachedText = latestUberScreenText
            val cachedHash = AccessibilityNodeReader.contentHash(cachedText)
            val offerLikelyCached = isOfferCardLikelyVisible(cachedText)
            // Skip the expensive tree walk when flattened text is unchanged and
            // we already have a complete offer OR the screen no longer looks like
            // an offer card (map/home between rides).
            if (cachedHash != 0 && cachedHash == lastParsedContentHash) {
                if (a11yCompleteOffer && accessibilityOfferRide != null) {
                    Log.d(
                        TAG,
                        "A11Y_COALESCED_SKIP reason=complete_offer_unchanged hash=$cachedHash"
                    )
                    RidePipelineProfiler.incrementDebouncerSkips()
                    return
                }
                if (!offerLikelyCached && !OcrCaptureService.isDecisionOverlayVisible()) {
                    Log.d(
                        TAG,
                        "A11Y_COALESCED_SKIP reason=no_card_unchanged hash=$cachedHash"
                    )
                    RidePipelineProfiler.incrementDebouncerSkips()
                    return
                }
            }

            val offerLikely = offerLikelyCached
            if (!shouldBypassStabilityGate(latestUberScreenText) &&
                !uiStabilityGate.allowProcessing(offerCardLikely = offerLikely)
            ) {
                RidePipelineProfiler.incrementStabilityGateSkips()
                return
            }

            val screenText = readActiveWindowText()
            val hash = AccessibilityNodeReader.contentHash(screenText)
            if (!screenDebouncer.shouldProcess(hash)) {
                Log.d(TAG, "A11Y_COALESCED_SKIP reason=duplicate_hash hash=$hash")
                return
            }
            lastParsedContentHash = hash

            val paymentHash = hash
            if (paymentHash != lastPaymentContentHash && screenText.isNotBlank()) {
                mainHandler.post { scanPaymentFromScreenText(screenText) }
            }
            stabilityDeferredRetries = 0
            mainHandler.post { applyNonClickScreenUpdate(screenText) }
        }
    }

    private fun applyNonClickScreenUpdate(screenText: String) {
        latestUberScreenText = screenText
        val cardLikelyVisible = hasVisibleOfferCard(screenText) ||
            isOfferScreen(screenText) ||
            isReservationScreen(screenText)

        // Parse accessibility first so OCR can be skipped when the offer is
        // already complete from the tree walk.
        cacheAccessibilityOffer(screenText)

        if (cardLikelyVisible) {
            if (offerCardFirstSeenAtMs == 0L) {
                offerCardFirstSeenAtMs = android.os.SystemClock.elapsedRealtime()
                Log.d(TAG, "OFFER_CARD_FIRST_SEEN")
                RidePipelineProfiler.markOfferFirstSeen(offerCardFirstSeenAtMs)
                RidePipelineProfiler.beginRideSession("first_seen_${offerCardFirstSeenAtMs}")
                if (a11yCompleteOffer) {
                    OcrCaptureService.showAccessibilityOfferIfComplete("first_seen")
                } else {
                    OcrCaptureService.requestImmediateCaptureOnOfferFirstSeen()
                }
            }
        } else if (!OcrCaptureService.isDecisionOverlayVisible()) {
            offerCardFirstSeenAtMs = 0L
            stabilityDeferredRetries = 0
            a11yCompleteOffer = false
        }
        // Capture the underlying Uber state only while no offer is visible.
        // Uber keeps stale/hidden trip controls in the accessibility tree of
        // some offer cards; reading the state from that mixed tree incorrectly
        // marked ordinary offers as "already on a trip" and later rejected a
        // genuine acceptance instead of sending it to History.
        val visibleOffer = hasVisibleOfferCard(screenText) ||
            isOfferScreen(screenText) ||
            isReservationScreen(screenText)
        if (!visibleOffer) {
            stableScreenWasAcceptedTrip = isAcceptedTripScreen(screenText)
        }
        confirmPendingDecisionFromCurrentScreen("accessibility_event", screenText)
        confirmRecentAccessibilityOffer(screenText)
        if (
            !OcrCaptureService.isDecisionOverlayVisible() &&
            isUberHomeScreen(screenText) &&
            !isOfferScreen(screenText) &&
            !isReservationScreen(screenText) &&
            freshAccessibilityOffer() != null
        ) {
            clearAccessibilityOffer(discardPendingRide = true)
        }
    }

    /**
     * Scan payment keywords from flattened screen text as soon as content
     * changes — independent of fare/distance parsing and fare debounce.
     */
    private fun scanPaymentFromScreenText(screenText: String, force: Boolean = false) {
        if (screenText.isBlank()) return
        val paymentHash = AccessibilityNodeReader.contentHash(screenText)
        if (!force && paymentHash == lastPaymentContentHash) return
        lastPaymentContentHash = paymentHash
        val offerContext = isOfferCardLikelyVisible(screenText) ||
            offerCardFirstSeenAtMs > 0L ||
            RideSessionManager.isActive()
        if (!offerContext) return

        Log.d(TAG, "PAYMENT_SCAN_STARTED hash=${AccessibilityNodeReader.contentHash(screenText)}")
        AcceptanceDiagnostics.append(
            this,
            "PAYMENT_SCAN_STARTED",
            "offerFirstSeen=$offerCardFirstSeenAtMs"
        )

        val resolved = parsePaymentMethodFromScreenText(screenText)
        val detectionMs = paymentDetectionLatencyMs()
        if (resolved != null) {
            rememberCachedPayment(resolved, "Accessibility", screenText, detectionMs)
            val event = if (resolved) "PAYMENT_FOUND_CASH" else "PAYMENT_FOUND_CARD"
            Log.d(
                TAG,
                "$event PAYMENT_SOURCE=Accessibility PAYMENT_DETECTION_TIME=${detectionMs}ms"
            )
            AcceptanceDiagnostics.append(
                this,
                event,
                "source=Accessibility detectionMs=$detectionMs"
            )
            PendingRideStore.applyCachedPaymentIfFresh()
            freshAccessibilityOffer()?.let { offer ->
                updateA11yCompleteOfferFlag(offer, screenText)
                if (a11yCompleteOffer) {
                    OcrCaptureService.showAccessibilityOfferIfComplete("payment_resolved")
                }
            }
        } else {
            Log.d(
                TAG,
                "PAYMENT_NOT_FOUND PAYMENT_DETECTION_TIME=${detectionMs}ms"
            )
            AcceptanceDiagnostics.append(
                this,
                "PAYMENT_NOT_FOUND",
                "source=Accessibility detectionMs=$detectionMs"
            )
        }
    }

    private fun paymentDetectionLatencyMs(): Long {
        val anchor = offerCardFirstSeenAtMs
        return if (anchor > 0L) {
            android.os.SystemClock.elapsedRealtime() - anchor
        } else {
            0L
        }
    }

    private fun rememberCachedPayment(
        isCash: Boolean,
        source: String,
        screenText: String,
        detectionLatencyMs: Long
    ) {
        cachedPayment = isCash
        PaymentCache.update(
            isCash = isCash,
            source = source,
            contentHash = AccessibilityNodeReader.contentHash(screenText),
            detectionLatencyMs = detectionLatencyMs
        )
    }

    override fun onInterrupt() = Unit

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        applyAdaptivePerformanceParams()
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ProfileManager.initialize(this)
        PerformanceManager.initialize(this)
        applyAdaptivePerformanceParams()
        RideSessionManager.registerAccessibilityClearHook {
            resetAccessibilityOfferCachesForSession(
                preserveRecentlyGone = RideSessionManager.currentResetOptions().preserveRecentlyGone
            )
        }
        val filter = IntentFilter(ACTION_DECISION_OVERLAY_SHOWN)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(overlayShownReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(overlayShownReceiver, filter)
        }
    }

    private fun startOfferCardWatch() {
        watchedOfferRide = PendingRideStore.snapshotFresh()
        offerWatchStartedAt = android.os.SystemClock.elapsedRealtime()
        offerMissingChecks = 0
        mainHandler.removeCallbacks(offerCardWatch)
        mainHandler.postDelayed(offerCardWatch, 180L)
    }

    override fun onDestroy() {
        RideSessionManager.registerAccessibilityClearHook(null)
        if (activeInstance === this) activeInstance = null
        pendingDecision = null
        watchedOfferRide = null
        clearAccessibilityOffer(discardPendingRide = true)
        mainHandler.removeCallbacks(offerCardWatch)
        mainHandler.removeCallbacks(offerVisibilityCheck)
        mainHandler.removeCallbacks(nonClickRefreshRunnable)
        a11yHandler.removeCallbacks(inactivityWatchdogRunnable)
        mainHandler.removeCallbacksAndMessages(null)
        a11yHandler.removeCallbacksAndMessages(null)
        a11yThread.quitSafely()
        runCatching { unregisterReceiver(overlayShownReceiver) }
        super.onDestroy()
    }

    private fun beginPendingDecision(
        ride: PendingRide,
        reason: String,
        acceptedTripWasAlreadyActive: Boolean = accessibilityOfferWasOverActiveTrip,
        userInitiatedAccept: Boolean = true
    ) {
        cancelPendingDecisionCallbacks()
        decisionToken += 1
        val decision = PendingDecision(
            token = decisionToken,
            ride = ride.copy(),
            acceptedTripWasAlreadyActive = acceptedTripWasAlreadyActive,
            userInitiatedAccept = userInitiatedAccept,
            createdAtMs = android.os.SystemClock.elapsedRealtime()
        )
        pendingDecision = decision
        recentlyGoneRide = null
        recentlyGoneAtMs = 0L
        PendingRideStore.discardSilently()

        Log.d(
            TAG,
            "DECISION_PENDING reason=$reason fare=${ride.fare} " +
                "pickup=${ride.pickup} trip=${ride.trip}"
        )

        AcceptanceDiagnostics.append(
            this,
            "DECISION_PENDING",
            "reason=$reason fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
        )

        // Uber may briefly expose its Home semantics after Match and only
        // publish the accepted-trip controls many seconds later. Real device
        // diagnostics showed valid confirmations after 11 and 35 seconds.
        // Keep the preserved card long enough for that authoritative screen;
        // explicit X/back still rejects immediately and a new offer replaces
        // this decision.
        listOf(
            350L,
            800L,
            1_400L,
            2_400L,
            3_600L,
            5_000L,
            7_500L,
            12_000L,
            20_000L,
            35_000L,
            45_000L
        )
            .forEachIndexed { index, delay ->
                val callback = Runnable {
                    confirmPendingDecision(
                        token = decision.token,
                        finalCheck = index == 10
                    )
                }
                pendingDecisionCallbacks.add(callback)
                mainHandler.postDelayed(callback, delay)
            }
    }

    private fun offerStillVisible(screenText: String): Boolean =
        hasVisibleOfferCard(screenText) ||
            isOfferScreen(screenText) ||
            isReservationScreen(screenText)

    private fun screenConfirmsAccept(decision: PendingDecision, screenText: String): Boolean {
        if (!decision.userInitiatedAccept) {
            RideHistoryWorkflow.logHistorySaveSkipped(
                "screen_confirmed",
                "pending_decision_not_user_initiated"
            )
            return false
        }
        if (decision.acceptedTripWasAlreadyActive) {
            RideHistoryWorkflow.logHistorySaveSkipped(
                "screen_confirmed",
                "trip_already_active_at_offer"
            )
            return false
        }
        if (offerStillVisible(screenText)) {
            RideHistoryWorkflow.logHistorySaveSkipped(
                "screen_confirmed",
                "offer_still_visible"
            )
            return false
        }
        return isAcceptedTripScreen(screenText)
    }

    private fun confirmPendingDecisionFromCurrentScreen(
        reason: String,
        screenText: String = latestUberScreenText.ifBlank { readActiveWindowText() }
    ) {
        val decision = pendingDecision ?: return
        if (screenConfirmsAccept(decision, screenText)) {
            sendConfirmedRide(decision, reason)
        }
    }

    private fun confirmPendingDecision(token: Long, finalCheck: Boolean) {
        val decision = pendingDecision ?: return
        if (decision.token != token) return

        a11yHandler.post {
            val screenText = readActiveWindowText()
            mainHandler.post {
                confirmPendingDecisionWithScreen(decision, token, finalCheck, screenText)
            }
        }
    }

    private fun confirmPendingDecisionWithScreen(
        decision: PendingDecision,
        token: Long,
        finalCheck: Boolean,
        screenText: String
    ) {
        if (pendingDecision?.token != token) return
        latestUberScreenText = screenText
        if (screenConfirmsAccept(decision, screenText)) {
            sendConfirmedRide(decision, "screen_confirmed")
            return
        }

        if (finalCheck) {
            when {
                screenConfirmsAccept(decision, screenText) ->
                    sendConfirmedRide(decision, "screen_confirmed")
                isUberHomeScreen(screenText) || isOfferScreen(screenText) ->
                    rejectPendingDecision(decision, "home_or_offer_screen")
                else ->
                    rejectPendingDecision(decision, "no_accepted_trip_evidence")
            }
        }
    }

    private fun rejectPendingDecision(decision: PendingDecision, reason: String) {
        if (pendingDecision?.token != decision.token) return
        cancelPendingDecisionCallbacks()
        pendingDecision = null
        clearAccessibilityOffer(discardPendingRide = false)
        PendingRideStore.discard(reason)
        PresentedRideStore.discard()
        RideSessionManager.finishSession(reason)
        OcrCaptureService.dismissDecisionOverlay()
        Log.d(TAG, "REJECT_CONFIRMED reason=$reason")
        AcceptanceDiagnostics.append(
            this,
            "REJECT_CONFIRMED",
            "reason=$reason"
        )
    }

    private fun sendConfirmedRide(decision: PendingDecision, reason: String) {
        if (pendingDecision?.token != decision.token) return
        val screenText = latestUberScreenText
        if (!decision.userInitiatedAccept) {
            RideHistoryWorkflow.logHistorySaveSkipped(
                reason,
                "pending_decision_not_user_initiated"
            )
            rejectPendingDecision(decision, "not_user_initiated")
            return
        }
        if (decision.acceptedTripWasAlreadyActive) {
            RideHistoryWorkflow.logHistorySaveSkipped(
                reason,
                "trip_already_active_at_offer"
            )
            rejectPendingDecision(decision, "trip_already_active_at_offer")
            return
        }
        if (offerStillVisible(screenText)) {
            RideHistoryWorkflow.logHistorySaveSkipped(reason, "offer_still_visible")
            return
        }
        if (!isAcceptedTripScreen(screenText)) {
            RideHistoryWorkflow.logHistorySaveSkipped(reason, "trip_screen_not_confirmed")
            return
        }
        cancelPendingDecisionCallbacks()
        pendingDecision = null
        PendingRideStore.discardSilently()
        PresentedRideStore.discard()

        sendRideOnce(decision.ride, reason)
        Log.d(
            TAG,
            "ACCEPTED_RIDE_SENT fare=${decision.ride.fare} " +
                "pickup=${decision.ride.pickup} trip=${decision.ride.trip}"
        )
    }

    private fun sendRideOnce(ride: PendingRide, reason: String) {
        if (!RideHistoryWorkflow.canSaveToHistory(reason)) {
            RideHistoryWorkflow.logHistorySaveSkipped(reason, "reason_not_allowed")
            return
        }
        // A ride reaching History is a second, authoritative close signal.
        OcrCaptureService.dismissDecisionOverlay()
        clearAccessibilityOffer(discardPendingRide = false)
        if (DurableRideEventStore.containsSameRide(this, ride)) {
            RideHistoryWorkflow.logHistorySaveSkipped(reason, "duplicate_durable_queue")
            AcceptanceDiagnostics.append(
                this,
                "DUPLICATE_IGNORED",
                "reason=$reason source=durable_queue"
            )
            PendingRideStore.discard("duplicate")
            PresentedRideStore.discard()
            return
        }
        val key = "${ride.fare}-${ride.pickup}-${ride.trip}"
        val now = System.currentTimeMillis()
        if (key == lastSentKey && now - lastSentAt < 8_000L) {
            RideHistoryWorkflow.logHistorySaveSkipped(reason, "duplicate_recent_send")
            AcceptanceDiagnostics.append(this, "DUPLICATE_IGNORED", "reason=$reason key=$key")
            return
        }

        lastSentKey = key
        lastSentAt = now
        AcceptedRideStore.freeze(ride)
        RideHistoryWorkflow.logRideAccepted(ride, reason)
        RideSessionManager.updateState(RideSessionState.ACCEPTED, "reason=$reason")
        RideSessionManager.finishSession("accepted_$reason")
        val event = ride.toEvent().toMutableMap()
        event["isExplicitDecision"] = true
        event["decisionReason"] = reason
        event["acceptedAt"] = now
        event["eventId"] = "$now-${ride.fare}-${ride.pickup}-${ride.trip}"
        DurableRideEventStore.enqueue(this, event)
        MainActivity.sendRideData(event)
        PendingRideStore.discardSilently()
        PresentedRideStore.discard()
        RideHistoryWorkflow.logSavedToHistory(ride, reason)
        AcceptanceDiagnostics.append(
            this,
            "RIDE_SENT",
            "reason=$reason fare=${ride.fare} pickup=${ride.pickup} " +
                "trip=${ride.trip} isGood=${ride.isGood}"
        )
    }

    private fun cancelPendingDecision() {
        cancelPendingDecisionCallbacks()
        decisionToken += 1
        pendingDecision = null
    }

    private fun cancelPendingDecisionCallbacks() {
        pendingDecisionCallbacks.forEach(mainHandler::removeCallbacks)
        pendingDecisionCallbacks.clear()
    }

    private fun cacheAccessibilityOffer(rawText: String): PendingRide? {
        RidePipelineProfiler.recordRideDetectionToParseStart()
        val ride = RidePipelineProfiler.measure(RidePipelineProfiler.Stage.RIDE_PARSING) {
            parseAccessibilityOffer(rawText)
        } ?: return null
        val key = "${ride.fare}-${ride.pickup}-${ride.trip}"
        val isNewOffer = isNewAccessibilityOffer(ride)
        val storedRide = rideWithCachedPayment(ride)

        if (isNewOffer) {
            RidePipelineProfiler.updateSessionKey(key)
            // Wipe previous session caches first, then bind this offer to a
            // brand-new session before writing PendingRide.
            RideSessionManager.startNewSession("accessibility_new_offer")
            AcceptedRideStore.clear()
            // A new ringing card is authoritative. Never let an unresolved
            // action or the 20-second hand-off cache from the previous card
            // supply data to this offer's Accept/X decision.
            cancelPendingDecision()
            recentlyGoneRide = null
            recentlyGoneAtMs = 0L
            accessibilityOfferWasOverActiveTrip = stableScreenWasAcceptedTrip
            AcceptanceDiagnostics.append(
                this,
                "OFFER_UNDERLYING_STATE",
                "acceptedTripBeforeOffer=$accessibilityOfferWasOverActiveTrip"
            )
            // If fare/trip identify a different card, the old presentation
            // must not be reused before OCR presents the new one.
            if (PresentedRideStore.snapshotMatching(ride) == null) {
                PresentedRideStore.discard()
                PendingRideStore.discard("new_offer_replaced")
            }
            // A genuinely new card replaces any visible overlay. Refresh the
            // hand-off cache before OCR wakes so compact phones never show
            // stale pending values from the previous request.
            PendingRideStore.update(storedRide)
            accessibilityOfferRide = storedRide
            accessibilityOfferObservedAt = android.os.SystemClock.elapsedRealtime()
            accessibilityOfferKey = key
            RideSessionManager.updateState(
                RideSessionState.DETECTED,
                "fare=${storedRide.fare} pickup=${storedRide.pickup} trip=${storedRide.trip}"
            )
            if (offerCardFirstSeenAtMs > 0L) {
                val detectionLatencyMs =
                    android.os.SystemClock.elapsedRealtime() - offerCardFirstSeenAtMs
                Log.d(TAG, "DETECTION_LATENCY_MS=$detectionLatencyMs fare=${storedRide.fare}")
            }
            OcrCaptureService.onNewAccessibilityOffer()
            AcceptanceDiagnostics.append(
                this,
                "NEW_OFFER_REPLACED_PENDING",
                "fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
            )
            if (!a11yCompleteOffer) {
                OcrCaptureService.requestFastScanBurst()
            }
            AcceptanceDiagnostics.append(
                this,
                "ACCESSIBILITY_OFFER_CACHED",
                "fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
            )
        } else if (
            !PendingRideStore.hasFresh() ||
                PresentedRideStore.snapshotMatching(ride) == null
        ) {
            // Same card refresh: keep the displayed snapshot while the overlay
            // is visible so History persists the exact values shown.
            if (!OcrCaptureService.isDecisionOverlayVisible()) {
                PendingRideStore.update(storedRide)
            }
            accessibilityOfferRide = storedRide
            accessibilityOfferObservedAt = android.os.SystemClock.elapsedRealtime()
        }
        mergeCachedPaymentIntoStores(storedRide)
        scanPaymentFromScreenText(rawText, force = true)
        updateA11yCompleteOfferFlag(storedRide, rawText)
        if (a11yCompleteOffer) {
            Log.d(TAG, "A11Y_PARSE_COMPLETE_SKIP_OCR fare=${storedRide.fare}")
            OcrCaptureService.showAccessibilityOfferIfComplete("a11y_complete")
        }
        return storedRide
    }

    /** Re-apply early payment cache after fare parse updates PendingRideStore. */
    private fun mergeCachedPaymentIntoStores(ride: PendingRide) {
        val merged = rideWithCachedPayment(ride)
        if (merged.isCashPayment != ride.isCashPayment) {
            PendingRideStore.update(merged)
            accessibilityOfferRide = merged
        }
        PendingRideStore.applyCachedPaymentIfFresh()
    }

    private fun rideWithCachedPayment(ride: PendingRide): PendingRide {
        val cached = cachedPayment ?: PaymentCache.isCashOrNull() ?: return ride
        return if (ride.isCashPayment == cached) ride else ride.copy(isCashPayment = cached)
    }

    private fun freshAccessibilityOffer(): PendingRide? {
        val ride = accessibilityOfferRide ?: return null
        val age = android.os.SystemClock.elapsedRealtime() - accessibilityOfferObservedAt
        if (age > ACCESSIBILITY_OFFER_MAX_AGE_MS) {
            clearAccessibilityOffer(discardPendingRide = false)
            return null
        }
        return ride
    }

    private fun confirmRecentAccessibilityOffer(screenText: String) {
        val ride = freshAccessibilityOffer()
        when {
            pendingDecision != null ->
                RideHistoryWorkflow.logHistorySaveSkipped(
                    "accessibility_trip_screen_confirmed",
                    "pending_decision_active"
                )
            accessibilityOfferWasOverActiveTrip ->
                RideHistoryWorkflow.logHistorySaveSkipped(
                    "accessibility_trip_screen_confirmed",
                    "offer_over_active_trip"
                )
            offerStillVisible(screenText) ->
                RideHistoryWorkflow.logHistorySaveSkipped(
                    "accessibility_trip_screen_confirmed",
                    "offer_still_visible ${rideSummary(ride)}"
                )
            !isAcceptedTripScreen(screenText) -> Unit
            ride == null -> Unit
            else -> {
                RideHistoryWorkflow.logHistorySaveSkipped(
                    "accessibility_trip_screen_confirmed",
                    "legacy_path_blocked fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
                )
                clearAccessibilityOffer(discardPendingRide = true)
            }
        }
    }

    private fun rideSummary(ride: PendingRide?): String =
        ride?.let { "fare=${it.fare} pickup=${it.pickup} trip=${it.trip}" }.orEmpty()

    private fun clearAccessibilityOffer(discardPendingRide: Boolean) {
        accessibilityOfferRide = null
        accessibilityOfferObservedAt = 0L
        accessibilityOfferKey = ""
        accessibilityOfferWasOverActiveTrip = false
        offerCardFirstSeenAtMs = 0L
        stabilityDeferredRetries = 0
        a11yCompleteOffer = false
        lastParsedContentHash = 0
        if (discardPendingRide) PendingRideStore.discard("accessibility_cleared")
    }

    /**
     * Session-finish hook: wipe all offer-specific caches that would poison Ride #2.
     */
    private fun resetAccessibilityOfferCachesForSession(
        preserveRecentlyGone: Boolean = false
    ) {
        cancelPendingDecisionCallbacks()
        decisionToken += 1
        pendingDecision = null
        accessibilityOfferRide = null
        accessibilityOfferObservedAt = 0L
        accessibilityOfferKey = ""
        accessibilityOfferWasOverActiveTrip = false
        watchedOfferRide = null
        offerMissingChecks = 0
        offerWatchStartedAt = 0L
        offerCardFirstSeenAtMs = 0L
        stabilityDeferredRetries = 0
        lastPaymentContentHash = 0
        lastParsedContentHash = 0
        cachedPayment = null
        a11yCompleteOffer = false
        lastSentKey = ""
        lastSentAt = 0L
        if (!preserveRecentlyGone) {
            recentlyGoneRide = null
            recentlyGoneAtMs = 0L
        }
        PaymentCache.clear()
        screenDebouncer.reset()
        uiStabilityGate.reset()
        mainHandler.removeCallbacks(nonClickRefreshRunnable)
        mainHandler.removeCallbacks(offerCardWatch)
        mainHandler.removeCallbacks(offerVisibilityCheck)
        nonClickRefreshQueued = false
        Log.d(TAG, "FULL_RESET reason=session_finished preserveRecentlyGone=$preserveRecentlyGone")
        Log.d(TAG, "Accessibility Reset")
    }

    private fun markUberA11yActivity() {
        lastUberA11yEventAtMs = android.os.SystemClock.elapsedRealtime()
        a11yHandler.removeCallbacks(inactivityWatchdogRunnable)
        a11yHandler.postDelayed(inactivityWatchdogRunnable, INACTIVITY_RESET_MS)
    }

    private fun checkInactivityTimeout() {
        val idleMs = android.os.SystemClock.elapsedRealtime() - lastUberA11yEventAtMs
        if (idleMs < INACTIVITY_RESET_MS) {
            a11yHandler.postDelayed(
                inactivityWatchdogRunnable,
                INACTIVITY_RESET_MS - idleMs
            )
            return
        }
        val needsReset =
            RideSessionManager.isActive() ||
                pendingDecision != null ||
                accessibilityOfferRide != null ||
                PendingRideStore.hasFresh() ||
                OcrCaptureService.isDecisionOverlayVisible()
        if (!needsReset) return
        Log.d(TAG, "FULL_RESET reason=inactivity_timeout idleMs=$idleMs")
        OcrCaptureService.dismissDecisionOverlay()
        RideSessionManager.performFullReset(
            reason = "inactivity_timeout",
            options = RideSessionManager.ResetOptions(
                clearAccepted = true,
                clearOfferScreenText = true,
                preserveRecentlyGone = false,
            )
        )
    }

    private fun updateA11yCompleteOfferFlag(ride: PendingRide?, screenText: String) {
        if (ride == null) {
            a11yCompleteOffer = false
            return
        }
        val hasPayment =
            cachedPayment != null ||
                PaymentCache.isCashOrNull() != null ||
                parsePaymentMethodFromScreenText(screenText) != null ||
                AccessibilityNodeReader.hasCompleteOfferSignals(screenText)
        val hasDistances = ride.isReservation ||
            (ride.pickup in 0.1..50.0 && ride.trip in 0.1..500.0)
        a11yCompleteOffer = ride.fare in 10.0..7_000.0 && hasDistances && hasPayment
    }

    private fun rememberRecentlyGoneRide(ride: PendingRide) {
        recentlyGoneRide = ride
        recentlyGoneAtMs = android.os.SystemClock.elapsedRealtime()
        AcceptanceDiagnostics.append(
            this,
            "CARD_GONE_SNAPSHOT",
            "fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
        )
    }

    private fun freshRecentlyGoneRide(): PendingRide? {
        val ride = recentlyGoneRide ?: return null
        val age = android.os.SystemClock.elapsedRealtime() - recentlyGoneAtMs
        if (age > RECENTLY_GONE_MAX_AGE_MS) {
            recentlyGoneRide = null
            recentlyGoneAtMs = 0L
            return null
        }
        return ride
    }

    private fun readActiveWindowText(): String {
        val root = rootInActiveWindow ?: return ""
        return AccessibilityNodeReader.readWindowText(root)
    }

    private fun isAcceptedTripScreen(rawText: String): Boolean {
        val text = normalizeForMatch(rawText)
        if (text.isBlank()) return false
        return text.contains("استخدم نظام التوجيهات") ||
            text.contains("ابدأ نظام التوجيهات") ||
            text.contains("في طريقي اليك") ||
            text.contains("لقد وصلت") ||
            text.contains("ابدا الرحلة") ||
            text.contains("بدء الرحلة") ||
            text.contains("on my way") ||
            text.contains("i've arrived") ||
            text.contains("ive arrived") ||
            text.contains("start trip")
    }

    private fun isUberHomeScreen(rawText: String): Boolean {
        val text = normalizeForMatch(rawText)
        return text.contains("انتقل الي وضع الاتصال") ||
            (text.contains("الصفحة الرئيسية") &&
                (text.contains("صندوق الوارد") ||
                    text.contains("الارباح") ||
                    text.contains("اليوم"))) ||
            text.contains("go online") ||
            (text.contains("home") && text.contains("inbox"))
    }

    private fun isOfferScreen(rawText: String): Boolean {
        val text = normalizeForMatch(rawText)
        val hasDecision =
            text.contains("تطابق") ||
                text.contains("تطبيق") ||
                text.contains("قبول") ||
                MATCH_ACCEPT_APPLY_REGEX.containsMatchIn(text)
        val hasProduct =
            text.contains("كلم") || text.contains("km") || text.contains("uberx")
        return hasDecision && hasProduct
    }

    private fun hasVisibleOfferCard(rawText: String): Boolean {
        val text = normalizeForMatch(rawText)
        if (text.isBlank()) return false
        val hasProduct =
            text.contains("uberx") ||
                text.contains("saver") ||
                text.contains("5aver") ||
                text.contains("comfort") ||
                text.contains("intercity") ||
                text.contains("scooter")
        val hasDecision =
            text.contains("تطابق") ||
                text.contains("قبول") ||
                text.contains("تطبيق") ||
                MATCH_ACCEPT_APPLY_REGEX.containsMatchIn(text)
        val distanceCount = DISTANCE_REGEX.findAll(normalizeDigits(rawText)).count()
        return hasProduct && (hasDecision || distanceCount >= 2)
    }

    private fun isOfferCardAction(text: String, className: String): Boolean {
        if (!className.contains("CardView", ignoreCase = true)) return false
        val normalized = normalizeDigits(text)
        val distances = DISTANCE_REGEX.findAll(normalized).count()
        val matchText = normalizeForMatch(text)
        return distances >= 2 &&
            (matchText.contains("تطابق") ||
                matchText.contains("تطبيق") ||
                matchText.contains("قبول") ||
                MATCH_APPLY_ACCEPT_REGEX.containsMatchIn(text))
    }

    private fun isPotentialOfferControl(className: String): Boolean {
        return className.contains("Button", ignoreCase = true) ||
            className.contains("CardView", ignoreCase = true) ||
            className == "android.view.View" ||
            className.contains("FrameLayout", ignoreCase = true)
    }

    private fun isNewAccessibilityOffer(ride: PendingRide): Boolean {
        val existing = accessibilityOfferRide ?: return true
        return kotlin.math.abs(ride.fare - existing.fare) > 0.08 ||
            kotlin.math.abs(ride.pickup - existing.pickup) > 0.20 ||
            kotlin.math.abs(ride.trip - existing.trip) > 0.20
    }

    private fun parseAccessibilityOffer(rawText: String): PendingRide? {
        parseRideFromOfferCard(rawText)?.let { return it }
        parseReservationFromScreen(rawText)?.let { return it }
        val parsed = AccessibilityParser.parse(rawText) ?: return null
        val preferences = getSharedPreferences("FlutterSharedPreferences", MODE_PRIVATE)
        val minimumRate = preferences.getLong("flutter.evaluation_min_rate_tenths", 80L) / 10.0
        val includePickup =
            preferences.getBoolean("flutter.evaluation_include_pickup", true)
        val evaluatedDistance = if (includePickup) parsed.pickup + parsed.trip else parsed.trip
        val rate = parsed.fare / max(0.1, evaluatedDistance)
        return PendingRide(
            fare = parsed.fare,
            pickup = parsed.pickup,
            trip = parsed.trip,
            rate = rate,
            isGood = rate >= minimumRate,
            isCashPayment = parsePaymentMethodFromScreenText(rawText) ?: false
        )
    }

    private fun parseRideFromOfferCard(rawText: String): PendingRide? {
        val text = normalizeDigits(rawText)
        val fare = FARE_REGEX.find(text)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            ?: return null
        val distances = DISTANCE_REGEX.findAll(text)
            .mapNotNull { it.groupValues.getOrNull(1)?.toDoubleOrNull() }
            .toList()
        if (distances.size < 2) return null

        val pickup = distances[0]
        val trip = distances[1]
        val minutes = MINUTES_REGEX.findAll(normalizeForMatch(text))
            .mapNotNull { it.groupValues.getOrNull(1)?.toIntOrNull() }
            .toList()
        if (fare !in 10.0..7_000.0 || pickup !in 0.1..50.0 || trip !in 0.1..500.0) {
            return null
        }
        if (!isPlausibleReading(fare, pickup, trip)) {
            return null
        }
        val preferences = getSharedPreferences("FlutterSharedPreferences", MODE_PRIVATE)
        val minimumRate = preferences.getLong("flutter.evaluation_min_rate_tenths", 80L) / 10.0
        val includePickup =
            preferences.getBoolean("flutter.evaluation_include_pickup", true)
        val evaluatedDistance = if (includePickup) pickup + trip else trip
        val rate = fare / max(0.1, evaluatedDistance)
        val tripMinutes = minutes.getOrNull(1)
        val enableTimeFilter =
            preferences.getBoolean("flutter.enable_time_filter", false)
        val maxTripMinutes =
            preferences.getLong("flutter.max_trip_minutes", 30L).toInt()
        val timeRejected =
            enableTimeFilter &&
                tripMinutes != null &&
                tripMinutes > maxTripMinutes
        val isCashPayment =
            Companion.parsePaymentMethodFromScreenText(rawText) ?: false
        val ride = PendingRide(
            fare = fare,
            pickup = pickup,
            trip = trip,
            rate = rate,
            isGood = rate >= minimumRate && !timeRejected,
            pickupMinutes = minutes.getOrNull(0),
            tripMinutes = tripMinutes,
            isCashPayment = isCashPayment
        )

        return ride
    }
    private fun isPlausibleReading(fare: Double, pickup: Double, trip: Double): Boolean {
        val total = pickup + trip
        if (total <= 0.0) return false

        val rate = fare / total

        if (rate < 3.0 || rate > 45.0) return false
        if (total > 20.0 && rate > 22.0) return false
        if (total > 40.0 && rate > 12.5) return false

        return true
    }
    private fun parseReservationListCard(rawText: String): Pair<Double, Double>? {
        val normalized = normalizeDigits(rawText)
        val matchText = normalizeForMatch(normalized)
        if (!matchText.contains("uberx") ||
            !(matchText.contains("\u0642\u0628\u0648\u0644") || matchText.contains("accept"))
        ) {
            return null
        }
        val fare = RESERVATION_LIST_FARE_REGEX
            .find(normalized)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return null
        val trip = RESERVATION_LIST_TRIP_REGEX.find(normalized)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return null
        if (fare !in 10.0..7_000.0 || trip !in 0.1..500.0) return null
        return fare to trip
    }

    private fun isReservationScreen(rawText: String): Boolean {
        val text = normalizeForMatch(rawText)
        val anchor = text.contains("\u0637\u0644\u0628 \u0627\u0644\u062d\u062c\u0632") ||
            text.contains("uber reserve") || text.contains("reservation request")
        val product = text.contains("uberx") || text.contains("saver") ||
            text.contains("comfort") || text.contains("intercity")
        return anchor && product
    }

    private fun parseReservationFromScreen(rawText: String): PendingRide? {
        if (!isReservationScreen(rawText)) return null
        val text = normalizeDigits(rawText)
        val distanceRegex = RESERVATION_DISTANCE_REGEX
        val fareRegex = RESERVATION_FARE_REGEX
        val trip = distanceRegex.findAll(text)
            .mapNotNull { it.groupValues.getOrNull(1)?.toDoubleOrNull() }
            .filter { it in 0.1..500.0 }
            .lastOrNull() ?: return null
        val fare = fareRegex.findAll(text)
            .mapNotNull { match ->
                match.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.toDoubleOrNull()
            }
            .filter { it in 10.0..7000.0 && it !in 3.5..5.0 }
            .maxOrNull() ?: return null
        val rate = fare / trip
        if (rate !in 1.0..150.0) return null
        val preferences = getSharedPreferences("FlutterSharedPreferences", MODE_PRIVATE)
        val minimumRate = preferences.getLong("flutter.evaluation_min_rate_tenths", 80L) / 10.0
        return PendingRide(
            fare = fare,
            pickup = 0.0,
            trip = trip,
            rate = rate,
            isGood = rate >= minimumRate,
            isReservation = true,
            isCashPayment = parsePaymentMethodFromScreenText(rawText) ?: false
        )
    }

    private fun normalizeDigits(value: String): String {
        val arabic = "٠١٢٣٤٥٦٧٨٩"
        val persian = "۰۱۲۳۴۵۶۷۸۹"
        val output = StringBuilder(value.length)
        value.forEach { character ->
            if (character == '٬') return@forEach
            val arabicIndex = arabic.indexOf(character)
            val persianIndex = persian.indexOf(character)
            output.append(
                when {
                    arabicIndex >= 0 -> ('0'.code + arabicIndex).toChar()
                    persianIndex >= 0 -> ('0'.code + persianIndex).toChar()
                    character == '٫' || character == ',' || character == '،' -> '.'
                    else -> character
                }
            )
        }
        return output.toString().lowercase()
    }

    private fun normalizeForMatch(value: String): String {
        return normalizeDigits(value)
            .replace(DIACRITICS_REGEX, "")
            .replace('إ', 'ا')
            .replace('أ', 'ا')
            .replace('آ', 'ا')
            .replace('ى', 'ي')
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    private fun isAcceptAction(text: String): Boolean {
        val normalized = normalizeForMatch(text)
        if (normalized.isBlank()) return false
        if (normalized.length > 120) return false

        val exactLabels = setOf(
            "تطابق",
            "تطبيق",
            "قبول",
            "اقبل",
            "تأكيد",
            "accept",
            "apply",
            "confirm",
            "match"
        )
        if (normalized in exactLabels) return true

        val prefixLabels = listOf(
            "قبول ",
            "accept ",
            "تطبيق ",
            "apply ",
            "تطابق ",
            "match ",
            "اقبل ",
            "confirm "
        )
        if (prefixLabels.any { normalized.startsWith(it) }) return true

        val embeddedLabels = listOf(
            "تطابق",
            "تطبيق",
            "قبول",
            "match",
            "accept",
            "apply"
        )
        return embeddedLabels.any { token ->
            Regex("""(?:^|\s)${Regex.escape(token)}(?:\s|$)""").containsMatchIn(normalized)
        }
    }

    private fun isNavigationAction(text: String): Boolean {
        val normalized = normalizeForMatch(text)
        return normalized == "استخدم نظام التوجيهات" ||
            normalized == "ابدأ نظام التوجيهات" ||
            normalized == "use navigation" ||
            normalized == "start navigation"
    }

    private fun isReservationAcceptAction(text: String): Boolean {
        val normalized = normalizeForMatch(text)
        return normalized.startsWith("\u0642\u0628\u0648\u0644 ") ||
            normalized.startsWith("accept ")
    }

    private fun isReservationBackAction(text: String): Boolean {
        val normalized = normalizeForMatch(text)
        return normalized == "\u0631\u062c\u0648\u0639" || normalized == "back"
    }

    private fun isRejectAction(text: String): Boolean {
    val normalized = normalizeForMatch(text)

    return normalized == "رفض" ||
        normalized == "رفض الرحلة" ||
        normalized == "اغلاق" ||
        normalized == "الغاء" ||
        normalized == "الغاء الرحلة" ||
        normalized == "تخطي" ||
        normalized == "x" ||
        normalized == "×" ||
        DECLINE_REGEX.matches(normalized) ||
        REJECT_REGEX.matches(normalized) ||
        CLOSE_REGEX.matches(normalized) ||
        SKIP_REGEX.matches(normalized)

    }

    private fun isLikelyEmptyAcceptButton(
        text: String,
        className: String,
        bounds: Rect,
        hasPendingRide: Boolean,
        offerContextConfirmed: Boolean
    ): Boolean {
        if (!hasPendingRide || !offerContextConfirmed || text.isNotBlank()) return false
        if (className != "android.widget.Button") return false
        if (bounds.isEmpty) return true

        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        return bounds.centerY() in
            (screenHeight * 0.68).toInt()..(screenHeight * 0.98).toInt() &&
            bounds.centerX() in
            (screenWidth * 0.35).toInt()..(screenWidth * 0.65).toInt()
    }

    private fun isLikelyEmptyRejectButton(
        text: String,
        className: String,
        bounds: Rect,
        hasPendingRide: Boolean
    ): Boolean {
        if (!hasPendingRide || text.isNotBlank()) return false
        if (bounds.isEmpty) return false
        if (
            className != "android.widget.ImageButton" &&
            className != "android.widget.Button" &&
            className != "android.view.View" &&
            !className.contains("FrameLayout", ignoreCase = true)
        ) {
            return false
        }

        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        return bounds.width() in 24..(screenWidth * 0.30).toInt() &&
            bounds.height() in 24..(screenHeight * 0.20).toInt() &&
            bounds.centerX() <= (screenWidth * 0.35).toInt() &&
            bounds.centerY() >= (screenHeight * 0.45).toInt()
    }

    companion object {
        @Volatile
        private var activeInstance: MyAccessibilityService? = null
        @Volatile
        private var latestUberScreenText: String = ""

        /** Latest flattened Uber screen text for OCR coordinator (accessibility-first). */
        fun getLatestOfferScreenText(): String = latestUberScreenText

        /** Drop cached Uber screen text so a finished ride cannot be re-parsed. */
        fun clearCachedOfferScreenText() {
            latestUberScreenText = ""
        }

        /** Current accessibility offer key (fare-pickup-trip), empty when none. */
        fun getAccessibilityOfferKey(): String =
            activeInstance?.accessibilityOfferKey.orEmpty()

        /** Fresh accessibility-cached offer for compact overlay validation. */
        fun getFreshAccessibilityOffer(): PendingRide? =
            activeInstance?.freshAccessibilityOffer()

        /** True when accessibility already parsed fare, distances, and payment. */
        fun shouldSkipOcrForCompleteA11yOffer(): Boolean =
            activeInstance?.a11yCompleteOffer == true &&
                activeInstance?.freshAccessibilityOffer() != null

        /** Early-detected payment from accessibility scan, if available. */
        fun getCachedPayment(): Boolean? =
            activeInstance?.cachedPayment ?: PaymentCache.isCashOrNull()

        /** Source label for cached payment: Accessibility / OCR / Tesseract. */
        fun getCachedPaymentSource(): String? = PaymentCache.snapshot()?.source

        /** Milliseconds from first offer-card heuristic to overlay show, if tracked. */
        fun peekOfferDetectionLatencyMs(): Long? {
            val service = activeInstance ?: return null
            val firstSeen = service.offerCardFirstSeenAtMs
            if (firstSeen <= 0L) return null
            return android.os.SystemClock.elapsedRealtime() - firstSeen
        }

        /** Clear accessibility + pending cache when OCR confirms card gone. */
        fun notifyOfferCardGone(reason: String) {
            val service = activeInstance
            if (service != null) {
                service.mainHandler.post {
                    // Prefer the session manager so OCR gates + a11y caches
                    // and PresentedRideStore are wiped together.
                    if (RideSessionManager.isActive()) {
                        RideSessionManager.performFullReset(reason)
                    } else {
                        service.clearAccessibilityOffer(discardPendingRide = true)
                        PresentedRideStore.discard()
                        latestUberScreenText = ""
                        Log.d(TAG, "Accessibility Reset reason=$reason")
                    }
                }
            } else {
                PendingRideStore.discard(reason)
                PresentedRideStore.discard()
                latestUberScreenText = ""
                if (RideSessionManager.isActive()) {
                    RideSessionManager.performFullReset(reason)
                }
            }
        }

        /**
         * Passive read of payment method from cached Uber screen text.
         * Returns true for cash, false for card/electronic, null when unknown.
         */
        fun parsePaymentMethodFromScreenText(rawText: String): Boolean? {
            if (rawText.isBlank()) return null
            val service = activeInstance
            val normalized = service?.normalizeForMatch(rawText) ?: rawText.lowercase()
            val text = rawText.lowercase()
            val cash =
                text.contains("cash payment") ||
                    text.contains("cash pay") ||
                    text.contains("ca5h payment") ||
                    text.contains("ca5h pay") ||
                    normalized.contains("\u0627\u0644\u062f\u0641\u0639 \u0627\u0644\u0646\u0642\u062f\u064a") ||
                    normalized.contains("\u0627\u0644\u062f\u0641\u0639 \u0646\u0642\u062f\u064a") ||
                    normalized.contains("\u062f\u0641\u0639 \u0646\u0642\u062f\u064a") ||
                    normalized.contains("\u0627\u0644\u062f\u0641\u0639 \u0646\u0642\u062f") ||
                    normalized.contains("\u062f\u0641\u0639 \u0646\u0642\u062f") ||
                    normalized.contains("\u0646\u0642\u062f\u064b\u0627") ||
                    normalized.contains("\u0646\u0642\u062f\u0627") ||
                    text.contains("\u0627\u0644\u062f\u0641\u0639 \u0627\u0644\u0646\u0642\u062f\u064a") ||
                    text.contains("\u0627\u0644\u062f\u0641\u0639 \u0646\u0642\u062f\u064a") ||
                    text.contains("\u062f\u0641\u0639 \u0646\u0642\u062f\u064a") ||
                    text.contains("\u0627\u0644\u062f\u0641\u0639 \u0646\u0642\u062f") ||
                    text.contains("\u062f\u0641\u0639 \u0646\u0642\u062f") ||
                    text.contains("\u0646\u0642\u062f\u064b\u0627") ||
                    text.contains("\u0646\u0642\u062f\u0627")
            if (cash) return true
            val electronic =
                text.contains("card payment") ||
                    text.contains("electronic payment") ||
                    text.contains("visa") ||
                    normalized.contains("\u0641\u064a\u0632\u0627") ||
                    normalized.contains("\u0628\u0637\u0627\u0642\u0629") ||
                    normalized.contains("\u0627\u0644\u062f\u0641\u0639 \u0627\u0644\u0625\u0644\u0643\u062a\u0631\u0648\u0646\u064a") ||
                    normalized.contains("\u062f\u0641\u0639 \u0625\u0644\u0643\u062a\u0631\u0648\u0646\u064a") ||
                    text.contains("\u0641\u064a\u0632\u0627") ||
                    text.contains("\u0628\u0637\u0627\u0642\u0629") ||
                    text.contains("\u0627\u0644\u062f\u0641\u0639 \u0627\u0644\u0625\u0644\u0643\u062a\u0631\u0648\u0646\u064a") ||
                    text.contains("\u062f\u0641\u0639 \u0625\u0644\u0643\u062a\u0631\u0648\u0646\u064a")
            return if (electronic) false else null
        }

        fun hasCashPaymentOnUberScreen(): Boolean {
            if (!isUberForeground()) return false
            return parsePaymentMethodFromScreenText(latestUberScreenText) == true
        }

        fun onDecisionOverlayShown() {
            // Kept as an in-process lifecycle signal. OCR, not Accessibility,
            // confirms that a card disappeared.
        }

        /** Compact overlay dismissal: uses cached screen text (passive read-only). */
        fun hasVisibleOfferCardOnScreen(): Boolean {
            val service = activeInstance ?: return false
            val cached = latestUberScreenText
            if (cached.isBlank()) return false
            return service.hasVisibleOfferCard(cached)
        }

        fun isUberForeground(): Boolean =
            activeInstance?.rootInActiveWindow?.packageName?.toString() ==
                UBER_DRIVER_PACKAGE

        fun isOcrCaptureForegroundAllowed(): Boolean {
            val packageName = activeInstance?.rootInActiveWindow?.packageName?.toString()
                ?: return false
            return packageName == UBER_DRIVER_PACKAGE ||
                packageName in OCR_TEST_IMAGE_PACKAGES
        }

        fun onOfferCardGoneConfirmedByOcr(confirmedRide: PendingRide?) {
    val ocrRide = confirmedRide ?: return

    activeInstance?.mainHandler?.post {
        val service = activeInstance ?: return@post

        // Multiple OCR callbacks can finish before WindowManager
        // has removed the overlay. Preserve one authoritative decision.
        if (service.pendingDecision != null) return@post

        /*
         * Accessibility is the primary source when it has a fresh offer.
         * OCR is used only as a fallback when no fresh Accessibility offer exists.
         *
         * This prevents a wrong OCR snapshot after the card disappears
         * from replacing a correct Accessibility offer.
         */
        val accessibilityRide = service.freshAccessibilityOffer()

        val ride = accessibilityRide ?: ocrRide

        if (
            accessibilityRide != null &&
            !sameRide(accessibilityRide, ocrRide)
        ) {
            Log.d(
                TAG,
                "OCR_CARD_GONE_IGNORED " +
                    "ocrFare=${ocrRide.fare} " +
                    "accessibilityFare=${accessibilityRide.fare}"
            )

            AcceptanceDiagnostics.append(
                service,
                "OCR_CARD_GONE_IGNORED",
                "ocrFare=${ocrRide.fare} " +
                    "ocrPickup=${ocrRide.pickup} " +
                    "ocrTrip=${ocrRide.trip} " +
                    "accessibilityFare=${accessibilityRide.fare} " +
                    "accessibilityPickup=${accessibilityRide.pickup} " +
                    "accessibilityTrip=${accessibilityRide.trip}"
            )
        }

        /*
         * If another current ride exists and it does not match the
         * authoritative ride, ignore the stale CARD_GONE callback.
         */
        val currentRide =
            PresentedRideStore.snapshotFresh()
                ?: PendingRideStore.snapshotFresh()

        if (
            currentRide != null &&
            !sameRide(currentRide, ride) &&
            accessibilityRide == null
        ) {
            Log.d(
                TAG,
                "STALE_CARD_GONE_IGNORED " +
                    "oldFare=${ride.fare} " +
                    "currentFare=${currentRide.fare}"
            )
            return@post
        }

        if (!isUberForeground()) {
            service.clearAccessibilityOffer(
                discardPendingRide = true
            )
            return@post
        }

        service.rememberRecentlyGoneRide(ride)

        service.cancelPendingDecision()

        service.clearAccessibilityOffer(discardPendingRide = false)
        PendingRideStore.discard("ocr_card_disappeared")
        PresentedRideStore.discard()
        // End the presentation session after preserving the accept snapshot.
        RideSessionManager.finishSession("ocr_card_disappeared")

        Log.d(
            TAG,
            "CARD_GONE_DISMISSED " +
                "source=${if (accessibilityRide != null) "accessibility" else "ocr"} " +
                "fare=${ride.fare} " +
                "pickup=${ride.pickup} " +
                "trip=${ride.trip}"
        )

        AcceptanceDiagnostics.append(
            service,
            "CARD_GONE_DISMISSED",
            "source=${if (accessibilityRide != null) "accessibility" else "ocr"} " +
                "fare=${ride.fare} " +
                "pickup=${ride.pickup} " +
                "trip=${ride.trip}"
        )
    }
}

        private fun sameRide(first: PendingRide, second: PendingRide): Boolean =
            kotlin.math.abs(first.fare - second.fare) <= 0.05 &&
                kotlin.math.abs(first.pickup - second.pickup) <= 0.25 &&
                kotlin.math.abs(first.trip - second.trip) <= 0.25

        const val ACTION_DECISION_OVERLAY_SHOWN =
            "io.flutter.tripvalue.DECISION_OVERLAY_SHOWN"

        private val FARE_REGEX =
            Regex("""(\d{1,4}(?:\.\d{1,2})?)\s*ج\.?\s*م\.?""")
        private val DISTANCE_REGEX =
            Regex("""\((?:لمسافة\s*)?(\d{1,3}(?:\.\d{1,2})?)\s*(?:كلم|كم|km)\)""")
        private val MINUTES_REGEX =
            Regex("""(\d{1,3})\s*(?:د|min|mins|minute|minutes)\s*\(""")
        private val MATCH_ACCEPT_APPLY_REGEX =
            Regex("""\b(match|accept|apply)\b""")
        private val MATCH_APPLY_ACCEPT_REGEX =
            Regex("""\b(match|apply|accept)\b""")
        private val RESERVATION_LIST_FARE_REGEX = Regex(
            """(\d{1,4}(?:\.\d{1,2})?)\s*(?:\u062c\s*\.?\s*\u0645|egp)""",
            RegexOption.IGNORE_CASE
        )
        private val RESERVATION_LIST_TRIP_REGEX = Regex(
            """(\d{1,3}(?:\.\d{1,2})?)\s*(?:\u0643\u0644\u0645|\u0643\u0645|km)""",
            RegexOption.IGNORE_CASE
        )
        private val RESERVATION_DISTANCE_REGEX = Regex(
            """(\d+(?:\.\d+)?)\s*(?:\u0643\u0644\u0645|\u0643\u0645|km)""",
            RegexOption.IGNORE_CASE
        )
        private val RESERVATION_FARE_REGEX = Regex(
            """(\d+(?:\.\d+)?)\s*(?:\u062c\s*\.?\s*\u0645|egp)|(?:\u062c\s*\.?\s*\u0645|egp)\s*(\d+(?:\.\d+)?)""",
            RegexOption.IGNORE_CASE
        )
        private val DIACRITICS_REGEX = Regex("[\u064B-\u065F\u0670]")
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val DECLINE_REGEX = Regex("""\bdecline\b""")
        private val REJECT_REGEX = Regex("""\breject\b""")
        private val CLOSE_REGEX = Regex("""\bclose\b""")
        private val SKIP_REGEX = Regex("""\bskip\b""")
        private const val TAG = "TripValueAccept"
        private const val UBER_DRIVER_PACKAGE = "com.ubercab.driver"
        private const val ACCESSIBILITY_OFFER_MAX_AGE_MS = 20_000L
        private const val RECENTLY_GONE_MAX_AGE_MS = 2_500L
        private const val MAX_STABILITY_DEFERRED_RETRIES = 6
        private const val INACTIVITY_RESET_MS = 5_000L
        private val OCR_TEST_IMAGE_PACKAGES = setOf(
            "com.sec.android.gallery3d",
            "com.google.android.apps.photos"
        )
    }
}
