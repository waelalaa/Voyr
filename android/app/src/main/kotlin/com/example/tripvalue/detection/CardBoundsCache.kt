package com.example.tripvalue.detection

import android.graphics.Rect
import android.util.Log

/**
 * Caches detected card bounds while the offer card stays visible.
 * Invalidated on screen dimension / orientation change.
 */
class CardBoundsCache {
    private var cached: CardDetector.DetectedCard? = null
    private var cachedWidth = 0
    private var cachedHeight = 0
    private var cachedOrientation: String? = null

    fun getCached(): CardDetector.DetectedCard? = cached

    fun update(card: CardDetector.DetectedCard, profile: DeviceProfile) {
        cached = card
        cachedWidth = profile.widthPx
        cachedHeight = profile.heightPx
        cachedOrientation = profile.orientation
        Log.d(TAG, "CARD_CACHE_UPDATE bounds=${card.bounds} source=${card.source}")
    }

    fun shouldInvalidate(profile: DeviceProfile): Boolean {
        if (cached == null) return false
        val changed = profile.widthPx != cachedWidth ||
            profile.heightPx != cachedHeight ||
            profile.orientation != cachedOrientation
        if (changed) {
            Log.d(
                TAG,
                "CARD_CACHE_STALE width=$cachedWidth->${profile.widthPx} " +
                    "height=$cachedHeight->${profile.heightPx} " +
                    "orientation=$cachedOrientation->${profile.orientation}"
            )
        }
        return changed
    }

    fun invalidate(reason: String) {
        if (cached != null) {
            Log.d(TAG, "CARD_CACHE_INVALIDATE reason=$reason bounds=${cached?.bounds}")
        }
        cached = null
        cachedWidth = 0
        cachedHeight = 0
        cachedOrientation = null
    }

    companion object {
        private const val TAG = "TripValueCardCache"
    }
}
