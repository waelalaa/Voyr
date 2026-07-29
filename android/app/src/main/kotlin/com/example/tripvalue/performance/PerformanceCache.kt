package com.example.tripvalue.performance

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.tripvalue.device.ScreenCategory
import org.json.JSONObject

/**
 * SharedPreferences persistence for [PerformanceProfile].
 */
class PerformanceCache(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): PerformanceProfile? {
        val json = prefs.getString(KEY_PROFILE, null) ?: return null
        return try {
            decode(json)
        } catch (e: Exception) {
            Log.w(TAG, "Cache Invalidated corrupt performance profile: ${e.message}")
            prefs.edit().remove(KEY_PROFILE).apply()
            null
        }
    }

    fun save(profile: PerformanceProfile) {
        prefs.edit().putString(KEY_PROFILE, encode(profile)).apply()
        Log.d(TAG, "Performance profile saved ${profile.logSummary()}")
    }

    fun clear() {
        prefs.edit().clear().apply()
        Log.d(TAG, "Cache Invalidated performance profile cleared")
    }

    fun getStoredFingerprint(): String? = prefs.getString(KEY_FINGERPRINT, null)

    fun saveFingerprint(fingerprint: String) {
        prefs.edit().putString(KEY_FINGERPRINT, fingerprint).apply()
    }

    companion object {
        private const val TAG = "TripValuePerfProfile"
        const val PREFS_NAME = "tripvalue_performance_profile"

        private const val KEY_PROFILE = "performance_profile"
        private const val KEY_FINGERPRINT = "cache_fingerprint"

        internal fun encode(profile: PerformanceProfile): String = JSONObject().apply {
            put("tier", profile.tier.name)
            put("cpuArch", profile.cpuArch)
            put("cpuCores", profile.cpuCores)
            put("availRamMb", profile.availRamMb)
            put("totalRamMb", profile.totalRamMb)
            put("androidVersion", profile.androidVersion)
            put("widthPx", profile.widthPx)
            put("heightPx", profile.heightPx)
            put("densityDpi", profile.densityDpi)
            put("screenCategory", profile.screenCategory.name)
            put("gpuInfo", profile.gpuInfo)
            put("benchmarkScore", profile.benchmarkScore)
            put("analyzedAtMs", profile.analyzedAtMs)
        }.toString()

        internal fun decode(json: String): PerformanceProfile {
            val o = JSONObject(json)
            return PerformanceProfile(
                tier = PerformanceTier.valueOf(o.getString("tier")),
                cpuArch = o.getString("cpuArch"),
                cpuCores = o.getInt("cpuCores"),
                availRamMb = o.getInt("availRamMb"),
                totalRamMb = o.getInt("totalRamMb"),
                androidVersion = o.getInt("androidVersion"),
                widthPx = o.getInt("widthPx"),
                heightPx = o.getInt("heightPx"),
                densityDpi = o.getInt("densityDpi"),
                screenCategory = ScreenCategory.valueOf(o.getString("screenCategory")),
                gpuInfo = o.optString("gpuInfo").takeIf { it.isNotBlank() },
                benchmarkScore = o.getInt("benchmarkScore"),
                analyzedAtMs = o.optLong("analyzedAtMs", System.currentTimeMillis())
            )
        }
    }
}
