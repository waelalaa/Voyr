package com.example.tripvalue.device

import android.content.Context
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceCacheTest {

    private lateinit var context: Context
    private lateinit var cache: DeviceCache

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(DeviceCache.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        cache = DeviceCache(context)
    }

    @Test
    fun profileRoundTrip() {
        val profile = sampleProfile()
        cache.saveProfile(profile)
        val loaded = cache.loadProfile()
        assertNotNull(loaded)
        assertEquals(profile.configFingerprint(), loaded!!.configFingerprint())
        assertEquals(profile.screenCategory, loaded.screenCategory)
        assertEquals(profile.safeInsets, loaded.safeInsets)
    }

    @Test
    fun calibrationRoundTrip() {
        val calibration = CardCalibration(
            cardLeftPercent = 0.05f,
            cardTopPercent = 0.12f,
            cardWidthPercent = 0.90f,
            cardHeightPercent = 0.22f,
            configFingerprint = "1080x2400|d=2.75|dpi=440|fs=1.0|ds=2.75|sw=393|o=portrait",
            screenCategory = ScreenCategory.PHONE_PORTRAIT_STANDARD
        )
        cache.saveCalibration(calibration)
        val loaded = cache.loadCalibration()
        assertNotNull(loaded)
        assertEquals(calibration.cardLeftPercent, loaded!!.cardLeftPercent, 0.0001f)
        assertEquals(calibration.configFingerprint, loaded.configFingerprint)
    }

    @Test
    fun corruptProfile_deletedOnLoad() {
        context.getSharedPreferences(DeviceCache.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("device_profile", "{not-json")
            .commit()
        assertNull(cache.loadProfile())
    }

    @Test
    fun corruptCalibration_deletedOnLoad() {
        context.getSharedPreferences(DeviceCache.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("card_calibration", "{bad")
            .commit()
        assertNull(cache.loadCalibration())
    }

    @Test
    fun encodeDecodeProfile_internalApi() {
        val profile = sampleProfile()
        val json = DeviceCache.encodeProfile(profile)
        val decoded = DeviceCache.decodeProfile(json)
        assertEquals(profile.widthPx, decoded.widthPx)
        assertEquals(profile.manufacturer, decoded.manufacturer)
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
        manufacturer = "Samsung",
        model = "SM-A715F",
        isTablet = false,
        isFoldable = false,
        screenCategory = ScreenCategory.PHONE_PORTRAIT_STANDARD
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileManagerRebuildTest {

    @Before
    fun setUp() {
        ProfileManager.resetForTests()
        val context: Context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(DeviceCache.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun initialize_loadsOrCreatesProfile() {
        val context: Context = ApplicationProvider.getApplicationContext()
        ProfileManager.initialize(context)
        assertNotNull(ProfileManager.getProfile())
    }

    @Test
    fun calibrationInvalidated_onFingerprintMismatch() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val cache = DeviceCache(context)
        val profile = DeviceProfile(
            widthPx = 1080,
            heightPx = 2400,
            density = 2.75f,
            densityDpi = 440,
            fontScale = 1f,
            displayScaling = 2.75f,
            smallestWidthDp = 393,
            aspectRatio = 0.45f,
            orientation = "portrait",
            safeInsets = Rect(),
            statusBarHeightPx = 0,
            navBarHeightPx = 0,
            androidVersion = 34,
            manufacturer = "Test",
            model = "X",
            isTablet = false,
            isFoldable = false,
            screenCategory = ScreenCategory.PHONE_PORTRAIT_STANDARD
        )
        cache.saveProfile(profile)
        cache.saveCalibration(
            CardCalibration(
                cardLeftPercent = 0.05f,
                cardTopPercent = 0.12f,
                cardWidthPercent = 0.90f,
                cardHeightPercent = 0.22f,
                configFingerprint = "stale-fingerprint",
                screenCategory = ScreenCategory.PHONE_PORTRAIT_STANDARD
            )
        )

        ProfileManager.initialize(context)
        assertNull(ProfileManager.getCachedCardBounds(1080, 2400))
    }
}
