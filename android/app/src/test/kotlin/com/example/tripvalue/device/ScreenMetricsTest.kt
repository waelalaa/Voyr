package com.example.tripvalue.device

import android.graphics.Rect
import android.util.DisplayMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class ScreenMetricsTest {

    @Test
    fun aspectRatio_usesShortOverLong() {
        assertEquals(0.5f, ScreenMetrics.aspectRatio(1080, 2160), 0.001f)
        assertEquals(0.5f, ScreenMetrics.aspectRatio(2160, 1080), 0.001f)
    }

    @Test
    fun aspectRatio_zeroWhenInvalid() {
        assertEquals(0f, ScreenMetrics.aspectRatio(0, 1080), 0.001f)
        assertEquals(0f, ScreenMetrics.aspectRatio(1080, 0), 0.001f)
    }

    @Test
    fun displayScalingFactor_fromDensityDpi() {
        val metrics = DisplayMetrics().apply { densityDpi = 320 }
        assertEquals(2f, ScreenMetrics.displayScalingFactor(metrics), 0.001f)
    }

    @Test
    fun screenCategory_phonePortraitTall() {
        val category = ScreenCategoryClassifier.classify(
            widthPx = 1080,
            heightPx = 2520,
            density = 2.75f,
            smallestWidthDp = 393,
            orientation = "portrait",
            isFoldable = false
        )
        assertEquals(ScreenCategory.PHONE_PORTRAIT_TALL, category)
    }

    @Test
    fun screenCategory_tabletPortrait() {
        val category = ScreenCategoryClassifier.classify(
            widthPx = 1200,
            heightPx = 1920,
            density = 2f,
            smallestWidthDp = 600,
            orientation = "portrait",
            isFoldable = false
        )
        assertEquals(ScreenCategory.TABLET_PORTRAIT, category)
    }

    @Test
    fun screenCategory_foldableOuter() {
        val category = ScreenCategoryClassifier.classify(
            widthPx = 1080,
            heightPx = 2520,
            density = 2.625f,
            smallestWidthDp = 411,
            orientation = "portrait",
            isFoldable = true
        )
        assertEquals(ScreenCategory.FOLDABLE_OUTER, category)
    }

    @Test
    fun compactScreen_a04sHeight() {
        val profile = sampleProfile(heightPx = 1600)
        assertTrue(profile.isCompactScreen())
    }

    @Test
    fun compactScreen_a71Height() {
        val profile = sampleProfile(heightPx = 2400)
        assertFalse(profile.isCompactScreen())
    }

    private fun sampleProfile(heightPx: Int = 2400) = DeviceProfile(
        widthPx = 1080,
        heightPx = heightPx,
        density = 2.75f,
        densityDpi = 440,
        fontScale = 1f,
        displayScaling = 2.75f,
        smallestWidthDp = 393,
        aspectRatio = 1080f / heightPx,
        orientation = "portrait",
        safeInsets = Rect(0, 80, 0, 48),
        statusBarHeightPx = 80,
        navBarHeightPx = 48,
        androidVersion = 34,
        manufacturer = "Test",
        model = "Device",
        isTablet = false,
        isFoldable = false,
        screenCategory = ScreenCategory.PHONE_PORTRAIT_STANDARD
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardCalibrationTest {

    @Test
    fun fromBounds_roundTripsToPixelRect() {
        val profile = sampleProfile()
        val bounds = Rect(54, 320, 1026, 820)
        val calibration = CardCalibration.fromBounds(bounds, 1080, 2400, profile)!!
        assertTrue(calibration.isValid())

        val restored = calibration.toBounds(1080, 2400)!!
        assertEquals(bounds.left, restored.left)
        assertEquals(bounds.top, restored.top)
        assertEquals(bounds.right, restored.right)
        assertEquals(bounds.bottom, restored.bottom)
    }

    @Test
    fun invalidPercents_rejected() {
        val bad = CardCalibration(
            cardLeftPercent = 0.9f,
            cardTopPercent = 0.1f,
            cardWidthPercent = 0.5f,
            cardHeightPercent = 0.5f,
            configFingerprint = "x",
            screenCategory = ScreenCategory.UNKNOWN
        )
        assertFalse(bad.isValid())
    }

    private fun sampleProfile() = DeviceProfile(
        widthPx = 1080,
        heightPx = 2400,
        density = 2.75f,
        densityDpi = 440,
        fontScale = 1f,
        displayScaling = 2.75f,
        smallestWidthDp = 393,
        aspectRatio = 0.45f,
        orientation = "portrait",
        safeInsets = Rect(0, 80, 0, 48),
        statusBarHeightPx = 80,
        navBarHeightPx = 48,
        androidVersion = 34,
        manufacturer = "Test",
        model = "Device",
        isTablet = false,
        isFoldable = false,
        screenCategory = ScreenCategory.PHONE_PORTRAIT_STANDARD
    )
}
