package com.example.tripvalue.detection

import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.text.Text
import kotlin.math.max
import kotlin.math.min

/**
 * Percent-based crop regions relative to the detected Uber card bounds.
 *
 * Pixel conversion: left = card.left + card.width * leftPercent
 */
object CropCalculator {
    private const val TAG = "TripValueCrop"

    data class NormalizedRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        init {
            require(left in 0f..1f && top in 0f..1f)
            require(right in 0f..1f && bottom in 0f..1f)
            require(right > left && bottom > top)
        }
    }

    /** Default fare band between product row and pickup row (card-relative). */
    val FARE_BAND = NormalizedRect(0.02f, 0.20f, 0.98f, 0.42f)

    /** Product-anchored fare zone — A71 / misleading-OCR fallback (card-relative). */
    val FARE_PRODUCT_ZONE = NormalizedRect(0.0f, 0.22f, 0.72f, 0.40f)

    /** Expanded fare read with horizontal padding (card-relative). */
    val FARE_EXPANDED = NormalizedRect(0.0f, 0.18f, 0.85f, 0.44f)

    data class CropSpec(
        val rect: Rect,
        val source: String,
        val confidence: Float
    )

    fun toPixelRect(card: Rect, normalized: NormalizedRect): Rect {
        val w = card.width().coerceAtLeast(1)
        val h = card.height().coerceAtLeast(1)
        return Rect(
            card.left + (w * normalized.left).toInt(),
            card.top + (h * normalized.top).toInt(),
            card.left + (w * normalized.right).toInt(),
            card.top + (h * normalized.bottom).toInt()
        )
    }

    fun clampToScreen(rect: Rect, screenWidth: Int, screenHeight: Int): Rect {
        return RetryEngine.clampRect(rect, screenWidth, screenHeight)
    }

    /**
     * Builds fare crop candidates: OCR block (when trustworthy), percent-based
     * card crops, and product-anchor fallback.
     */
    fun buildFareCrops(
        card: CardDetector.DetectedCard,
        ocrResult: Text,
        profile: DeviceProfile,
        misleadingFareOcr: Boolean,
        normalizeText: (String) -> String
    ): List<CropSpec> {
        val screenW = profile.widthPx
        val screenH = profile.heightPx
        val crops = mutableListOf<CropSpec>()

        if (misleadingFareOcr) {
            Log.d(TAG, "FARE_CROP_MISLEADING_OCR product_zone_only")
            card.productBounds?.let { product ->
                crops.add(
                    CropSpec(
                        rect = clampToScreen(
                            productZoneFareCrop(
                                card.bounds,
                                product,
                                profile,
                                normalizeText,
                                card.productLabel.orEmpty()
                            ),
                            screenW,
                            screenH
                        ),
                        source = "product_zone_misleading_ocr",
                        confidence = 0.85f
                    )
                )
            } ?: crops.add(
                CropSpec(
                    rect = clampToScreen(toPixelRect(card.bounds, FARE_PRODUCT_ZONE), screenW, screenH),
                    source = "product_zone_percent_misleading",
                    confidence = 0.75f
                )
            )
            logCrops(crops, card.bounds)
            return crops
        }

        findOcrFareBlock(card, ocrResult, normalizeText)?.let { (box, expanded, tight) ->
            crops.add(CropSpec(expanded, "ocr_block_expanded", 0.9f))
            crops.add(CropSpec(tight, "ocr_block_tight", 0.85f))
        }

        crops.add(
            CropSpec(
                clampToScreen(toPixelRect(card.bounds, FARE_EXPANDED), screenW, screenH),
                "card_percent_expanded",
                0.7f
            )
        )

        card.productBounds?.let { product ->
            crops.add(
                CropSpec(
                    clampToScreen(
                        productZoneFareCrop(
                            card.bounds,
                            product,
                            profile,
                            normalizeText,
                            card.productLabel.orEmpty()
                        ),
                        screenW,
                        screenH
                    ),
                    "product_anchor",
                    0.8f
                )
            )
        }

        val distinct = crops.distinctBy { "${it.rect.left}:${it.rect.top}:${it.rect.right}:${it.rect.bottom}" }
        logCrops(distinct, card.bounds)
        return distinct
    }

    /**
     * Product-anchor fare crop expressed with dp height instead of hard-coded px.
     * Preserves the A71 fix: skip misleading OCR blocks, derive from product row.
     */
    fun productZoneFareCrop(
        card: Rect,
        product: Rect,
        profile: DeviceProfile,
        normalizeText: (String) -> String,
        productLabel: String = normalizeText("")
    ): Rect {
        val productText = productLabel.lowercase()
        val pw = product.width().toFloat().coerceAtLeast(1f)
        val longLayout = productText.contains("scooter") ||
            productText.contains("5c00ter") ||
            productText.contains("sc00ter") ||
            productText.contains("intercity")
        val leftFactor = if (longLayout) 2.0f else 1.15f
        val rightFactor = if (longLayout) 0.65f else 0.45f
        val fareHeightPx = profile.dpToPx(44)
        val topGapPx = profile.dpToPx(2)
        val raw = Rect(
            product.left - (pw * leftFactor).toInt(),
            product.bottom + topGapPx,
            product.right + (pw * rightFactor).toInt(),
            product.bottom + topGapPx + fareHeightPx
        )
        return intersectWithCard(raw, card)
    }

    private fun intersectWithCard(rect: Rect, card: Rect): Rect {
        return Rect(
            max(rect.left, card.left),
            max(rect.top, card.top),
            min(rect.right, card.right),
            min(rect.bottom, card.bottom)
        )
    }

    private fun findOcrFareBlock(
        card: CardDetector.DetectedCard,
        result: Text,
        normalizeText: (String) -> String
    ): Triple<Rect, Rect, Rect>? {
        val zone = card.fareZone ?: return null
        val candidate = result.textBlocks
            .mapNotNull { block -> block.boundingBox?.let { block to it } }
            .filter { (_, box) -> box.top >= zone.top && box.bottom <= zone.bottom }
            .filter { (_, box) -> box.width() >= 60 && box.height() >= 35 }
            .filterNot { (block, _) ->
                MisleadingFareDetector.isMisleadingBlock(block.text, normalizeText) ||
                    isBadFareBlock(normalizeText(block.text))
            }
            .maxByOrNull { (_, box) -> (box.height() * 250) + (box.width() * box.height()) }
            ?: return null

        val box = candidate.second
        val horizontalMargin = max(18, (box.width() * 0.28f).toInt())
        val verticalMargin = max(5, (box.height() * 0.10f).toInt())
        val expanded = Rect(
            box.left - horizontalMargin,
            max(zone.top, box.top - verticalMargin),
            box.right + horizontalMargin,
            min(zone.bottom, box.bottom + verticalMargin)
        )
        return Triple(box, expanded, Rect(box))
    }

    private fun isBadFareBlock(normalized: String): Boolean {
        val lower = normalized.lowercase()
        return lower.contains("uberx") || lower.contains("saver") || lower.contains("5aver") ||
            lower.contains("scooter") || lower.contains("5c00ter") || lower.contains("sc00ter") ||
            lower.contains("intercity") || lower.contains("pickup") || lower.contains("trip") ||
            lower.contains("(") || lower.contains(")") || lower.contains("%")
    }

    private fun logCrops(crops: List<CropSpec>, card: Rect) {
        crops.forEachIndexed { index, crop ->
            Log.d(
                TAG,
                "FARE_CROP[$index] source=${crop.source} confidence=${crop.confidence} " +
                    "rect=${crop.rect} card=$card"
            )
        }
    }
}
