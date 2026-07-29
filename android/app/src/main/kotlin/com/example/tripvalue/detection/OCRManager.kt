package com.example.tripvalue.detection

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.example.tripvalue.ArabicDigitImageReader
import com.example.tripvalue.PriceDetector
import com.example.tripvalue.performance.OCRStrategy
import com.example.tripvalue.performance.RetryStrategy

/**
 * Wraps fare OCR readers and coordinates RetryEngine attempts.
 */
class OCRManager(private val context: Context) {
    data class FareReadResult(
        val fare: Double,
        val rect: Rect,
        val attemptLabel: String,
        val confidence: Float
    )

    fun readFareFromRect(
        bitmap: Bitmap,
        rect: Rect,
        pickup: Double,
        trip: Double,
        reservationMode: Boolean = false
    ): Double? {
        return ArabicDigitImageReader.detect(
            context = context,
            source = bitmap,
            fareRect = rect,
            pickup = pickup,
            trip = trip,
            reservationMode = reservationMode
        )
    }

    /**
     * Reads fare from base crop, then dynamic scale/offset retries when needed.
     */
    fun readFareWithRetries(
        bitmap: Bitmap,
        baseCrop: CropCalculator.CropSpec,
        pickup: Double,
        trip: Double,
        profile: DeviceProfile,
        fareOnlyRetry: Boolean,
        ocrStrategy: OCRStrategy? = null,
        retryStrategy: RetryStrategy? = null
    ): FareReadResult? {
        val screenW = bitmap.width
        val screenH = bitmap.height
        val maxRetries = ocrStrategy?.maxRetries
        val attempts = if (fareOnlyRetry) {
            RetryEngine.fareRetryAttempts(
                base = baseCrop.rect,
                profile = profile,
                screenWidth = screenW,
                screenHeight = screenH,
                includeBase = true,
                retryStrategy = retryStrategy,
                maxAttempts = maxRetries
            )
        } else {
            listOf(
                RetryEngine.RetryAttempt(
                    rect = baseCrop.rect,
                    scale = 1.0f,
                    offsetXDp = 0,
                    offsetYDp = 0,
                    label = baseCrop.source
                )
            )
        }

        for ((index, attempt) in attempts.withIndex()) {
            val fare = readFareFromRect(bitmap, attempt.rect, pickup, trip)
            Log.d(
                TAG,
                "FARE_OCR_ATTEMPT[$index] label=${attempt.label} rect=${attempt.rect} result=$fare"
            )
            if (fare != null && ValidationEngine.isFarePlausible(fare, pickup, trip)) {
                Log.d(TAG, "FARE_OCR_ACCEPTED fare=$fare attempt=${attempt.label}")
                return FareReadResult(
                    fare = fare,
                    rect = attempt.rect,
                    attemptLabel = attempt.label,
                    confidence = baseCrop.confidence
                )
            }
            if (fare != null) {
                Log.d(TAG, "FARE_OCR_REJECTED fare=$fare attempt=${attempt.label}")
            }
        }
        return null
    }

    fun readTextFareFromBlocks(
        result: com.google.mlkit.vision.text.Text,
        pickup: Double,
        trip: Double,
        fareZone: CardDetector.FareSpatialZone?,
        normalizeText: (String) -> String
    ): Double? {
        if (fareZone == null) return null
        data class Candidate(val value: Double, val text: String, val score: Int)
        val candidates = mutableListOf<Candidate>()

        for (block in result.textBlocks) {
            val box = block.boundingBox ?: continue
            if (box.top < fareZone.top || box.bottom > fareZone.bottom) continue
            val text = normalizeText(block.text)
            val lower = text.lowercase()
            if (MisleadingFareDetector.isMisleadingBlock(text, normalizeText)) continue
            if (
                lower.contains("pickup") || lower.contains("trip") ||
                lower.contains("egp/km") || lower.contains("uberx") ||
                lower.contains("saver") || lower.contains("5aver") ||
                lower.contains("(") || lower.contains(")") || lower.contains("%")
            ) continue

            val detected = PriceDetector.detectFromText(text) ?: continue
            if (!ValidationEngine.isFarePlausible(detected, pickup, trip)) continue
            val score = (box.height() * 250) + (box.width() * box.height())
            candidates.add(Candidate(detected, text, score))
            Log.d(TAG, "TEXT_FARE_CANDIDATE value=$detected text=$text score=$score")
        }

        val best = candidates.maxByOrNull { it.score } ?: return null
        Log.d(TAG, "TEXT_FARE_SELECTED value=${best.value} text=${best.text}")
        return best.value
    }

    fun selectCompleteFareCandidate(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val distinct = values.distinct().sorted()
        if (distinct.size == 1) return distinct.first()
        val spread = distinct.last() - distinct.first()
        if (spread > 0.12) {
            Log.d(TAG, "FARE_CANDIDATES_DISAGREE values=$values spread=$spread")
            return null
        }
        return values
            .groupBy { it }
            .maxWithOrNull(compareBy<Map.Entry<Double, List<Double>>> { it.value.size }
                .thenByDescending { it.key })
            ?.key
    }

    companion object {
        private const val TAG = "TripValueOCRMgr"
    }
}
