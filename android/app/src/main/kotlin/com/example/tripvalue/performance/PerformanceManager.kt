package com.example.tripvalue.performance

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import com.example.tripvalue.device.ProfileManager
import com.example.tripvalue.device.ScreenMetrics

/**
 * Singleton entry point: load/save performance profile, expose OCR/retry strategies,
 * rebuild on configuration or RAM-class change.
 */
object PerformanceManager {
    private const val TAG = "TripValuePerfManager"

    @Volatile
    private var initialized = false

    private lateinit var cache: PerformanceCache
    private var profile: PerformanceProfile? = null
    private var configWatcher: ComponentCallbacks? = null

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appContext = context.applicationContext
            cache = PerformanceCache(appContext)
            profile = loadOrAnalyze(appContext)
            profile?.let {
                PerformanceOptimizer.apply(it)
                refreshAdaptiveParams(appContext)
            }
            registerConfigWatcher(appContext)
            initialized = true
            logLoadedStrategies()
            Log.d(TAG, "PerformanceManager initialized ${profile?.logSummary()}")
        }
    }

    fun getProfile(): PerformanceProfile? = profile

    fun getOcrStrategy(): OCRStrategy? =
        profile?.let { PerformanceOptimizer.getOcrStrategy() }

    fun getRetryStrategy(): RetryStrategy? =
        profile?.let { PerformanceOptimizer.getRetryStrategy() }

    fun getOptimizerSettings(): PerformanceOptimizer.Settings? =
        profile?.let { PerformanceOptimizer.getSettings() }

    fun getAdaptiveParams(): AdaptivePerformanceEngine.Params? =
        AdaptivePerformanceEngine.current()

    fun refreshAdaptiveParams(context: Context? = null) {
        val perf = profile ?: return
        val device = ProfileManager.getProfile()
            ?: context?.let { ctx ->
                ScreenMetrics.toDeviceProfile(ScreenMetrics.collect(ctx.applicationContext))
            }
            ?: return
        val effectiveProfile = perf.copy(tier = PerformanceOptimizer.getCurrentTier())
        AdaptivePerformanceEngine.refresh(effectiveProfile, device, preserveRuntimeNudge = true)
    }

    fun shouldSkipFullScreenWhenCalibrated(): Boolean {
        val strategy = getOcrStrategy() ?: return false
        return !strategy.useFullScreenScan && ProfileManager.hasCalibration()
    }

    fun onLowMemory(context: Context) {
        if (MemoryMonitor.shouldClearCaches(context)) {
            Log.w(TAG, "Low memory — advisory cache clear signal")
        }
    }

    fun rebuild(context: Context): PerformanceProfile {
        val rebuilt = PerformanceAnalyzer.analyze(context.applicationContext)
        profile = rebuilt
        cache.save(rebuilt)
        cache.saveFingerprint(rebuilt.cacheFingerprint())
        PerformanceOptimizer.apply(rebuilt)
        refreshAdaptiveParams(context.applicationContext)
        logLoadedStrategies()
        Log.d(TAG, "Performance profile rebuilt ${rebuilt.logSummary()}")
        return rebuilt
    }

    private fun loadOrAnalyze(context: Context): PerformanceProfile {
        val cached = cache.load()
        val currentFingerprint = currentFingerprint(context)

        if (cached != null && cached.cacheFingerprint() == cache.getStoredFingerprint()) {
            Log.d(TAG, "Performance profile loaded from cache ${cached.logSummary()}")
            return cached
        }

        if (cached != null) {
            Log.d(TAG, "Cache Invalidated performance fingerprint drift")
            cache.clear()
        }

        val fresh = PerformanceAnalyzer.analyze(context)
        cache.save(fresh)
        cache.saveFingerprint(currentFingerprint)
        return fresh
    }

    private fun currentFingerprint(context: Context): String {
        val device = ProfileManager.getProfile()
            ?: ScreenMetrics.toDeviceProfile(ScreenMetrics.collect(context))
        val raw = PerformanceAnalyzer.collectRawMetrics(context)
        return PerformanceProfile.fromDeviceProfile(
            device = device,
            cpuArch = raw.cpuArch,
            cpuCores = raw.cpuCores,
            availRamMb = raw.availRamMb,
            totalRamMb = raw.totalRamMb,
            gpuInfo = raw.gpuInfo,
            benchmarkScore = raw.benchmarkScore,
            tier = PerformanceTier.MEDIUM
        ).cacheFingerprint()
    }

    private fun registerConfigWatcher(context: Context) {
        configWatcher?.let { context.unregisterComponentCallbacks(it) }
        val watcher = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                val appContext = context.applicationContext
                val cached = profile ?: return
                val newFingerprint = currentFingerprint(appContext)
                if (cached.cacheFingerprint() != newFingerprint) {
                    Log.d(TAG, "Cache Invalidated config or RAM class change")
                    rebuild(appContext)
                }
            }

            override fun onLowMemory() {
                onLowMemory(context.applicationContext)
            }
        }
        context.registerComponentCallbacks(watcher)
        configWatcher = watcher
    }

    private fun logLoadedStrategies() {
        val tier = profile?.tier ?: return
        OCRStrategy.logSelected(PerformanceOptimizer.getOcrStrategy(), tier)
        RetryStrategy.logSelected(PerformanceOptimizer.getRetryStrategy(), tier)
    }

    internal fun resetForTests() {
        initialized = false
        profile = null
        configWatcher = null
        PerformanceOptimizer.resetForTests()
        RuntimeMonitor.resetForTests()
        MemoryMonitor.resetForTests()
        CPUOptimizer.resetForTests()
        AdaptivePerformanceEngine.resetForTests()
    }
}
