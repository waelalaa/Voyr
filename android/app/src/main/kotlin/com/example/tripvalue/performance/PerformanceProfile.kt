package com.example.tripvalue.performance

import com.example.tripvalue.device.DeviceProfile
import com.example.tripvalue.device.ScreenCategory

enum class PerformanceTier {
    LOW,
    MEDIUM,
    HIGH,
    FLAGSHIP
}

/**
 * Hardware-derived performance snapshot. Classification uses RAM, cores, density,
 * benchmark score, and resolution — never device model names.
 */
data class PerformanceProfile(
    val tier: PerformanceTier,
    val cpuArch: String,
    val cpuCores: Int,
    val availRamMb: Int,
    val totalRamMb: Int,
    val androidVersion: Int,
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int,
    val screenCategory: ScreenCategory,
    val gpuInfo: String?,
    val benchmarkScore: Int,
    val analyzedAtMs: Long = System.currentTimeMillis()
) {
    fun cacheFingerprint(): String =
        "av=$androidVersion|ram=$totalRamMb|${widthPx}x${heightPx}|dpi=$densityDpi"

    fun logSummary(): String =
        "tier=$tier cores=$cpuCores totalRamMb=$totalRamMb availRamMb=$availRamMb " +
            "benchmark=$benchmarkScore ${widthPx}x${heightPx} dpi=$densityDpi " +
            "category=$screenCategory arch=$cpuArch gpu=${gpuInfo ?: "none"}"

    companion object {
        fun fromDeviceProfile(
            device: DeviceProfile,
            cpuArch: String,
            cpuCores: Int,
            availRamMb: Int,
            totalRamMb: Int,
            gpuInfo: String?,
            benchmarkScore: Int,
            tier: PerformanceTier
        ): PerformanceProfile = PerformanceProfile(
            tier = tier,
            cpuArch = cpuArch,
            cpuCores = cpuCores,
            availRamMb = availRamMb,
            totalRamMb = totalRamMb,
            androidVersion = device.androidVersion,
            widthPx = device.widthPx,
            heightPx = device.heightPx,
            densityDpi = device.densityDpi,
            screenCategory = device.screenCategory,
            gpuInfo = gpuInfo,
            benchmarkScore = benchmarkScore
        )
    }
}
