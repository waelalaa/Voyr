package com.example.tripvalue

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import kotlin.math.max

class MyAccessibilityService : AccessibilityService() {
    private data class PendingDecision(
        val token: Long,
        val ride: PendingRide
    )

    private val mainHandler = Handler(Looper.getMainLooper())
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
    private var recentlyGoneRide: PendingRide? = null
    private var recentlyGoneAtMs = 0L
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

            val screenText = readActiveWindowText()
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
        val screenText = readActiveWindowText()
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
        // Adding our TYPE_APPLICATION_OVERLAY window emits accessibility events
        // from TripValue itself. Those events are not evidence that the Uber
        // request card disappeared; dismissing here made a freshly shown banner
        // remove itself almost immediately. Only Uber events may drive the
        // accept/reject state machine. Card disappearance is confirmed by OCR.
        if (event.packageName?.toString() != UBER_DRIVER_PACKAGE) return
        // Heal the in-process shortcut after package updates/service reconnects.
        activeInstance = this

        if (event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) {
            // Non-click events are useful for confirming the screen Uber moved
            // to, but may require walking the full accessibility tree.
            val screenText = readActiveWindowText()
            latestUberScreenText = screenText
            cacheAccessibilityOffer(screenText)
            confirmPendingDecisionFromCurrentScreen("accessibility_event")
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
            return
        }

        val className = event.className?.toString().orEmpty()
        val hadPendingRide = PendingRideStore.hasFresh()
        val overlayWasVisible = OcrCaptureService.isDecisionOverlayVisible()
        val quickEventText = event.text
            ?.joinToString(" ") { it?.toString().orEmpty() }
            .orEmpty()
            .trim()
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
            (quickEventText.isBlank() ||
                isAcceptAction(quickEventText) ||
                isRejectAction(quickEventText) ||
                isReservationAcceptAction(quickEventText) ||
                isReservationBackAction(quickEventText)) &&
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

        // Uber often reports the whole offer card instead of the exact child that
        // was touched. Confirm a pending decision from the screen Uber moved to.
        confirmPendingDecisionFromCurrentScreen("accessibility_event")

