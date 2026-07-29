package com.example.tripvalue.detection

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.example.tripvalue.PendingRideStore
import com.example.tripvalue.RideCardParser
import com.example.tripvalue.RideSessionManager
import com.example.tripvalue.device.ProfileManager
import com.example.tripvalue.performance.PerformanceManager
import com.google.mlkit.vision.text.Text

/**
 * Orchestrates accessibility-first detection, card-relative crops, validation,
 * and OCR fallback with dynamic fare retries.
 */
class RideDetectionCoordinator(context: Context) {
    private val ocrManager = OCRManager(context.applicationContext)
    private val cardBoundsCache = CardBoundsCache()

    data class DetectionResult(
        val fare: Double,
        val pickup: Double,
        val trip: Double,
        val source: String,
        val requiresSecondFrame: Boolean = true
    )

    enum class Status {
        SUCCESS,
        RETRY_NEXT_FRAME,
        NOT_FOUND
    }

    data class Output(
        val status: Status,
        val result: DetectionResult? = null,
        val distances: List<Double>? = null,
        val card: CardDetector.DetectedCard? = null
    )

    data class Dependencies(
        val normalizeText: (String) -> String,
        val extractDistances: (String) -> List<Double>,
        val detectPriceV2FromBlocks: (Text, Int, Int) -> Double?,
        val accessibilityText: String?
    )

