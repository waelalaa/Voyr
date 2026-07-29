package com.example.tripvalue.detection

import android.graphics.Rect
import android.util.Log
import com.example.tripvalue.performance.RetryStrategy

/**
 * Generates scaled / offset fare crop rectangles for OCR retry.
 * Scales: 100%, 110%, 120%, 130%. Offsets: -10, -5, 0, +5, +10 dp.
 */
object RetryEngine {
    private const val TAG = "TripValueRetry"

    val SCALE_FACTORS = RetryStrategy.legacyDefault().scaleFactors
    val OFFSETS_DP = RetryStrategy.legacyDefault().offsetsDp

    data class RetryAttempt(
        val rect: Rect,
        val scale: Float,
        val offsetXDp: Int,
        val offsetYDp: Int,
        val label: String
    )

    fun fareRetryAttempts(
        base: Rect,
        profile: DeviceProfile,
        screenWidth: Int,
        screenHeight: Int,
        includeBase: Boolean = true,
        retryStrategy: RetryStrategy? = null,
        maxAttempts: Int? = null
    ): List<RetryAttempt> {
        val strategy = retryStrategy ?: RetryStrategy.legacyDefault()
        val scaleFactors = strategy.scaleFactors
        val offsetsDp = strategy.offsetsDp
        val attempts = mutableListOf<RetryAttempt>()
        if (includeBase) {
            attempts.add(
                RetryAttempt(
                    rect = clampRect(base, screenWidth, screenHeight),
                    scale = 1.0f,
                    offsetXDp = 0,
                    offsetYDp = 0,
                    label = "base"
                )
            )
        }
        for (scale in scaleFactors) {
            if (scale == 1.0f && includeBase) continue
            for (offsetX in offsetsDp) {
                for (offsetY in offsetsDp) {
                    val rect = expandRect(base, scale, offsetX, offsetY, profile)
                    attempts.add(
                        RetryAttempt(
                            rect = clampRect(rect, screenWidth, screenHeight),
                            scale = scale,
                            offsetXDp = offsetX,
                            offsetYDp = offsetY,
                            label = "scale=${(scale * 100).toInt()}% offset=(${offsetX}dp,${offsetY}dp)"
                        )
                    )
                }
            }
        }
        val capped = maxAttempts?.let { limit -> attempts.take(limit.coerceAtLeast(1)) } ?: attempts
        Log.d(TAG, "FARE_RETRY_PLAN base=$base attempts=${capped.size} strategy=${strategy.logSummary()}")
        return capped
    }

    fun expandRect(
        base: Rect,
        scale: Float,
        offsetXDp: Int,
        offsetYDp: Int,
        profile: DeviceProfile
    ): Rect {
        val cx = base.exactCenterX()
        val cy = base.exactCenterY()
        val halfW = base.width() * scale / 2f
        val halfH = base.height() * scale / 2f
        val ox = profile.dpToPx(offsetXDp)
        val oy = profile.dpToPx(offsetYDp)
        return Rect(
            (cx - halfW + ox).toInt(),
            (cy - halfH + oy).toInt(),
            (cx + halfW + ox).toInt(),
            (cy + halfH + oy).toInt()
        )
    }

    fun clampRect(rect: Rect, screenWidth: Int, screenHeight: Int): Rect {
        val left = rect.left.coerceIn(0, screenWidth - 1)
        val top = rect.top.coerceIn(0, screenHeight - 1)
        val right = rect.right.coerceIn(left + 1, screenWidth)
        val bottom = rect.bottom.coerceIn(top + 1, screenHeight)
        return Rect(left, top, right, bottom)
    }
}
