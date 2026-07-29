package com.example.tripvalue.performance

import android.app.ActivityManager
import android.content.Context
import android.util.Log

/**
 * Detects low available RAM and signals cache-clear opportunities.
 */
object MemoryMonitor {
    private const val TAG = "TripValuePerfOpt"
    private const val LOW_AVAIL_RAM_MB = 512
    private const val CRITICAL_AVAIL_RAM_MB = 256

    @Volatile
    private var lastLowRamSignalMs = 0L

    private const val SIGNAL_DEBOUNCE_MS = 30_000L

    fun check(context: Context): MemoryStatus {
        val memInfo = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .getMemoryInfo(memInfo)

        val availMb = (memInfo.availMem / (1024 * 1024)).toInt()
        val status = when {
            memInfo.lowMemory || availMb < CRITICAL_AVAIL_RAM_MB -> MemoryStatus.CRITICAL
            availMb < LOW_AVAIL_RAM_MB -> MemoryStatus.LOW
            else -> MemoryStatus.NORMAL
        }

        if (status != MemoryStatus.NORMAL) {
            val now = System.currentTimeMillis()
            if (now - lastLowRamSignalMs >= SIGNAL_DEBOUNCE_MS) {
                lastLowRamSignalMs = now
                Log.w(TAG, "MemoryMonitor status=$status availMb=$availMb lowMemory=${memInfo.lowMemory}")
            }
        }
        return status
    }

    fun shouldClearCaches(context: Context): Boolean =
        check(context) == MemoryStatus.CRITICAL

    enum class MemoryStatus {
        NORMAL,
        LOW,
        CRITICAL
    }

    internal fun resetForTests() {
        lastLowRamSignalMs = 0L
    }
}
