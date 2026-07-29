package com.example.tripvalue.device

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowInsets

/**
 * Collects display metrics from Context / Resources / optional WindowInsets.
 */
object ScreenMetrics {

    data class RawMetrics(
        val widthPx: Int,
        val heightPx: Int,
        val density: Float,
        val densityDpi: Int,
        val fontScale: Float,
        val displayScaling: Float,
        val smallestWidthDp: Int,
        val orientation: String,
        val safeInsets: Rect,
        val statusBarHeightPx: Int,
        val navBarHeightPx: Int,
        val isTablet: Boolean,
        val isFoldable: Boolean
    )

    fun collect(context: Context, windowInsets: WindowInsets? = null): RawMetrics {
        val resources = context.resources
        val config = resources.configuration
        val metrics = resources.displayMetrics

        val widthPx = metrics.widthPixels
        val heightPx = metrics.heightPixels
        val orientation = orientationLabel(config.orientation)
        val aspectRatio = aspectRatio(widthPx, heightPx)

        val insets = resolveInsets(context, windowInsets, metrics)
        val isFoldable = detectFoldable(context, widthPx, heightPx)
        val isTablet = config.smallestScreenWidthDp >= 600

        return RawMetrics(
            widthPx = widthPx,
            heightPx = heightPx,
            density = metrics.density,
            densityDpi = metrics.densityDpi,
            fontScale = config.fontScale,
            displayScaling = displayScalingFactor(metrics),
            smallestWidthDp = config.smallestScreenWidthDp,
            orientation = orientation,
            safeInsets = insets.safeInsets,
            statusBarHeightPx = insets.statusBarHeightPx,
            navBarHeightPx = insets.navBarHeightPx,
            isTablet = isTablet,
            isFoldable = isFoldable
        )
    }

    fun toDeviceProfile(raw: RawMetrics): DeviceProfile {
        val aspectRatio = aspectRatio(raw.widthPx, raw.heightPx)
        val category = ScreenCategoryClassifier.classify(
            widthPx = raw.widthPx,
            heightPx = raw.heightPx,
            density = raw.density,
            smallestWidthDp = raw.smallestWidthDp,
            orientation = raw.orientation,
            isFoldable = raw.isFoldable
        )
        return DeviceProfile(
            widthPx = raw.widthPx,
            heightPx = raw.heightPx,
            density = raw.density,
            densityDpi = raw.densityDpi,
            fontScale = raw.fontScale,
            displayScaling = raw.displayScaling,
            smallestWidthDp = raw.smallestWidthDp,
            aspectRatio = aspectRatio,
            orientation = raw.orientation,
            safeInsets = raw.safeInsets,
            statusBarHeightPx = raw.statusBarHeightPx,
            navBarHeightPx = raw.navBarHeightPx,
            androidVersion = Build.VERSION.SDK_INT,
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            isTablet = raw.isTablet,
            isFoldable = raw.isFoldable,
            screenCategory = category
        )
    }

    fun aspectRatio(widthPx: Int, heightPx: Int): Float {
        if (widthPx <= 0 || heightPx <= 0) return 0f
        return minOf(widthPx, heightPx).toFloat() / maxOf(widthPx, heightPx)
    }

    fun displayScalingFactor(metrics: DisplayMetrics): Float {
        if (metrics.densityDpi <= 0) return 1f
        return metrics.densityDpi / 160f
    }

    private data class InsetSnapshot(
        val safeInsets: Rect,
        val statusBarHeightPx: Int,
        val navBarHeightPx: Int
    )

    private fun resolveInsets(
        context: Context,
        windowInsets: WindowInsets?,
        metrics: DisplayMetrics
    ): InsetSnapshot {
        if (windowInsets != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val systemBars = windowInsets.getInsets(WindowInsets.Type.systemBars())
            val safe = Rect(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            return InsetSnapshot(
                safeInsets = safe,
                statusBarHeightPx = systemBars.top,
                navBarHeightPx = systemBars.bottom
            )
        }

        val statusBarId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val navBarId = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val statusBar = if (statusBarId > 0) context.resources.getDimensionPixelSize(statusBarId) else 0
        val navBar = if (navBarId > 0) context.resources.getDimensionPixelSize(navBarId) else 0
        return InsetSnapshot(
            safeInsets = Rect(0, statusBar, 0, navBar),
            statusBarHeightPx = statusBar,
            navBarHeightPx = navBar
        )
    }

    private fun detectFoldable(context: Context, widthPx: Int, heightPx: Int): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pm = context.packageManager
            if (pm.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)) return true
            if (pm.hasSystemFeature("android.hardware.type.foldable")) return true
        }
        return ScreenCategoryClassifier.isLikelyFoldable(widthPx, heightPx)
    }

    private fun orientationLabel(orientation: Int): String = when (orientation) {
        Configuration.ORIENTATION_LANDSCAPE -> "landscape"
        Configuration.ORIENTATION_PORTRAIT -> "portrait"
        else -> "undefined"
    }
}
