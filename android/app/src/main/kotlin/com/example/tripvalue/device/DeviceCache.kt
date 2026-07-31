package com.example.tripvalue.device

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONObject

/**
 * SharedPreferences persistence for device profile and card calibration.
 * Corrupt entries are deleted and rebuilt on next access.
 */
class DeviceCache(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadProfile(): DeviceProfile? {
        val json = prefs.getString(KEY_PROFILE, null) ?: return null
        return try {
            decodeProfile(json)
        } catch (e: Exception) {
            Log.w(TAG, "Cache Invalidated corrupt profile: ${e.message}")
            prefs.edit().remove(KEY_PROFILE).apply()
            null
        }
    }

    fun saveProfile(profile: DeviceProfile) {
        prefs.edit().putString(KEY_PROFILE, encodeProfile(profile)).apply()
        Log.d(TAG, "Device Profile Created/Loaded ${profile.logTagSummary()}")
    }

    fun loadCalibration(): CardCalibration? {
        val json = prefs.getString(KEY_CALIBRATION, null) ?: return null
        return try {
            decodeCalibration(json).also {
                if (!it.isValid()) throw IllegalStateException("calibration bounds invalid")
                Log.d(TAG, "Calibration Loaded category=${it.screenCategory} fingerprint=${it.configFingerprint}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cache Invalidated corrupt calibration: ${e.message}")
            prefs.edit().remove(KEY_CALIBRATION).apply()
            null
        }
    }

    fun saveCalibration(calibration: CardCalibration) {
        if (!calibration.isValid()) {
            Log.w(TAG, "Calibration save skipped ΓÇö invalid percents")
            return
        }
        prefs.edit().putString(KEY_CALIBRATION, encodeCalibration(calibration)).apply()
        Log.d(TAG, "Calibration Finished saved category=${calibration.screenCategory}")
    }

    fun clearCalibration() {
        prefs.edit().remove(KEY_CALIBRATION).apply()
        Log.d(TAG, "Cache Invalidated calibration cleared")
    }

    fun clearAll() {
        prefs.edit().clear().apply()
        Log.d(TAG, "Cache Invalidated all device cache cleared")
    }

    fun getStoredFingerprint(): String? = prefs.getString(KEY_FINGERPRINT, null)

    fun saveFingerprint(fingerprint: String) {
        prefs.edit().putString(KEY_FINGERPRINT, fingerprint).apply()
    }

    companion object {
        private const val TAG = "TripValueDeviceCache"
        const val PREFS_NAME = "tripvalue_device_cache"

        private const val KEY_PROFILE = "device_profile"
        private const val KEY_CALIBRATION = "card_calibration"
        private const val KEY_FINGERPRINT = "config_fingerprint"

        internal fun encodeProfile(profile: DeviceProfile): String = JSONObject().apply {
            put("widthPx", profile.widthPx)
            put("heightPx", profile.heightPx)
            put("density", profile.density.toDouble())
            put("densityDpi", profile.densityDpi)
            put("fontScale", profile.fontScale.toDouble())
            put("displayScaling", profile.displayScaling.toDouble())
            put("smallestWidthDp", profile.smallestWidthDp)
            put("aspectRatio", profile.aspectRatio.toDouble())
            put("orientation", profile.orientation)
            put("safeLeft", profile.safeInsets.left)
            put("safeTop", profile.safeInsets.top)
            put("safeRight", profile.safeInsets.right)
            put("safeBottom", profile.safeInsets.bottom)
            put("statusBarHeightPx", profile.statusBarHeightPx)
            put("navBarHeightPx", profile.navBarHeightPx)
            put("androidVersion", profile.androidVersion)
            put("manufacturer", profile.manufacturer)
            put("model", profile.model)
            put("isTablet", profile.isTablet)
            put("isFoldable", profile.isFoldable)
            put("screenCategory", profile.screenCategory.name)
        }.toString()

        internal fun decodeProfile(json: String): DeviceProfile {
            val o = JSONObject(json)
            return DeviceProfile(
                widthPx = o.getInt("widthPx"),
                heightPx = o.getInt("heightPx"),
                density = o.getDouble("density").toFloat(),
                densityDpi = o.getInt("densityDpi"),
                fontScale = o.getDouble("fontScale").toFloat(),
                displayScaling = o.getDouble("displayScaling").toFloat(),
                smallestWidthDp = o.getInt("smallestWidthDp"),
                aspectRatio = o.getDouble("aspectRatio").toFloat(),
                orientation = o.getString("orientation"),
                safeInsets = android.graphics.Rect(
                    o.getInt("safeLeft"),
                    o.getInt("safeTop"),
                    o.getInt("safeRight"),
                    o.getInt("safeBottom")
                ),
                statusBarHeightPx = o.getInt("statusBarHeightPx"),
                navBarHeightPx = o.getInt("navBarHeightPx"),
                androidVersion = o.getInt("androidVersion"),
                manufacturer = o.getString("manufacturer"),
                model = o.getString("model"),
                isTablet = o.getBoolean("isTablet"),
                isFoldable = o.getBoolean("isFoldable"),
                screenCategory = ScreenCategory.valueOf(o.getString("screenCategory"))
            )
        }

        internal fun encodeCalibration(calibration: CardCalibration): String = JSONObject().apply {
            put("cardLeftPercent", calibration.cardLeftPercent.toDouble())
            put("cardTopPercent", calibration.cardTopPercent.toDouble())
            put("cardWidthPercent", calibration.cardWidthPercent.toDouble())
            put("cardHeightPercent", calibration.cardHeightPercent.toDouble())
            put("configFingerprint", calibration.configFingerprint)
            put("screenCategory", calibration.screenCategory.name)
            put("capturedAtMs", calibration.capturedAtMs)
        }.toString()

        internal fun decodeCalibration(json: String): CardCalibration {
            val o = JSONObject(json)
            return CardCalibration(
                cardLeftPercent = o.getDouble("cardLeftPercent").toFloat(),
                cardTopPercent = o.getDouble("cardTopPercent").toFloat(),
                cardWidthPercent = o.getDouble("cardWidthPercent").toFloat(),
                cardHeightPercent = o.getDouble("cardHeightPercent").toFloat(),
                configFingerprint = o.getString("configFingerprint"),
                screenCategory = ScreenCategory.valueOf(o.getString("screenCategory")),
                capturedAtMs = o.getLong("capturedAtMs")
            )
        }
    }
}
