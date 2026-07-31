package com.example.tripvalue.device

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.util.Log

/**
 * Detects orientation / resolution / density / fontScale / displaySize changes
 * and invalidates persisted device cache when configuration drifts.
 */
class ConfigurationWatcher private constructor(
    private val context: Context,
    private val onChanged: () -> Unit
) : ComponentCallbacks {
    private var lastFingerprint: String? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        val appContext = context.applicationContext
        val raw = ScreenMetrics.collect(appContext)
        val profile = ScreenMetrics.toDeviceProfile(raw)
        val fingerprint = profile.configFingerprint()
        val previous = lastFingerprint
        lastFingerprint = fingerprint

        if (previous == null) {
            Log.d(TAG, "Configuration Changed initial fingerprint=$fingerprint")
            return
        }

        if (previous != fingerprint) {
            Log.d(
                TAG,
                "Configuration Changed prev=$previous new=$fingerprint " +
                    "orientation=${profile.orientation} fontScale=${profile.fontScale}"
            )
            Log.d(TAG, "Cache Invalidated reason=config_change")
            onChanged()
        }
    }

    override fun onLowMemory() = Unit

    fun syncFingerprint(profile: DeviceProfile) {
        lastFingerprint = profile.configFingerprint()
    }

    companion object {
        private const val TAG = "TripValueConfigWatcher"

        @Volatile
        private var registered: ConfigurationWatcher? = null

        fun register(context: Context, onChanged: () -> Unit): ConfigurationWatcher {
            registered?.let { context.applicationContext.unregisterComponentCallbacks(it) }
            val watcher = ConfigurationWatcher(context.applicationContext, onChanged)
            context.applicationContext.registerComponentCallbacks(watcher)
            registered = watcher
            Log.d(TAG, "Configuration Changed watcher registered")
            return watcher
        }

        fun unregister(context: Context) {
            registered?.let {
                context.applicationContext.unregisterComponentCallbacks(it)
                registered = null
            }
        }
    }
}
