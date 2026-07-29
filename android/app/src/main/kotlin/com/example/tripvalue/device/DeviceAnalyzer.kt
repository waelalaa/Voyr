package com.example.tripvalue.device

import android.content.Context
import android.util.Log
import android.view.WindowInsets

/**
 * One-time device analysis: collect metrics, classify screen, persist profile.
 */
class DeviceAnalyzer {
    fun analyze(context: Context, windowInsets: WindowInsets? = null): DeviceProfile {
        val appContext = context.applicationContext
        val deviceCache = DeviceCache(appContext)
        val raw = ScreenMetrics.collect(appContext, windowInsets)
        val profile = ScreenMetrics.toDeviceProfile(raw)
        deviceCache.saveProfile(profile)
        deviceCache.saveFingerprint(profile.configFingerprint())
        Log.d(TAG, "Device Profile Created ${profile.logTagSummary()}")
        return profile
    }

    companion object {
        private const val TAG = "TripValueDeviceProfile"
    }
}
