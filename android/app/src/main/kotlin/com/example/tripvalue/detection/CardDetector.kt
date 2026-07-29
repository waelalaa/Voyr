package com.example.tripvalue.detection

import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.text.Text

/**
 * Detects the Uber ride-offer card and key anchor rows from OCR blocks.
 */
object CardDetector {
    private const val TAG = "TripValueCard"

    data class FareSpatialZone(val top: Int, val bottom: Int)

    data class DetectedCard(
        val bounds: Rect,
        val productBounds: Rect?,
        val productLabel: String?,
        val fareZone: FareSpatialZone?,
        val source: String,
        val confidence: Float
    )

    fun detectFromOcr(
        result: Text,
        screenWidth: Int,
        screenHeight: Int,
        profile: DeviceProfile,
        normalizeText: (String) -> String
    ): DetectedCard? {
        val blocks = result.textBlocks.mapNotNull { block ->
            block.boundingBox?.let { block to it }
        }
        if (blocks.isEmpty()) {
            Log.d(TAG, "CARD_DETECT_NO_BLOCKS")
            return null
        }

        val product = blocks
            .filter { (block, _) -> isProductLine(normalizeText(block.text)) }
            .maxByOrNull { (_, box) -> box.width() * box.height() }

        val pickup = blocks
            .filter { (block, box) ->
                box.top >= (product?.second?.bottom ?: 0) - profile.dpToPx(10) &&
                    isPickupLine(normalizeText(block.text))
            }
            .minByOrNull { (_, box) -> box.top }

        if (product == null) {
            Log.d(TAG, "CARD_DETECT_NO_PRODUCT")
            return null
        }

        val productBox = product.second
        val pickupBox = pickup?.second
        val fareZone = buildFareZone(productBox, pickupBox, profile)

        val relevantBoxes = buildList {
            add(productBox)
            pickupBox?.let(::add)
            blocks.filter { (_, box) ->
                box.top >= productBox.top - profile.dpToPx(8) &&
                    (pickupBox == null || box.bottom <= pickupBox.bottom + profile.dpToPx(24))
            }.forEach { add(it.second) }
        }

        val marginH = profile.dpToPx(12)
        val marginV = profile.dpToPx(8)
        val cardLeft = (relevantBoxes.minOf { it.left } - marginH).coerceAtLeast(0)
        val cardTop = (productBox.top - profile.dpToPx(16)).coerceAtLeast(0)
        val cardRight = (relevantBoxes.maxOf { it.right } + marginH).coerceAtMost(screenWidth)
        val cardBottom = (
            pickupBox?.bottom?.plus(profile.dpToPx(28))
                ?: (productBox.bottom + profile.dpToPx(120))
            ).coerceAtMost(screenHeight)

        if (cardRight - cardLeft < profile.dpToPx(120) || cardBottom - cardTop < profile.dpToPx(80)) {
            Log.d(TAG, "CARD_DETECT_TOO_SMALL left=$cardLeft top=$cardTop right=$cardRight bottom=$cardBottom")
            return null
        }

        val bounds = Rect(cardLeft, cardTop, cardRight, cardBottom)
        val card = DetectedCard(
            bounds = bounds,
            productBounds = productBox,
            productLabel = normalizeText(product.first.text),
            fareZone = fareZone,
            source = "ocr_product_pickup",
            confidence = if (pickupBox != null) 0.9f else 0.7f
        )
        Log.d(
            TAG,
            "CARD_DETECTED bounds=$bounds product=$productBox pickup=$pickupBox " +
                "fareZone=$fareZone confidence=${card.confidence}"
        )
        return card
    }

    fun buildFareZone(productBox: Rect, pickupBox: Rect?, profile: DeviceProfile): FareSpatialZone {
        val top = productBox.bottom - profile.dpToPx(3)
        val bottom = pickupBox?.top?.plus(profile.dpToPx(3))
            ?: (productBox.bottom + profile.dpToPx(44))
        return FareSpatialZone(top = top, bottom = bottom)
    }

    fun hasMisleadingFareOcr(
        result: Text,
        fareZone: FareSpatialZone?,
        normalizeText: (String) -> String
    ): Boolean {
        if (fareZone == null) return false
        return result.textBlocks.any { block ->
            val box = block.boundingBox ?: return@any false
            box.top >= fareZone.top &&
                box.bottom <= fareZone.bottom &&
                MisleadingFareDetector.isMisleadingBlock(block.text, normalizeText)
        }
    }

    private fun isProductLine(normalized: String): Boolean {
        val l = normalized.lowercase()
        return l.contains("uberx") || l.contains("5aver") || l.contains("saver") ||
            l.contains("comfort") || l.contains("uberxl") ||
            l.contains("scooter") || l.contains("5c00ter") || l.contains("sc00ter") ||
            l.contains("intercity")
    }

    private fun isPickupLine(normalized: String): Boolean {
        val l = normalized.lowercase()
        return l.contains("(al5") || l.contains("(als") || l.contains("(a15") ||
            l.contains("(a1s") || l.contains("(a5") || l.contains("(as") ||
            l.contains("(ai5") || l.contains("(ais") || l.contains("pickup")
    }
}
