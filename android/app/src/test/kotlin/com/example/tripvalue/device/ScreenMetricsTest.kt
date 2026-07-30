package com.example.tripvalue.device

import android.content.Context
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenMetricsTest {

    @Test
    fun aspectRatio_portraitPhone() {
        assertEquals(0.45f, ScreenMetrics.aspectRatio(1080, 2400), 0.001f)
    }

    @Test
    fun aspectRatio_zeroSafe() {
        assertEquals(0f, ScreenMetrics.aspectRatio(0, 2400), 0.001f)
    }

    @Test
    fun displayScalingFactor_normalDpi() {
        val metrics = android.util.DisplayMetrics().apply { densityDpi = 440 }
        assertEquals(2.75f, ScreenMetrics.displayScalingFactor(metrics), 0.001f)
    }

    @Test
    fun collect_returnsPositiveDimensions() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val raw = ScreenMetrics.collect(context)
        assertTrue(raw.widthPx > 0)
        assertTrue(raw.heightPx > 0)
        assertTrue(raw.density > 0f)
    }

    @Test
    fun toDeviceProfile_mapsCategoryAndInsets() {
        val raw = ScreenMetrics.RawMetrics(
            widthPx = 1080,
            heightPx = 2400,
            density = 2.75f,
            densityDpi = 440,
            fontScale = 1f,
            displayScaling = 2.75f,
            smallestWidthDp = 393,
            orientation = "portrait",
            safeInsets = Rect(0, 80, 0, 48),
            statusBarHeightPx = 80,
            navBarHeightPx = 48,
            isTablet = false,
            isFoldable = false,
        )
        val profile = ScreenMetrics.toDeviceProfile(raw)
        assertEquals(1080, profile.widthPx)
        assertEquals(2400, profile.heightPx)
        assertEquals("portrait", profile.orientation)
        assertEquals(Rect(0, 80, 0, 48), profile.safeInsets)
        assertFalse(profile.isTablet)
    }
}
