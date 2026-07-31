package com.example.tripvalue.performance

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.os.Process
import android.util.Log
import com.example.tripvalue.device.DeviceProfile
import com.example.tripvalue.device.ProfileManager
import com.example.tripvalue.device.ScreenMetrics

/**
 * Singleton entry point: load/save performance profile, expose OCR/retry strategies,
 * rebuild on configuration or RAM-class change.
 */
object PerformanceManager {
    private const val TAG = "TripValuePerfManager"

    /**
     * Master switch for adaptive runtime params. When false, consumers use
     * [PerformanceOptimizer] scan intervals and hardcoded a11y defaults only.
     * Default true — engine falls back to Optimizer on any init/refresh failure.
     */
    const val ADAPTIVE_PERFORMANCE_ENABLED = true

    data class ScanIntervals(
        val idleScanIntervalMs: Long,
        val overlayScanIntervalMs: Long,
        val noCardScanIntervalMs: Long
    )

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
                initAdaptiveEngine(appContext, it)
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

    fun isAdaptivePerformanceEnabled(): Boolean = ADAPTIVE_PERFORMANCE_ENABLED

    fun getAdaptiveParams(): AdaptivePerformanceEngine.Params? =
        if (ADAPTIVE_PERFORMANCE_ENABLED) AdaptivePerformanceEngine.current() else null

    /**
     * Optimizer settings with adaptive scan intervals when the engine is active.
     * OCR/retry/cpu strategies always come from [PerformanceOptimizer] (fallback).
     */
    fun getEffectiveOptimizerSettings(): PerformanceOptimizer.Settings? {
        val base = getOptimizerSettings() ?: return null
        if (!ADAPTIVE_PERFORMANCE_ENABLED) return base
        return try {
            val adaptive = getAdaptiveParams() ?: return base
            base.copy(
                idleScanIntervalMs = adaptive.effectiveIdleScanIntervalMs(),
                overlayScanIntervalMs = adaptive.overlayScanIntervalMs,
                noCardScanIntervalMs = adaptive.effectiveNoCardScanIntervalMs()
            )
        } catch (e: Exception) {
            Log.w(TAG, "getEffectiveOptimizerSettings adaptive fallback", e)
            base
        }
    }

    fun getEffectiveScanIntervals(): ScanIntervals? {
        val optimizer = getOptimizerSettings()
        if (!ADAPTIVE_PERFORMANCE_ENABLED) {
            return optimizer?.let {
                ScanIntervals(it.idleScanIntervalMs, it.overlayScanIntervalMs, it.noCardScanIntervalMs)
            }
        }
        return try {
            getAdaptiveParams()?.let {
                ScanIntervals(
                    it.effectiveIdleScanIntervalMs(),
                    it.overlayScanIntervalMs,
                    it.effectiveNoCardScanIntervalMs()
                )
            } ?: optimizer?.let {
                ScanIntervals(it.idleScanIntervalMs, it.overlayScanIntervalMs, it.noCardScanIntervalMs)
            }
        } catch (e: Exception) {
            Log.w(TAG, "getEffectiveScanIntervals adaptive fallback", e)
            optimizer?.let {
                ScanIntervals(it.idleScanIntervalMs, it.overlayScanIntervalMs, it.noCardScanIntervalMs)
            }
        }
    }

    /** Minimum gap between OCR runs when adaptive mode supplies a floor; null otherwise. */
    fun getEffectiveOcrMinIntervalMs(): Long? {
        if (!ADAPTIVE_PERFORMANCE_ENABLED) return null
        return try {
            getAdaptiveParams()?.effectiveOcrMinIntervalMs()
        } catch (e: Exception) {
            Log.w(TAG, "getEffectiveOcrMinIntervalMs adaptive fallback", e)
            null
        }
    }

    /** Skip ML Kit when accessibility already cached a complete fresh offer. */
    fun skipOcrWhenA11yFresh(): Boolean {
        if (!ADAPTIVE_PERFORMANCE_ENABLED) return false
        return try {
            getAdaptiveParams()?.skipOcrWhenA11yFresh ?: false
        } catch (e: Exception) {
            Log.w(TAG, "skipOcrWhenA11yFresh adaptive fallback", e)
            false
        }
    }

    /** Engine eager-detection flag; session heuristics may also enable eager parsing. */
    fun eagerDetectionEnabled(): Boolean {
        if (!ADAPTIVE_PERFORMANCE_ENABLED) return false
        return try {
            getAdaptiveParams()?.eagerDetectionEnabled ?: false
        } catch (e: Exception) {
            Log.w(TAG, "eagerDetectionEnabled adaptive fallback", e)
            false
        }
    }

    /** Thread priority for OCR and accessibility worker threads. */
    fun threadPriority(): Int {
        return try {
            if (ADAPTIVE_PERFORMANCE_ENABLED) {
                getAdaptiveParams()?.threadPriority ?: Process.THREAD_PRIORITY_DEFAULT
            } else {
                Process.THREAD_PRIORITY_DEFAULT
            }
        } catch (e: Exception) {
            Log.w(TAG, "threadPriority adaptive fallback", e)
            Process.THREAD_PRIORITY_DEFAULT
        }
    }

    fun refreshAdaptiveParams(context: Context? = null) {
        if (!ADAPTIVE_PERFORMANCE_ENABLED) return
        val perf = profile ?: return
        try {
            val device = resolveDeviceProfile(context) ?: return
            val effectiveProfile = perf.copy(tier = PerformanceOptimizer.getCurrentTier())
            if (AdaptivePerformanceEngine.current() == null) {
                AdaptivePerformanceEngine.build(effectiveProfile, device)
            } else {
                AdaptivePerformanceEngine.refresh(effectiveProfile, device, preserveRuntimeNudge = true)
            }
            AdaptiveParamsApplicator.applyFromManager()
        } catch (e: Exception) {
            Log.w(TAG, "refreshAdaptiveParams failed — Optimizer fallback only", e)
        }
    }

    private fun initAdaptiveEngine(context: Context, perf: PerformanceProfile) {
        if (!ADAPTIVE_PERFORMANCE_ENABLED) return
        try {
            val device = resolveDeviceProfile(context) ?: return
            val effectiveProfile = perf.copy(tier = PerformanceOptimizer.getCurrentTier())
            AdaptivePerformanceEngine.build(effectiveProfile, device)
            AdaptiveParamsApplicator.applyFromManager()
        } catch (e: Exception) {
            Log.w(TAG, "Adaptive engine init failed — Optimizer fallback only", e)
        }
    }

    private fun resolveDeviceProfile(context: Context?): DeviceProfile? =
        ProfileManager.getProfile()
            ?: context?.let { ctx ->
                ScreenMetrics.toDeviceProfile(ScreenMetrics.collect(ctx.applicationContext))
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
        AdaptiveParamsApplicator.resetForTests()
    }
}
