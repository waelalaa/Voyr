package com.example.tripvalue.performance

import android.content.Context
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.example.tripvalue.device.DeviceProfile
import com.example.tripvalue.device.ProfileManager
import com.example.tripvalue.device.ScreenCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerformanceTierClassifierTest {

    private val device = sampleDevice()

    @Test
    fun lowTier_whenRamBelow3Gb() {
        val tier = PerformanceAnalyzer.classifyTier(
            raw = rawMetrics(totalRamMb = 2048, cpuCores = 6, benchmarkScore = 100),
            device = device
        )
        assertEquals(PerformanceTier.LOW, tier)
    }

    @Test
    fun lowTier_whenFourCoresAndLowDensity() {
        val tier = PerformanceAnalyzer.classifyTier(
            raw = rawMetrics(totalRamMb = 4096, cpuCores = 4, benchmarkScore = 100),
            device = device.copy(densityDpi = 240)
        )
        assertEquals(PerformanceTier.LOW, tier)
    }

    @Test
    fun lowTier_whenBenchmarkSlow() {
        val tier = PerformanceAnalyzer.classifyTier(
            raw = rawMetrics(totalRamMb = 4096, cpuCores = 6, benchmarkScore = 20),
            device = device
        )
        assertEquals(PerformanceTier.LOW, tier)
    }

    @Test
    fun mediumTier_typicalMidRange() {
        val tier = PerformanceAnalyzer.classifyTier(
            raw = rawMetrics(totalRamMb = 4096, cpuCores = 6, benchmarkScore = 80),
            device = device
        )
        assertEquals(PerformanceTier.MEDIUM, tier)
    }

    @Test
    fun highTier_sixToEightGbEightCores() {
        val tier = PerformanceAnalyzer.classifyTier(
            raw = rawMetrics(totalRamMb = 7168, cpuCores = 8, benchmarkScore = 100),
            device = device
        )
        assertEquals(PerformanceTier.HIGH, tier)
    }

    @Test
    fun flagshipTier_highRamBenchmarkAndResolution() {
        val tier = PerformanceAnalyzer.classifyTier(
            raw = rawMetrics(totalRamMb = 12288, cpuCores = 8, benchmarkScore = 200),
            device = device.copy(widthPx = 1440, heightPx = 3200)
        )
        assertEquals(PerformanceTier.FLAGSHIP, tier)
    }

    private fun rawMetrics(totalRamMb: Int, cpuCores: Int, benchmarkScore: Int) =
        PerformanceAnalyzer.RawMetrics(
            cpuArch = "arm64-v8a",
            cpuCores = cpuCores,
            availRamMb = totalRamMb / 2,
            totalRamMb = totalRamMb,
            gpuInfo = "test",
            benchmarkScore = benchmarkScore
        )

    private fun sampleDevice() = DeviceProfile(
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
        model = "Generic",
        isTablet = false,
        isFoldable = false,
        screenCategory = ScreenCategory.PHONE_PORTRAIT_STANDARD
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerformanceCacheTest {

    private lateinit var context: Context
    private lateinit var cache: PerformanceCache

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(PerformanceCache.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        cache = PerformanceCache(context)
    }

    @Test
    fun profileRoundTrip() {
        val profile = sampleProfile(PerformanceTier.MEDIUM)
        cache.save(profile)
        val loaded = cache.load()
        assertNotNull(loaded)
        assertEquals(profile.tier, loaded!!.tier)
        assertEquals(profile.cacheFingerprint(), loaded.cacheFingerprint())
        assertEquals(profile.benchmarkScore, loaded.benchmarkScore)
    }

    @Test
    fun corruptProfile_deletedOnLoad() {
        context.getSharedPreferences(PerformanceCache.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("performance_profile", "{bad-json")
            .commit()
        assertNull(cache.load())
    }

    @Test
    fun encodeDecode_internalApi() {
        val profile = sampleProfile(PerformanceTier.HIGH)
        val json = PerformanceCache.encode(profile)
        val decoded = PerformanceCache.decode(json)
        assertEquals(profile.tier, decoded.tier)
        assertEquals(profile.cpuCores, decoded.cpuCores)
        assertEquals(profile.screenCategory, decoded.screenCategory)
    }

    private fun sampleProfile(tier: PerformanceTier) = PerformanceProfile(
        tier = tier,
        cpuArch = "arm64-v8a",
        cpuCores = 8,
        availRamMb = 4096,
        totalRamMb = 8192,
        androidVersion = 34,
        widthPx = 1080,
        heightPx = 2400,
        densityDpi = 440,
        screenCategory = ScreenCategory.PHONE_PORTRAIT_STANDARD,
        gpuInfo = "test-gpu",
        benchmarkScore = 120
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OCRStrategyTierTest {

    @Test
    fun maxRetriesIncreaseWithTier() {
        val low = OCRStrategy.forTier(PerformanceTier.LOW).maxRetries
        val medium = OCRStrategy.forTier(PerformanceTier.MEDIUM).maxRetries
        val high = OCRStrategy.forTier(PerformanceTier.HIGH).maxRetries
        val flagship = OCRStrategy.forTier(PerformanceTier.FLAGSHIP).maxRetries
        assertTrue(low < medium)
        assertTrue(medium < high)
        assertTrue(high < flagship)
        assertEquals(1, low)
        assertEquals(2, medium)
        assertEquals(4, high)
        assertEquals(6, flagship)
    }

    @Test
    fun lowTierDisablesFullScreenScan() {
        val strategy = OCRStrategy.forTier(PerformanceTier.LOW)
        assertEquals(false, strategy.useFullScreenScan)
        assertEquals(true, strategy.useCachedCalibrationFirst)
    }

    @Test
    fun retryStrategyShrinksOnLowTier() {
        val low = RetryStrategy.forTier(PerformanceTier.LOW)
        val flagship = RetryStrategy.forTier(PerformanceTier.FLAGSHIP)
        assertTrue(low.scaleFactors.size < flagship.scaleFactors.size)
        assertTrue(low.offsetsDp.size < flagship.offsetsDp.size)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdaptivePerformanceEngineTest {

    private val device = sampleDevice()
    private val compactDevice = device.copy(heightPx = 1600)

    @Test
    fun lowCompact_enablesEagerAndSkipOcr() {
        val profile = sampleProfile(PerformanceTier.LOW)
        val params = AdaptivePerformanceEngine.build(profile, compactDevice)
        assertTrue(params.eagerDetectionEnabled)
        assertTrue(params.isCompactScreen)
        assertTrue(params.skipOcrWhenA11yFresh)
        assertTrue(params.debounceMs <= 40L)
    }

    @Test
    fun flagship_disablesSkipOcr() {
        val profile = sampleProfile(PerformanceTier.FLAGSHIP)
        val params = AdaptivePerformanceEngine.build(profile, device)
        assertEquals(false, params.skipOcrWhenA11yFresh)
        assertEquals(false, params.eagerDetectionEnabled)
    }

    @Test
    fun runtimeNudge_increasesEffectiveInterval() {
        val profile = sampleProfile(PerformanceTier.LOW)
        val built = AdaptivePerformanceEngine.build(profile, compactDevice)
        val nudged = built.copy(runtimeOcrIntervalNudgeMs = 70L)
        AdaptivePerformanceEngine.resetForTests()
        AdaptivePerformanceEngine.build(profile, compactDevice)
        assertTrue(nudged.effectiveOcrMinIntervalMs() > built.ocrMinIntervalMs)
    }

    private fun sampleProfile(tier: PerformanceTier) = PerformanceProfile(
        tier = tier,
        cpuArch = "arm64-v8a",
        cpuCores = 8,
        availRamMb = 2048,
        totalRamMb = 4096,
        androidVersion = 34,
        widthPx = 1080,
        heightPx = 2400,
        densityDpi = 440,
        screenCategory = ScreenCategory.PHONE_PORTRAIT_STANDARD,
        gpuInfo = "test-gpu",
        benchmarkScore = 80
    )

    private fun sampleDevice() = DeviceProfile(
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
        model = "Generic",
        isTablet = false,
        isFoldable = false,
        screenCategory = ScreenCategory.PHONE_PORTRAIT_STANDARD
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerformanceManagerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        PerformanceManager.resetForTests()
        ProfileManager.resetForTests()
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(PerformanceCache.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun initialize_loadsProfileAndStrategies() {
        ProfileManager.initialize(context)
        PerformanceManager.initialize(context)
        assertNotNull(PerformanceManager.getProfile())
        assertNotNull(PerformanceManager.getOcrStrategy())
        assertNotNull(PerformanceManager.getRetryStrategy())
        assertNotNull(PerformanceManager.getAdaptiveParams())
    }
}