    fun detectArabicOffer(
        context: Context,
        bitmap: Bitmap,
        ocrResult: Text,
        cleanFullText: String,
        parsedTextCard: RideCardParser.RideValues?,
        deps: Dependencies
    ): Output {
        val profile = DeviceProfile.fromBitmap(context, bitmap.width, bitmap.height)
        val compactScreen = profile.isCompactScreen()
        val ocrStrategy = PerformanceManager.getOcrStrategy()
        val retryStrategy = PerformanceManager.getRetryStrategy()
        profile.log()

        if (cardBoundsCache.shouldInvalidate(profile)) {
            cardBoundsCache.invalidate("config_or_screen_change")
        }

        val a11yParsed = AccessibilityParser.parse(deps.accessibilityText)
            ?.takeIf {
                // Ignore leftover Uber screen text from a finished session so
                // Ride #2 cannot inherit Ride #1 fare/distances.
                RideSessionManager.isActive() ||
                    PendingRideStore.hasFresh()
            }

        // Full-size phones (A71): validated accessibility text is fast and reliable.
        // Compact phones (A04s): ML Kit garbles OCR but accessibility fare can
        // disagree with pixels — prefer digit OCR and only use a11y for distances.
        if (a11yParsed != null && !compactScreen) {
            return Output(
                status = Status.SUCCESS,
                result = DetectionResult(
                    fare = a11yParsed.fare,
                    pickup = a11yParsed.pickup,
                    trip = a11yParsed.trip,
                    source = a11yParsed.source,
                    requiresSecondFrame = false
                )
            )
        }

        // 2) Distances from OCR text (already reliable on Arabic cards)
        var distances = deps.extractDistances(cleanFullText)
        if (distances.size < 2 && a11yParsed != null) {
            distances = listOf(a11yParsed.pickup, a11yParsed.trip)
            Log.d(
                TAG,
                "COORDINATOR_A11Y_DISTANCES_FALLBACK pickup=${a11yParsed.pickup} trip=${a11yParsed.trip}"
            )
        }
        if (distances.size < 2 && compactScreen) {
            PendingRideStore.snapshotFresh()?.let { pending ->
                distances = listOf(pending.pickup, pending.trip)
                Log.d(
                    TAG,
                    "COORDINATOR_COMPACT_PENDING_DISTANCES pickup=${pending.pickup} trip=${pending.trip}"
                )
            }
        }
        if (distances.size < 2) {
            Log.d(TAG, "COORDINATOR_DISTANCES_MISSING")
            return Output(status = Status.NOT_FOUND)
        }
        val pickup = distances[0]
        val trip = distances[1]
        val distanceValidation = ValidationEngine.validateDistances(pickup, trip)
        if (!distanceValidation.accepted) {
            Log.d(TAG, "COORDINATOR_DISTANCES_REJECTED reason=${distanceValidation.reason}")
            return Output(status = Status.NOT_FOUND, distances = distances)
        }

        // 3) Detect / cache card bounds — optional persisted hint before OCR card scan
        var card = cardBoundsCache.getCached()
        if (card != null) {
            Log.d(TAG, "COORDINATOR_CARD_CACHE_HIT bounds=${card.bounds}")
        } else {
            card = ProfileManager.getCachedCardHint(bitmap.width, bitmap.height)
        }
        val detectedCard = CardDetector.detectFromOcr(
            result = ocrResult,
            screenWidth = bitmap.width,
            screenHeight = bitmap.height,
            profile = profile,
            normalizeText = deps.normalizeText
        )
        if (detectedCard != null) {
            card = detectedCard
            cardBoundsCache.update(detectedCard, profile)
            ProfileManager.recordSuccessfulCardDetection(
                detectedCard.bounds,
                bitmap.width,
                bitmap.height
            )
        } else if (card == null) {
            if (PerformanceManager.shouldSkipFullScreenWhenCalibrated()) {
                Log.d(TAG, "Skip Full Screen Search — LOW tier with cached calibration")
            } else {
                Log.d(TAG, "Fallback Full Screen Search")
            }
            ProfileManager.recordCardMiss()
        } else if (card.source == "device_calibration_hint") {
            Log.d(TAG, "OCR Using Cached Bounds hint_only bounds=${card.bounds}")
        }

        if (card == null && compactScreen && a11yParsed != null) {
            card = defaultCompactCard(bitmap.width, bitmap.height)
            Log.d(TAG, "COORDINATOR_COMPACT_DEFAULT_CARD bounds=${card.bounds}")
        }

        val fareZone = card?.fareZone
        val misleadingFareOcr = CardDetector.hasMisleadingFareOcr(
            ocrResult,
            fareZone,
            deps.normalizeText
        )
        if (misleadingFareOcr) {
            Log.d(TAG, "COORDINATOR_MISLEADING_FARE_OCR product_zone_only")
        }

        // 4) Build percent-based fare crops
        val fareCrops = if (card != null) {
            CropCalculator.buildFareCrops(
                card = card,
                ocrResult = ocrResult,
                profile = profile,
                misleadingFareOcr = misleadingFareOcr,
                normalizeText = deps.normalizeText
            )
        } else {
            Log.d(TAG, "COORDINATOR_NO_CARD_FALLBACK_LEGACY_CROPS")
            emptyList()
        }

        // 5) OCR fare reads (first crop fast path, then additional crops)
        val imageFareCandidates = mutableListOf<Double>()
        var bestCrop: CropCalculator.CropSpec? = fareCrops.firstOrNull()
        for ((index, crop) in fareCrops.withIndex()) {
            val read = ocrManager.readFareWithRetries(
                bitmap = bitmap,
                baseCrop = crop,
                pickup = pickup,
                trip = trip,
                profile = profile,
                fareOnlyRetry = false,
                ocrStrategy = ocrStrategy,
                retryStrategy = retryStrategy
            )
            read?.fare?.let {
                imageFareCandidates.add(it)
                bestCrop = crop
            }
            if (index == 0 && read != null) break
        }
        ocrManager.selectCompleteFareCandidate(imageFareCandidates)?.let { fare ->
            return Output(
                status = Status.SUCCESS,
                result = DetectionResult(
                    fare = fare,
                    pickup = pickup,
                    trip = trip,
                    source = "digit_image_card_relative",
                    requiresSecondFrame = false
                ),
                distances = distances,
                card = card
            )
        }

        // 6) Spec: distances OK but fare wrong → retry fare OCR only with scale/offset
        val retryBase = bestCrop
        if (retryBase != null && ValidationEngine.distancesOkButFareWrong(null, pickup, trip)) {
            Log.d(TAG, "COORDINATOR_FARE_ONLY_RETRY pickup=$pickup trip=$trip base=${retryBase.source}")
            ocrManager.readFareWithRetries(
                bitmap = bitmap,
                baseCrop = retryBase,
                pickup = pickup,
                trip = trip,
                profile = profile,
                fareOnlyRetry = true,
                ocrStrategy = ocrStrategy,
                retryStrategy = retryStrategy
            )?.fare?.let { fare ->
                return Output(
                    status = Status.SUCCESS,
                    result = DetectionResult(
                        fare = fare,
                        pickup = pickup,
                        trip = trip,
                        source = "digit_image_retry_engine",
                        requiresSecondFrame = false
                    ),
                    distances = distances,
                    card = card
                )
            }
        }

        // 7) Text fare fallback (skip spatial ML Kit misreads)
        val textFare = if (parsedTextCard?.source == "spatial_fare_near_uber_card") {
            Log.d(TAG, "COORDINATOR_SKIP_SPATIAL_TEXT_FARE fare=${parsedTextCard.fare}")
            null
        } else {
            ocrManager.readTextFareFromBlocks(
                ocrResult,
                pickup,
                trip,
                fareZone,
                deps.normalizeText
            )
        }
        if (textFare != null && !compactScreen) {
            return Output(
                status = Status.SUCCESS,
                result = DetectionResult(
                    fare = textFare,
                    pickup = pickup,
                    trip = trip,
                    source = "text_fare_spatial",
                    requiresSecondFrame = true
                ),
                distances = distances,
                card = card
            )
        } else if (textFare != null) {
            Log.d(TAG, "COORDINATOR_SKIP_SPATIAL_TEXT_FARE_COMPACT fare=$textFare")
        }

        // 8) Full fare band fallback (legacy decoder inside fare zone)
        val fullFare = deps.detectPriceV2FromBlocks(ocrResult, bitmap.width, bitmap.height)
        if (fullFare != null && !compactScreen) {
            val validation = ValidationEngine.validateRide(fullFare, pickup, trip)
            if (validation.accepted) {
                return Output(
                    status = Status.SUCCESS,
                    result = DetectionResult(
                        fare = fullFare,
                        pickup = pickup,
                        trip = trip,
                        source = "price_v2_fare_zone",
                        requiresSecondFrame = true
                    ),
                    distances = distances,
                    card = card
                )
            }
            Log.d(TAG, "COORDINATOR_FULL_FARE_REJECTED fare=$fullFare reason=${validation.reason}")
        } else if (fullFare != null) {
            Log.d(TAG, "COORDINATOR_SKIP_FULL_FARE_COMPACT fare=$fullFare")
        }

        if (fareCrops.isNotEmpty()) {
            Log.d(TAG, "COORDINATOR_RETRY_NEXT_FRAME distances=$distances")
            return Output(status = Status.RETRY_NEXT_FRAME, distances = distances, card = card)
        }

        cardBoundsCache.invalidate("card_not_found")
        return Output(status = Status.NOT_FOUND, distances = distances)
    }

    fun invalidateCardCache(reason: String) {
        cardBoundsCache.invalidate(reason)
    }

    /** Lower-half card band when ML Kit cannot read the product row on compact screens. */
    private fun defaultCompactCard(screenWidth: Int, screenHeight: Int): CardDetector.DetectedCard {
        val bounds = Rect(
            (screenWidth * 0.03f).toInt(),
            (screenHeight * 0.36f).toInt(),
            (screenWidth * 0.97f).toInt(),
            (screenHeight * 0.74f).toInt()
        )
        return CardDetector.DetectedCard(
            bounds = bounds,
            productBounds = null,
            productLabel = null,
            fareZone = null,
            source = "compact_screen_default",
            confidence = 0.45f
        )
    }

    companion object {
        private const val TAG = "TripValueCoordinator"
    }
}
