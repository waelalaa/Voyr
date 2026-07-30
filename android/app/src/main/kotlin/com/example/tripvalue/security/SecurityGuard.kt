package com.example.tripvalue.security

import android.content.Context
import android.util.Log
import com.example.tripvalue.AcceptanceDiagnostics
import com.example.tripvalue.BuildConfig
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Background security monitor. Never blocks UI, accessibility, or ride detection.
 * On threat: log, optional degraded-mode flag, diagnostics report — no crash/block.
 */
object SecurityGuard {
    private const val TAG = "TripValueSecurity"
    private const val PREFS_NAME = "TripValueSecurityGuard"
    private const val KEY_DEGRADED = "degraded_mode"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_LAST_SUMMARY = "last_summary"
    private const val INITIAL_DELAY_MS = 3_000L
    private const val PERIODIC_INTERVAL_MINUTES = 30L

    private val initialized = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "TripValue-SecurityGuard").apply { isDaemon = true }
    }

    data class Status(
        val degradedMode: Boolean,
        val lastCheckMs: Long,
        val lastSummary: String,
    )

    @JvmStatic
    fun initialize(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        SecurityLog.d(TAG, "SecurityGuard scheduling initial check")
        executor.schedule(
            { runCheck(appContext, trigger = "startup") },
            INITIAL_DELAY_MS,
            TimeUnit.MILLISECONDS,
        )
        executor.scheduleAtFixedRate(
            { runCheck(appContext, trigger = "periodic") },
            PERIODIC_INTERVAL_MINUTES,
            PERIODIC_INTERVAL_MINUTES,
            TimeUnit.MINUTES,
        )
    }

    fun status(context: Context): Status {
        val prefs = prefs(context)
        return Status(
            degradedMode = prefs.getBoolean(KEY_DEGRADED, false),
            lastCheckMs = prefs.getLong(KEY_LAST_CHECK_MS, 0L),
            lastSummary = prefs.getString(KEY_LAST_SUMMARY, "Not checked").orEmpty(),
        )
    }

    fun isDegradedMode(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DEGRADED, false)

    /** Test hook — runs one check synchronously on the caller thread. */
    internal fun runCheckForTests(context: Context, trigger: String = "test"): AppIntegrityChecker.Verdict {
        return runCheck(context.applicationContext, trigger)
    }

    private fun runCheck(context: Context, trigger: String): AppIntegrityChecker.Verdict {
        return try {
            val verdict = AppIntegrityChecker.check(context)
            val summary = verdict.summary
            val degraded = verdict.result.hasThreat

            prefs(context).edit()
                .putBoolean(KEY_DEGRADED, degraded)
                .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                .putString(KEY_LAST_SUMMARY, summary)
                .apply()

            if (degraded) {
                Log.w(TAG, "Security alert ($trigger): $summary")
                AcceptanceDiagnostics.append(
                    context,
                    "SECURITY_ALERT",
                    "$trigger | $summary",
                )
            } else {
                SecurityLog.d(TAG, "Security check OK ($trigger)")
            }

            if (BuildConfig.DEBUG) {
                AcceptanceDiagnostics.append(
                    context,
                    "SECURITY_CHECK",
                    "$trigger | $summary | degraded=$degraded",
                )
            }

            verdict
        } catch (error: Exception) {
            Log.e(TAG, "Security check failed ($trigger)", error)
            AppIntegrityChecker.Verdict(
                ok = false,
                summary = "Check error: ${error.message}",
                result = IntegrityChecker.evaluate(context, BuildConfig.EXPECTED_SIGNATURE_SHA256),
            )
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}

/** Debug-only logging helper for security module. */
internal object SecurityLog {
    fun d(tag: String, message: String) {
        if (BuildConfig.DEBUG) {
            Log.d(tag, message)
        }
    }
}
