package com.example.tripvalue.detection

import android.content.Context
import android.content.res.Configuration
import android.util.Log

/**
 * Snapshot of display characteristics — logging and dp conversion only.
 */
data class DeviceProfile(
    val widthPx: Int,
    val heightPx: Int,
    val density: Float,
    val densityDpi: Int,
    val orientation: String,
    val aspectRatio: Float,
    val smallestWidthDp: Int
) {
    fun dpToPx(dp: Int): Int = (dp * density + 0.5f).toInt()

    fun isCompactScreen(): Boolean = Companion.isCompactScreen(heightPx)

    fun log(tag: String = TAG) {
        Log.d(
            tag,
            "DEVICE_PROFILE width=$widthPx height=$heightPx density=$density " +
                "dpi=$densityDpi orientation=$orientation aspect=$aspectRatio " +
                "smallestWidthDp=$smallestWidthDp compact=${isCompactScreen()}"
        )
    }

    companion object {
        private const val TAG = "TripValueDetection"
        const val COMPACT_SCREEN_MAX_HEIGHT_PX = 1700

        fun isCompactScreen(heightPx: Int): Boolean =
            heightPx in 1 until COMPACT_SCREEN_MAX_HEIGHT_PX

        fun fromContext(context: Context): DeviceProfile {
            val metrics = context.resources.displayMetrics
            val config = context.resources.configuration
            val width = metrics.widthPixels
            val height = metrics.heightPixels
            val aspect = if (height > 0) width.toFloat() / height else 0f
            val orientation = when (config.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> "landscape"
                Configuration.ORIENTATION_PORTRAIT -> "portrait"
                else -> "undefined"
            }
            return DeviceProfile(
                widthPx = width,
                heightPx = height,
                density = metrics.density,
                densityDpi = metrics.densityDpi,
                orientation = orientation,
                aspectRatio = aspect,
                smallestWidthDp = config.smallestScreenWidthDp
            )
        }

        fun fromBitmap(context: Context, bitmapWidth: Int, bitmapHeight: Int): DeviceProfile {
            val base = fromContext(context)
            if (base.widthPx == bitmapWidth && base.heightPx == bitmapHeight) return base
            val aspect = if (bitmapHeight > 0) bitmapWidth.toFloat() / bitmapHeight else 0f
            return base.copy(
                widthPx = bitmapWidth,
                heightPx = bitmapHeight,
                aspectRatio = aspect
            )
        }
    }
}
