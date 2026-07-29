package com.example.tripvalue.performance

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.example.tripvalue.device.DeviceProfile
import com.example.tripvalue.device.ProfileManager
import com.example.tripvalue.device.ScreenMetrics
import kotlin.system.measureTimeMillis

/**
 * Lightweight first-start hardware probe and micro-benchmark.
 * Uses ActivityManager, Runtime, Build, display metrics — never model name.
 */
object PerformanceAnalyzer {
    private const val TAG = "TripValuePerfBench"

    private const val RAM_LOW_MB = 3072
    private const val RAM_MEDIUM_MAX_MB = 6144
    private const val RAM_HIGH_MAX_MB = 8192
    private const val BENCHMARK_SLOW_SCORE = 40
    private const val BENCHMARK_FLAGSHIP_SCORE = 120
    private const val LOW_DENSITY_DPI = 320
    private const val FLAGSHIP_SHORT_SIDE_PX = 1080

    data class RawMetrics(
        val cpuArch: String,
        val cpuCores: Int,
        val availRamMb: Int,
        val totalRamMb: Int,
        val gpuInfo: String?,
        val benchmarkScore: Int
    )

    fun analyze(context: Context): PerformanceProfile {
        val appContext = context.applicationContext
        val deviceProfile = ProfileManager.getProfile()
            ?: ScreenMetrics.toDeviceProfile(ScreenMetrics.collect(appContext))

        val raw = collectRawMetrics(appContext)
        val tier = classifyTier(raw, deviceProfile)
        val profile = PerformanceProfile.fromDeviceProfile(
            device = deviceProfile,
            cpuArch = raw.cpuArch,
            cpuCores = raw.cpuCores,
            availRamMb = raw.availRamMb,
            totalRamMb = raw.totalRamMb,
            gpuInfo = raw.gpuInfo,
            benchmarkScore = raw.benchmarkScore,
            tier = tier
        )
        Log.d(TAG, "Performance analyzed ${profile.logSummary()}")
        return profile
    }

    fun collectRawMetrics(context: Context): RawMetrics {
        val memInfo = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .getMemoryInfo(memInfo)

        val totalRamMb = (memInfo.totalMem / (1024 * 1024)).toInt()
        val availRamMb = (memInfo.availMem / (1024 * 1024)).toInt()
        val cpuCores = Runtime.getRuntime().availableProcessors()
        val cpuArch = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        val gpuInfo = readGpuInfo()
        val benchmarkScore = runMicroBenchmark()

        Log.d(
            TAG,
            "Raw metrics cores=$cpuCores totalRamMb=$totalRamMb availRamMb=$availRamMb " +
                "arch=$cpuArch benchmark=$benchmarkScore gpu=${gpuInfo ?: "none"}"
        )
        return RawMetrics(
            cpuArch = cpuArch,
            cpuCores = cpuCores,
            availRamMb = availRamMb,
            totalRamMb = totalRamMb,
            gpuInfo = gpuInfo,
            benchmarkScore = benchmarkScore
        )
    }

    internal fun classifyTier(raw: RawMetrics, device: DeviceProfile): PerformanceTier {
        val shortSide = minOf(device.widthPx, device.heightPx)
        val highResolution = shortSide >= FLAGSHIP_SHORT_SIDE_PX

        if (
            raw.totalRamMb > RAM_HIGH_MAX_MB &&
            raw.benchmarkScore >= BENCHMARK_FLAGSHIP_SCORE &&
            highResolution
        ) {
            return PerformanceTier.FLAGSHIP
        }

        if (raw.totalRamMb in RAM_MEDIUM_MAX_MB..RAM_HIGH_MAX_MB && raw.cpuCores >= 8) {
            return PerformanceTier.HIGH
        }

        val densityLow = device.densityDpi < LOW_DENSITY_DPI
        if (
            raw.totalRamMb < RAM_LOW_MB ||
            (raw.cpuCores <= 4 && densityLow) ||
            raw.benchmarkScore < BENCHMARK_SLOW_SCORE
        ) {
            return PerformanceTier.LOW
        }

        if (raw.totalRamMb in RAM_LOW_MB until RAM_MEDIUM_MAX_MB && raw.cpuCores in 4..8) {
            return PerformanceTier.MEDIUM
        }

        return when {
            raw.cpuCores >= 8 && raw.totalRamMb >= RAM_MEDIUM_MAX_MB -> PerformanceTier.HIGH
            raw.totalRamMb >= RAM_HIGH_MAX_MB -> PerformanceTier.HIGH
            else -> PerformanceTier.MEDIUM
        }
    }

    /** Simple CPU timing benchmark; higher score = faster device. */
    internal fun runMicroBenchmark(): Int {
        val elapsedMs = measureTimeMillis {
            var acc = 0L
            val data = IntArray(20_000) { it }
            repeat(3) {
                data.sort()
                for (i in data.indices step 7) {
                    acc += (data[i].toLong() * data[i]) % 9973L
                }
            }
            if (acc == Long.MIN_VALUE) Log.d(TAG, "benchmark guard")
        }
        return (5000 / elapsedMs.coerceAtLeast(1L)).toInt().coerceIn(1, 500)
    }

    private fun readGpuInfo(): String? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Build.HARDWARE.takeIf { it.isNotBlank() }
        } else {
            null
        }
    }
}
