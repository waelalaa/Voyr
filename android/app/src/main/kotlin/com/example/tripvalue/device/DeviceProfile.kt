package com.example.tripvalue.device

import android.graphics.Rect

/**
 * Full device snapshot used for screen-category classification and calibration keys.
 * Distinct from [com.example.tripvalue.detection.DeviceProfile] (detection-time bitmap metrics).
 */
data class DeviceProfile(
    val widthPx: Int,
    val heightPx: Int,
    val density: Float,
    val densityDpi: Int,
    val fontScale: Float,
    val displayScaling: Float,
    val smallestWidthDp: Int,
    val aspectRatio: Float,
    val orientation: String,
    val safeInsets: Rect,
    val statusBarHeightPx: Int,
    val navBarHeightPx: Int,
    val androidVersion: Int,
    val manufacturer: String,
    val model: String,
    val isTablet: Boolean,
    val isFoldable: Boolean,
    val screenCategory: ScreenCategory
) {
    /** Stable fingerprint for cache invalidation on display changes. */
    fun configFingerprint(): String =
        "${widthPx}x${heightPx}|d=$density|dpi=$densityDpi|fs=$fontScale|" +
            "ds=$displayScaling|sw=$smallestWidthDp|o=$orientation"

    fun isCompactScreen(): Boolean =
        heightPx in 1 until com.example.tripvalue.detection.DeviceProfile.COMPACT_SCREEN_MAX_HEIGHT_PX

    fun logTagSummary(): String =
        "category=$screenCategory ${widthPx}x${heightPx} density=$density " +
            "dpi=$densityDpi orientation=$orientation aspect=$aspectRatio " +
            "smallestWidthDp=$smallestWidthDp tablet=$isTablet foldable=$isFoldable " +
            "compact=${isCompactScreen()}"
}

enum class ScreenCategory {
    PHONE_PORTRAIT_NARROW,
    PHONE_PORTRAIT_STANDARD,
    PHONE_PORTRAIT_TALL,
    PHONE_LANDSCAPE_NARROW,
    PHONE_LANDSCAPE_WIDE,
    TABLET_PORTRAIT,
    TABLET_LANDSCAPE,
    FOLDABLE_INNER,
    FOLDABLE_OUTER,
    UNKNOWN
}

object ScreenCategoryClassifier {
    private const val TABLET_SMALLEST_WIDTH_DP = 600
    private const val FOLDABLE_MIN_ASPECT = 2.1f

    fun classify(
        widthPx: Int,
        heightPx: Int,
        density: Float,
        smallestWidthDp: Int,
        orientation: String,
        isFoldable: Boolean
    ): ScreenCategory {
        if (widthPx <= 0 || heightPx <= 0) return ScreenCategory.UNKNOWN

        val isPortrait = orientation == "portrait"
        val shortSide = minOf(widthPx, heightPx)
        val longSide = maxOf(widthPx, heightPx)
        val aspect = shortSide.toFloat() / longSide

        if (isFoldable) {
            return if (shortSide >= dpToPx(600, density)) {
                ScreenCategory.FOLDABLE_INNER
            } else {
                ScreenCategory.FOLDABLE_OUTER
            }
        }

        if (smallestWidthDp >= TABLET_SMALLEST_WIDTH_DP) {
            return if (isPortrait) ScreenCategory.TABLET_PORTRAIT else ScreenCategory.TABLET_LANDSCAPE
        }

        if (isPortrait) {
            return when {
                aspect < 0.44f -> ScreenCategory.PHONE_PORTRAIT_TALL
                aspect < 0.48f -> ScreenCategory.PHONE_PORTRAIT_STANDARD
                else -> ScreenCategory.PHONE_PORTRAIT_NARROW
            }
        }

        return if (aspect < 0.42f) {
            ScreenCategory.PHONE_LANDSCAPE_WIDE
        } else {
            ScreenCategory.PHONE_LANDSCAPE_NARROW
        }
    }

    /** Foldable heuristic when hardware feature unavailable. */
    fun isLikelyFoldable(widthPx: Int, heightPx: Int): Boolean {
        if (widthPx <= 0 || heightPx <= 0) return false
        val ratio = maxOf(widthPx, heightPx).toFloat() / minOf(widthPx, heightPx)
        return ratio >= FOLDABLE_MIN_ASPECT
    }

    fun dpToPx(dp: Int, density: Float): Int = (dp * density + 0.5f).toInt()
}
