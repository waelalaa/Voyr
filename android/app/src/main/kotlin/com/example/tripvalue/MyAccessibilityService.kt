package com.example.tripvalue

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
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
    private var lastSentKey = ""
    private var lastSentAt = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.packageName?.toString() != UBER_DRIVER_PACKAGE) return

        // Uber often reports the whole offer card instead of the exact child that
        // was touched. Confirm a pending decision from the screen Uber moved to.
        confirmPendingDecisionFromCurrentScreen("accessibility_event")

        if (event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) return

        val clickedText = collectClickedText(event)
        val activeScreenText = readActiveWindowText()
        val bounds = Rect().also { event.source?.getBoundsInScreen(it) }
        val className = event.className?.toString().orEmpty()
        val hasPendingRide = PendingRideStore.hasFresh()
        val likelyEmptyAcceptButton = isLikelyEmptyAcceptButton(
            text = clickedText,
            className = className,
            bounds = bounds,
            hasPendingRide = hasPendingRide
        )
        val likelyEmptyRejectButton = isLikelyEmptyRejectButton(
            text = clickedText,
            className = className,
            bounds = bounds,
            hasPendingRide = hasPendingRide
        )
        val clickedOfferCard = isOfferCardAction(clickedText, className)
        val activeOfferScreen = isOfferScreen(activeScreenText)
        val ambiguousEmptyOfferAction =
            hasPendingRide &&
                clickedText.isBlank() &&
                isPotentialOfferControl(className)
        val acceptAction = isAcceptAction(clickedText) || likelyEmptyAcceptButton
        val rejectAction = isRejectAction(clickedText) || likelyEmptyRejectButton
        val offerDecisionAction =
            (clickedOfferCard && acceptAction) ||
            (hasPendingRide && activeOfferScreen && isPotentialOfferControl(className) && acceptAction) ||
            ambiguousEmptyOfferAction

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
            OcrCaptureService.dismissDecisionOverlay()
            AcceptanceDiagnostics.append(
                this,
                "OVERLAY_HIDE_ON_OFFER_CONTROL",
                "class=$className text=${clickedText.ifBlank { "<empty>" }} " +
                    "ambiguous=$ambiguousEmptyOfferAction"
            )
        }

        if (!offerDecisionAction && !acceptAction && !rejectAction) return

        // Both accepting and closing an offer must hide TripValue immediately.
        OcrCaptureService.dismissDecisionOverlay()

        if (rejectAction) {
            cancelPendingDecision()
            PendingRideStore.discard()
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
                parseRideFromOfferCard(activeScreenText) ?: PendingRideStore.snapshotFresh()
            } else {
                PendingRideStore.snapshotFresh()
            }
            if (acceptedRide != null) {
                cancelPendingDecision()
                PendingRideStore.discard()
                sendRideOnce(acceptedRide, "explicit_accept_control")
            } else {
                AcceptanceDiagnostics.append(this, "DECISION_NO_RIDE", "explicit accept")
            }
            return
        }

        val offerText = if (clickedOfferCard) clickedText else activeScreenText
        val ride = if (offerDecisionAction) {
            parseRideFromOfferCard(offerText) ?: PendingRideStore.snapshotFresh()
        } else {
            PendingRideStore.snapshotFresh()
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

    override fun onDestroy() {
        pendingDecision = null
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun beginPendingDecision(ride: PendingRide, reason: String) {
        decisionToken += 1
        val decision = PendingDecision(decisionToken, ride)
        pendingDecision = decision
        PendingRideStore.discard()

        AcceptanceDiagnostics.append(
            this,
            "DECISION_PENDING",
            "reason=$reason fare=${ride.fare} pickup=${ride.pickup} trip=${ride.trip}"
        )

        listOf(350L, 800L, 1_400L, 2_400L, 3_600L, 5_000L).forEachIndexed { index, delay ->
            mainHandler.postDelayed({
                confirmPendingDecision(
                    token = decision.token,
                    finalCheck = index == 5
                )
            }, delay)
        }
    }

    private fun confirmPendingDecisionFromCurrentScreen(reason: String) {
        val decision = pendingDecision ?: return
        val screenText = readActiveWindowText()
        if (isAcceptedTripScreen(screenText)) {
            sendConfirmedRide(decision, reason)
        } else if (isUberHomeScreen(screenText) && !isOfferScreen(screenText)) {
            rejectPendingDecision(decision, "home_screen_after_action")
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
                screenText.isNotBlank() ->
                    sendConfirmedRide(decision, "offer_closed_non_home_screen")
                else ->
                    rejectPendingDecision(decision, "screen_unavailable")
            }
        }
    }

    private fun rejectPendingDecision(decision: PendingDecision, reason: String) {
        if (pendingDecision?.token != decision.token) return
        pendingDecision = null
        PendingRideStore.discard()
        OcrCaptureService.dismissDecisionOverlay()
        AcceptanceDiagnostics.append(
            this,
            "REJECT_CONFIRMED",
            "reason=$reason"
        )
    }

    private fun sendConfirmedRide(decision: PendingDecision, reason: String) {
        if (pendingDecision?.token != decision.token) return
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
        val key = "${ride.fare}-${ride.pickup}-${ride.trip}"
        val now = System.currentTimeMillis()
        if (key == lastSentKey && now - lastSentAt < 8_000L) {
            AcceptanceDiagnostics.append(this, "DUPLICATE_IGNORED", "reason=$reason key=$key")
            return
        }

        lastSentKey = key
        lastSentAt = now
        val explicitDecision = reason == "explicit_accept_control" || reason == "screen_confirmed"
        val event = ride.toEvent().toMutableMap()
        event["isExplicitDecision"] = explicitDecision
        event["decisionReason"] = reason
        MainActivity.sendRideData(event)
        AcceptanceDiagnostics.append(
            this,
            "RIDE_SENT",
            "reason=$reason fare=${ride.fare} pickup=${ride.pickup} " +
                "trip=${ride.trip} isGood=${ride.isGood}"
        )
    }

    private fun cancelPendingDecision() {
        decisionToken += 1
        pendingDecision = null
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
            text.contains("في طريقي اليك") ||
            text.contains("لقد وصلت") ||
            text.contains("اتصل") ||
            text.contains("ابدا الرحلة") ||
            text.contains("بدء الرحلة") ||
            text.contains("navigate") ||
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

        AcceptanceDiagnostics.append(
            this,
            "CARD_VALUES_PARSED",
            "fare=$fare pickup=$pickup trip=$trip rate=$rate " +
                "pickupMinutes=${ride.pickupMinutes} tripMinutes=${ride.tripMinutes}"
        )
        return ride
    }

    private fun normalizeDigits(value: String): String {
        val arabic = "٠١٢٣٤٥٦٧٨٩"
        val persian = "۰۱۲۳۴۵۶۷۸۹"
        val output = StringBuilder(value.length)
        value.forEach { character ->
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
        hasPendingRide: Boolean
    ): Boolean {
        if (!hasPendingRide || text.isNotBlank()) return false
        if (className != "android.widget.Button") return false
        if (bounds.isEmpty) return false

        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        return bounds.width() >= (screenWidth * 0.50).toInt() &&
            bounds.centerY() >= (screenHeight * 0.50).toInt()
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
        private val FARE_REGEX =
            Regex("""(\d{1,4}(?:\.\d{1,2})?)\s*ج\.?\s*م\.?""")
        private val DISTANCE_REGEX =
            Regex("""\((?:لمسافة\s*)?(\d{1,3}(?:\.\d{1,2})?)\s*(?:كلم|كم|km)\)""")
        private val MINUTES_REGEX =
            Regex("""(\d{1,3})\s*(?:د|min|mins|minute|minutes)\s*\(""")
        private const val TAG = "TripValueAccept"
        private const val UBER_DRIVER_PACKAGE = "com.ubercab.driver"
    }
}
