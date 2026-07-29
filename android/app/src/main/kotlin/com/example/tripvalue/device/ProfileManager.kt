package com.example.tripvalue.device

import android.content.Context
import android.graphics.Rect
import android.util.Log
import com.example.tripvalue.detection.CardDetector

/**
 * Loads/saves device profile and card calibration; decides cache hit vs rebuild.
 * Singleton entry point for the rest of the app.
 */
object ProfileManager {
    private const val TAG = "TripValueDeviceProfile"
    private const val MISS_THRESHOLD = 3

    @Volatile
    private var initialized = false

    private lateinit var cache: DeviceCache
    private lateinit var analyzer: DeviceAnalyzer
    private var profile: DeviceProfile? = null
    private var calibration: CardCalibration? = null
    private var configWatcher: ConfigurationWatcher? = null
    private var consecutiveMisses = 0

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appContext = context.applicationContext
            cache = DeviceCache(appContext)
            analyzer = DeviceAnalyzer()
            profile = loadOrRebuild(appContext)
            calibration = loadCalibrationIfMatching()
            configWatcher = ConfigurationWatcher.register(appContext) {
                onConfigurationChanged(appContext)
            }
            configWatcher?.syncFingerprint(profile!!)
            initialized = true
            Log.d(TAG, "Device Profile Loaded ${profile?.logTagSummary()}")
        }
    }

    fun getProfile(): DeviceProfile? = profile

    fun hasCalibration(): Boolean = calibration?.isValid() == true

    /**
     * Optional cached card bounds from persisted calibration percents.
     * Returns null when cache missing, invalid, or screen dimensions mismatch profile.
     */
    fun getCachedCardBounds(screenWidth: Int, screenHeight: Int): Rect? {
        val cal = calibration ?: return null
        val currentProfile = profile ?: return null

        if (cal.configFingerprint != currentProfile.configFingerprint()) {
            Log.d(TAG, "Cache Invalidated calibration fingerprint mismatch")
            invalidateCalibration("fingerprint_mismatch")
            return null
        }

        if (currentProfile.widthPx != screenWidth || currentProfile.heightPx != screenHeight) {
            return null
        }

        val bounds = cal.toBounds(screenWidth, screenHeight) ?: run {
            invalidateCalibration("invalid_bounds")
            return null
        }

        Log.d(TAG, "OCR Using Cached Bounds $bounds category=${cal.screenCategory}")
        return bounds
    }

    /**
     * Build a low-confidence card hint from cached bounds (zero-risk optional path).
     */
    fun getCachedCardHint(screenWidth: Int, screenHeight: Int): CardDetector.DetectedCard? {
        val bounds = getCachedCardBounds(screenWidth, screenHeight) ?: return null
        return CardDetector.DetectedCard(
            bounds = bounds,
            productBounds = null,
            productLabel = null,
            fareZone = null,
            source = "device_calibration_hint",
            confidence = 0.55f
        )
    }

    fun recordSuccessfulCardDetection(bounds: Rect, screenWidth: Int, screenHeight: Int) {
        val currentProfile = profile ?: return
        consecutiveMisses = 0

        if (hasCalibration() && calibration?.configFingerprint == currentProfile.configFingerprint()) {
            return
        }

        Log.d(TAG, "Calibration Started first_offer_detected")
        val newCalibration = CardCalibration.fromBounds(bounds, screenWidth, screenHeight, currentProfile)
            ?: return
        calibration = newCalibration
        cache.saveCalibration(newCalibration)
    }

    fun recordCardMiss() {
        consecutiveMisses++
        if (consecutiveMisses >= MISS_THRESHOLD && hasCalibration()) {
            Log.d(
                TAG,
                "Cache Invalidated repeated card miss count=$consecutiveMisses — recalibrate on next detection"
            )
            invalidateCalibration("repeated_miss")
            consecutiveMisses = 0
        }
    }

    fun invalidateCalibration(reason: String) {
        calibration = null
        cache.clearCalibration()
        Log.d(TAG, "Cache Invalidated calibration reason=$reason")
    }

    fun rebuildProfile(context: Context): DeviceProfile {
        val rebuilt = analyzer.analyze(context.applicationContext)
        profile = rebuilt
        configWatcher?.syncFingerprint(rebuilt)
        calibration = loadCalibrationIfMatching()
        Log.d(TAG, "Device Profile Created rebuild ${rebuilt.logTagSummary()}")
        return rebuilt
    }

    private fun loadOrRebuild(context: Context): DeviceProfile {
        val cached = cache.loadProfile()
        val currentRaw = ScreenMetrics.collect(context)
        val current = ScreenMetrics.toDeviceProfile(currentRaw)

        if (cached != null && cached.configFingerprint() == current.configFingerprint()) {
            Log.d(TAG, "Device Profile Loaded from cache ${cached.logTagSummary()}")
            return cached
        }

        if (cached != null) {
            Log.d(TAG, "Cache Invalidated profile fingerprint drift")
            cache.clearAll()
        }

        cache.saveProfile(current)
        Log.d(TAG, "Device Profile Created fresh ${current.logTagSummary()}")
        return current
    }

    private fun loadCalibrationIfMatching(): CardCalibration? {
        val cal = cache.loadCalibration() ?: return null
        val currentProfile = profile ?: return null
        if (cal.configFingerprint != currentProfile.configFingerprint()) {
            Log.d(TAG, "Cache Invalidated calibration profile mismatch")
            cache.clearCalibration()
            return null
        }
        return cal
    }

    private fun onConfigurationChanged(context: Context) {
        cache.clearCalibration()
        calibration = null
        consecutiveMisses = 0
        profile = loadOrRebuild(context.applicationContext)
        configWatcher?.syncFingerprint(profile!!)
        Log.d(TAG, "Device Profile Loaded after config change ${profile?.logTagSummary()}")
    }

    internal fun resetForTests() {
        initialized = false
        profile = null
        calibration = null
        consecutiveMisses = 0
        configWatcher = null
    }
}
