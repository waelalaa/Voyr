package com.example.tripvalue.security

import android.content.Context
import com.example.tripvalue.BuildConfig

/**
 * APK integrity facade — delegates to [IntegrityChecker] and exposes a compact verdict.
 */
object AppIntegrityChecker {
    data class Verdict(
        val ok: Boolean,
        val summary: String,
        val result: IntegrityChecker.IntegrityResult,
    )

    fun check(context: Context): Verdict {
        val result = IntegrityChecker.evaluate(
            context.applicationContext,
            BuildConfig.EXPECTED_SIGNATURE_SHA256,
        )
        val summary = buildSummary(result)
        val ok = !result.hasThreat
        return Verdict(ok = ok, summary = summary, result = result)
    }

    private fun buildSummary(result: IntegrityChecker.IntegrityResult): String {
        if (result.integrityIssues.isEmpty() &&
            !result.rootDetected &&
            !result.fridaDetected &&
            !result.magiskDetected &&
            !result.hookingDetected &&
            !result.releaseSignatureMismatch
        ) {
            return "OK"
        }
        return buildList {
            addAll(result.integrityIssues)
            if (result.rootDetected) add("Root")
            if (result.fridaDetected) add("Frida")
            if (result.magiskDetected) add("Magisk")
            if (result.hookingDetected) add("Hook framework")
            if (result.releaseSignatureMismatch) add("Signature mismatch")
        }.joinToString("; ")
    }
}