        val clickedText = collectClickedText(event)
        val activeScreenText = readActiveWindowText()
        latestUberScreenText = activeScreenText
        cacheAccessibilityOffer(activeScreenText)
        val accessibilityRide = freshAccessibilityOffer()
        val goneRide = freshRecentlyGoneRide()
        val pendingRide = PendingRideStore.snapshotFresh() ?: accessibilityRide ?: goneRide
        val hasPendingRide = pendingRide != null
        val activeOfferScreen = isOfferScreen(activeScreenText)
        val acceptedTripScreen = isAcceptedTripScreen(activeScreenText)
        val bounds = resolveEventBounds(event.source)
        val likelyEmptyAcceptButton = isLikelyEmptyAcceptButton(
            text = clickedText,
            className = className,
            bounds = bounds,
            hasPendingRide = hasPendingRide,
            offerContextConfirmed =
                overlayWasVisible || activeOfferScreen || acceptedTripScreen || goneRide != null
        )
        val likelyEmptyRejectButton = isLikelyEmptyRejectButton(
            text = clickedText,
            className = className,
            bounds = bounds,
            hasPendingRide = hasPendingRide
        )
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
            isAcceptAction(clickedText) || reservationAcceptAction || likelyEmptyAcceptButton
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
        }

        if (delayedEmptyDecision) {
            OcrCaptureService.dismissDecisionOverlay()
            recentlyGoneRide = null
            recentlyGoneAtMs = 0L
            beginPendingDecision(goneRide, "card_gone_empty_control")
            return
        }

        if (!offerDecisionAction && !acceptAction && !rejectAction) return

        // Both accepting and closing an offer must hide TripValue immediately.
        OcrCaptureService.dismissDecisionOverlay()

        if (rejectAction) {
            cancelPendingDecision()
            clearAccessibilityOffer(discardPendingRide = true)
            AcceptanceDiagnostics.append(
                this,
                "REJECT_MATCHED",
                "reason=${if (likelyEmptyRejectButton) "empty_small_button" else "text"} " +
                    "text=${clickedText.ifBlank { "<empty>" }} bounds=$bounds"
            )
            return
        }

        if (acceptAction && !clickedOfferCard) {
            val acceptedRide = if (activeOfferScreen) {
                parseRideFromOfferCard(activeScreenText) ?: parseReservationFromScreen(activeScreenText) ?: pendingRide
            } else {
                parseRideFromOfferCard(clickedText) ?: parseReservationFromScreen(clickedText) ?: pendingRide
            }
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
            parseRideFromOfferCard(offerText) ?: parseReservationFromScreen(offerText) ?: pendingRide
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
            ride = ride,
            reason = if (clickedOfferCard) "offer_card" else "offer_screen_control"
        )
    }

    override fun onInterrupt() = Unit

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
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
        if (activeInstance === this) activeInstance = null
        pendingDecision = null
        watchedOfferRide = null
        clearAccessibilityOffer(discardPendingRide = true)
        mainHandler.removeCallbacks(offerCardWatch)
        mainHandler.removeCallbacks(offerVisibilityCheck)
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(overlayShownReceiver) }
        super.onDestroy()
    }

    private fun beginPendingDecision(ride: PendingRide, reason: String) {
        cancelPendingDecisionCallbacks()
        decisionToken += 1
        val decision = PendingDecision(decisionToken, ride)
        pendingDecision = decision
        recentlyGoneRide = null
        recentlyGoneAtMs = 0L
        PendingRideStore.discard()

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

    private fun confirmPendingDecisionFromCurrentScreen(reason: String) {
        val decision = pendingDecision ?: return
        val screenText = readActiveWindowText()
        if (isAcceptedTripScreen(screenText)) {
            sendConfirmedRide(decision, reason)
        }
    }

    private fun confirmPendingDecision(token: Long, finalCheck: Boolean) {
        val decision = pendingDecision ?: return
        if (decision.token != token) return

        val screenText = readActiveWindowText()
        if (isAcceptedTripScreen(screenText)) {
            sendConfirmedRide(decision, "screen_confirmed")
            return
        }

        if (finalCheck) {
            when {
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
        clearAccessibilityOffer(discardPendingRide = true)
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
        cancelPendingDecisionCallbacks()
        pendingDecision = null
        PendingRideStore.discard()

        sendRideOnce(decision.ride, reason)
        Log.d(
            TAG,
            "ACCEPTED_RIDE_SENT fare=${decision.ride.fare} " +
                "pickup=${decision.ride.pickup} trip=${decision.ride.trip}"
        )
    }

    private fun sendRideOnce(ride: PendingRide, reason: String) {
        // A ride reaching History is a second, authoritative close signal.
        OcrCaptureService.dismissDecisionOverlay()
        clearAccessibilityOffer(discardPendingRide = true)
        val key = "${ride.fare}-${ride.pickup}-${ride.trip}"
        val now = System.currentTimeMillis()
        if (key == lastSentKey && now - lastSentAt < 8_000L) {
            AcceptanceDiagnostics.append(this, "DUPLICATE_IGNORED", "reason=$reason key=$key")
            return
        }

        lastSentKey = key
        lastSentAt = now
        val event = ride.toEvent().toMutableMap()
        // This method is reached only by an explicit accept control or after
        // isAcceptedTripScreen positively confirms Uber moved into a trip.
        event["isExplicitDecision"] = true
        event["decisionReason"] = reason
        event["acceptedAt"] = now
        event["eventId"] = "$now-${ride.fare}-${ride.pickup}-${ride.trip}"
        // Write first, deliver second. If Flutter is paused or recreated, the
        // accepted ride remains available until History acknowledges it.
        DurableRideEventStore.enqueue(this, event)
        MainActivity.sendRideData(event)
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
        val ride = parseRideFromOfferCard(rawText) ?: parseReservationFromScreen(rawText) ?: return null
        val key = "${ride.fare}-${ride.pickup}-${ride.trip}"
        val isNewOffer = key != accessibilityOfferKey

        if (isNewOffer) {
            // A new ringing card is authoritative. Never let an unresolved
            // action or the 20-second hand-off cache from the previous card
            // supply data to this offer's Accept/X decision.
            cancelPendingDecision()
            recentlyGoneRide = null
            recentlyGoneAtMs = 0L
            PendingRideStore.update(ride)
            AcceptanceDiagnostics.append(
                this,
                "NEW_OFFER_REPLACED_PENDING",
                "fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
            )
        } else if (!PendingRideStore.hasFresh()) {
            PendingRideStore.update(ride)
        }

        accessibilityOfferRide = ride
        accessibilityOfferObservedAt = android.os.SystemClock.elapsedRealtime()
        if (isNewOffer) {
            accessibilityOfferKey = key
            // Wake the slower idle OCR loop once for a genuinely new card.
            // Repeated accessibility events for the same card must not start
            // overlapping capture work or compete with Uber's live map.
            OcrCaptureService.requestFastScanBurst()
            AcceptanceDiagnostics.append(
                this,
                "ACCESSIBILITY_OFFER_CACHED",
                "fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
            )
        }
        return ride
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
        if (pendingDecision != null || !isAcceptedTripScreen(screenText)) return
        val ride = freshAccessibilityOffer() ?: return
        clearAccessibilityOffer(discardPendingRide = true)
        sendRideOnce(ride, "accessibility_trip_screen_confirmed")
    }

    private fun clearAccessibilityOffer(discardPendingRide: Boolean) {
        accessibilityOfferRide = null
        accessibilityOfferObservedAt = 0L
        accessibilityOfferKey = ""
        if (discardPendingRide) PendingRideStore.discard()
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

    private fun collectClickedText(event: AccessibilityEvent): String {
        val values = mutableListOf<String>()
        event.text.mapNotNullTo(values) { it?.toString()?.trim() }
        event.contentDescription?.toString()?.trim()?.let(values::add)

        var node: AccessibilityNodeInfo? = event.source
        var depth = 0
        while (node != null && depth < 3) {
            val current = node
            current.text?.toString()?.trim()?.let(values::add)
            current.contentDescription?.toString()?.trim()?.let(values::add)
            node = if (current.isClickable) null else current.parent
            depth++
        }

        return values
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")
            .replace("\u200f", "")
            .replace("\u200e", "")
            .lowercase()
    }

    private fun resolveEventBounds(source: AccessibilityNodeInfo?): Rect {
        var node = source
        var depth = 0
        var widest = Rect()
        while (node != null && depth < 6) {
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (!bounds.isEmpty) {
                if (bounds.width() * bounds.height() > widest.width() * widest.height()) {
                    widest = Rect(bounds)
                }
                // Prefer a real control-sized ancestor over the full card/root.
                val screenWidth = resources.displayMetrics.widthPixels
                val screenHeight = resources.displayMetrics.heightPixels
                if (bounds.width() <= screenWidth * 0.85 && bounds.height() <= screenHeight * 0.25) {
                    return bounds
                }
            }
            node = node.parent
            depth++
        }
        return widest
    }

    private fun readActiveWindowText(): String {
        val root = rootInActiveWindow ?: return ""
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val values = mutableListOf<String>()
        queue.add(root)
        var visited = 0

        while (queue.isNotEmpty() && visited < 350) {
            val node = queue.removeFirst()
            visited++
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(values::add)
            node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?.let(values::add)
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let(queue::addLast)
            }
        }

        return values.distinct().joinToString(" ")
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
        return (text.contains("تطابق") || Regex("""\bmatch\b""").containsMatchIn(text)) &&
            (text.contains("كلم") || text.contains("km") || text.contains("uberx"))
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
                Regex("""\b(match|accept|apply)\b""").containsMatchIn(text)
        val distanceCount = DISTANCE_REGEX.findAll(normalizeDigits(rawText)).count()
        return hasProduct && (hasDecision || distanceCount >= 2)
    }

    private fun isOfferCardAction(text: String, className: String): Boolean {
        if (!className.contains("CardView", ignoreCase = true)) return false
        val normalized = normalizeDigits(text)
        val distances = DISTANCE_REGEX.findAll(normalized).count()
        return distances >= 2 &&
            (normalizeForMatch(text).contains("تطابق") ||
                Regex("""\bmatch\b""").containsMatchIn(text))
    }

    private fun isPotentialOfferControl(className: String): Boolean {
        return className.contains("Button", ignoreCase = true) ||
            className.contains("CardView", ignoreCase = true) ||
            className == "android.view.View" ||
            className.contains("FrameLayout", ignoreCase = true)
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
        val ride = PendingRide(
            fare = fare,
            pickup = pickup,
            trip = trip,
            rate = rate,
            isGood = rate >= minimumRate && !timeRejected,
            pickupMinutes = minutes.getOrNull(0),
            tripMinutes = tripMinutes
        )

        return ride
    }

    private fun parseReservationListCard(rawText: String): Pair<Double, Double>? {
        val normalized = normalizeDigits(rawText)
        val matchText = normalizeForMatch(normalized)
        if (!matchText.contains("uberx") ||
            !(matchText.contains("\u0642\u0628\u0648\u0644") || matchText.contains("accept"))
        ) {
            return null
        }
        val fare = Regex(
            """(\d{1,4}(?:\.\d{1,2})?)\s*(?:\u062c\s*\.?\s*\u0645|egp)""",
            RegexOption.IGNORE_CASE
        ).find(normalized)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return null
        val trip = Regex(
            """(\d{1,3}(?:\.\d{1,2})?)\s*(?:\u0643\u0644\u0645|\u0643\u0645|km)""",
            RegexOption.IGNORE_CASE
        ).find(normalized)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return null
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
        val distanceRegex = Regex(
            """(\d+(?:\.\d+)?)\s*(?:\u0643\u0644\u0645|\u0643\u0645|km)""",
            RegexOption.IGNORE_CASE
        )
        val fareRegex = Regex(
            """(\d+(?:\.\d+)?)\s*(?:\u062c\s*\.?\s*\u0645|egp)|(?:\u062c\s*\.?\s*\u0645|egp)\s*(\d+(?:\.\d+)?)""",
            RegexOption.IGNORE_CASE
        )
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
            isReservation = true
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
            .replace(Regex("[\u064B-\u065F\u0670]"), "")
            .replace('إ', 'ا')
            .replace('أ', 'ا')
            .replace('آ', 'ا')
            .replace('ى', 'ي')
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun isAcceptAction(text: String): Boolean {
        val normalized = normalizeForMatch(text)
        return normalized == "تطابق" ||
            normalized == "تطبيق" ||
            normalized == "قبول" ||
            normalized == "اقبل" ||
            normalized == "تأكيد" ||
            normalized == "accept" ||
            normalized == "apply" ||
            normalized == "confirm" ||
            normalized == "match"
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
        return normalized.contains("رفض") ||
            normalized.contains("اغلاق") ||
            normalized.contains("الغاء") ||
            normalized.contains("تخطي") ||
            normalized == "x" ||
            normalized == "×" ||
            Regex("""\bdecline\b""").containsMatchIn(normalized) ||
            Regex("""\breject\b""").containsMatchIn(normalized) ||
            Regex("""\bclose\b""").containsMatchIn(normalized) ||
            Regex("""\bskip\b""").containsMatchIn(normalized)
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
        if (bounds.isEmpty) return false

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

        fun hasCashPaymentOnUberScreen(): Boolean {
            if (!isUberForeground()) return false
            val text = latestUberScreenText.lowercase()
            return text.contains("cash payment") ||
                text.contains("cash pay") ||
                text.contains("\u0627\u0644\u062f\u0641\u0639 \u0627\u0644\u0646\u0642\u062f\u064a") ||
                text.contains("\u0627\u0644\u062f\u0641\u0639 \u0646\u0642\u062f\u064a") ||
                text.contains("\u062f\u0641\u0639 \u0646\u0642\u062f\u064a") ||
                text.contains("\u0627\u0644\u062f\u0641\u0639 \u0646\u0642\u062f") ||
                text.contains("\u0646\u0642\u062f\u064b\u0627") ||
                text.contains("\u0646\u0642\u062f\u0627")
        }

        fun onDecisionOverlayShown() {
            // Kept as an in-process lifecycle signal. OCR, not Accessibility,
            // confirms that a card disappeared.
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

        fun onOfferCardGoneConfirmedByOcr() {
            activeInstance?.mainHandler?.post {
                val service = activeInstance ?: return@post
                val ride = PendingRideStore.snapshotFresh() ?: return@post
                if (!isUberForeground()) {
                    service.clearAccessibilityOffer(discardPendingRide = true)
                    return@post
                }
                // Uber does not consistently emit TYPE_VIEW_CLICKED for either
                // X or Match. Preserve the card and let the destination screen
                // decide: an active-trip screen saves, Home/another offer does
                // not. This is orientation-independent and never intercepts the
                // driver's touch.
                service.rememberRecentlyGoneRide(ride)
                service.cancelPendingDecision()
                service.clearAccessibilityOffer(discardPendingRide = true)
                service.beginPendingDecision(ride, "ocr_card_disappeared")
                Log.d(
                    TAG,
                    "CARD_GONE_DECISION_STARTED fare=${ride.fare} " +
                        "pickup=${ride.pickup} trip=${ride.trip}"
                )
                AcceptanceDiagnostics.append(
                    service,
                    "CARD_GONE_DECISION_STARTED",
                    "source=ocr fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
                )
            }
        }

        const val ACTION_DECISION_OVERLAY_SHOWN =
            "io.flutter.tripvalue.DECISION_OVERLAY_SHOWN"

        private val FARE_REGEX =
            Regex("""(\d{1,4}(?:\.\d{1,2})?)\s*ج\.?\s*م\.?""")
        private val DISTANCE_REGEX =
            Regex("""\((?:لمسافة\s*)?(\d{1,3}(?:\.\d{1,2})?)\s*(?:كلم|كم|km)\)""")
        private val MINUTES_REGEX =
            Regex("""(\d{1,3})\s*(?:د|min|mins|minute|minutes)\s*\(""")
        private const val TAG = "TripValueAccept"
        private const val UBER_DRIVER_PACKAGE = "com.ubercab.driver"
        private const val ACCESSIBILITY_OFFER_MAX_AGE_MS = 20_000L
        private const val RECENTLY_GONE_MAX_AGE_MS = 2_500L
        private val OCR_TEST_IMAGE_PACKAGES = setOf(
            "com.sec.android.gallery3d",
            "com.google.android.apps.photos"
        )
    }
}
