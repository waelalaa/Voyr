package com.example.tripvalue.device

import android.graphics.Rect
import android.util.Log

/**
 * Relative percent bounds for the Uber offer card on a given device configuration.
 */
data class CardCalibration(
    val cardLeftPercent: Float,
    val cardTopPercent: Float,
    val cardWidthPercent: Float,
    val cardHeightPercent: Float,
    val configFingerprint: String,
    val screenCategory: ScreenCategory,
    val capturedAtMs: Long = System.currentTimeMillis()
) {
    fun isValid(): Boolean =
        cardLeftPercent in 0f..1f &&
            cardTopPercent in 0f..1f &&
            cardWidthPercent in MIN_WIDTH_PERCENT..1f &&
            cardHeightPercent in MIN_HEIGHT_PERCENT..1f &&
            cardLeftPercent + cardWidthPercent <= 1.01f &&
            cardTopPercent + cardHeightPercent <= 1.01f

    fun toBounds(screenWidth: Int, screenHeight: Int): Rect? {
        if (!isValid() || screenWidth <= 0 || screenHeight <= 0) return null
        val left = (cardLeftPercent * screenWidth).toInt().coerceIn(0, screenWidth - 1)
        val top = (cardTopPercent * screenHeight).toInt().coerceIn(0, screenHeight - 1)
        val width = (cardWidthPercent * screenWidth).toInt().coerceAtLeast(1)
        val height = (cardHeightPercent * screenHeight).toInt().coerceAtLeast(1)
        val right = (left + width).coerceAtMost(screenWidth)
        val bottom = (top + height).coerceAtMost(screenHeight)
        if (right - left < 40 || bottom - top < 40) return null
        return Rect(left, top, right, bottom)
    }

    companion object {
        private const val TAG = "TripValueCalibration"
        private const val MIN_WIDTH_PERCENT = 0.08f
        private const val MIN_HEIGHT_PERCENT = 0.05f

        fun fromBounds(
            bounds: Rect,
            screenWidth: Int,
            screenHeight: Int,
            profile: DeviceProfile
        ): CardCalibration? {
            if (screenWidth <= 0 || screenHeight <= 0) return null
            if (bounds.width() <= 0 || bounds.height() <= 0) return null
            val calibration = CardCalibration(
                cardLeftPercent = bounds.left.toFloat() / screenWidth,
                cardTopPercent = bounds.top.toFloat() / screenHeight,
                cardWidthPercent = bounds.width().toFloat() / screenWidth,
                cardHeightPercent = bounds.height().toFloat() / screenHeight,
                configFingerprint = profile.configFingerprint(),
                screenCategory = profile.screenCategory
            )
            if (!calibration.isValid()) {
                Log.w(TAG, "Calibration invalid bounds=$bounds screen=${screenWidth}x$screenHeight")
                return null
            }
            Log.d(
                TAG,
                "Calibration Finished left=${calibration.cardLeftPercent} top=${calibration.cardTopPercent} " +
                    "width=${calibration.cardWidthPercent} height=${calibration.cardHeightPercent} " +
                    "category=${profile.screenCategory}"
            )
            return calibration
        }
    }
}
