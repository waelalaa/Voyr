package com.example.tripvalue.security

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.example.tripvalue.MyAccessibilityService

/**
 * Read-only security posture checks for the Diagnostics screen.
 * Never blocks app behavior — report only.
 */
object SecurityDiagnostics {
    data class Snapshot(
        val apkSignatureStatus: String,
        val apkIntegrityStatus: String,
        val packageName: String,
        val appVersion: String,
        val versionCode: Long,
        val debugBuild: Boolean,
        val rootDetected: Boolean,
        val emulatorDetected: Boolean,
        val fridaDetected: Boolean,
        val magiskDetected: Boolean,
        val hookingDetected: Boolean,
        val installerPackage: String,
        val securityGuardDegraded: Boolean,
        val securityGuardSummary: String,
        val usbDebuggingEnabled: Boolean,
        val developerOptionsEnabled: Boolean,
        val accessibilityEnabled: Boolean,
        val notificationPermissionGranted: String,
        val batteryOptimizationIgnored: String,
        val overlayPermissionGranted: Boolean,
        val sslPinningStatus: String,
        val licenseStatus: String,
        val riskLevel: String?,
    )

    fun collect(context: Context): String = formatReport(buildSnapshot(context))

    fun buildSnapshot(context: Context): Snapshot {
        val pm = context.packageManager
        val packageName = context.packageName
        val packageInfo = pm.getPackageInfo(
            packageName,
            PackageManager.GET_SIGNING_CERTIFICATES,
        )
        val integrity = IntegrityChecker.evaluate(
            context,
            com.example.tripvalue.BuildConfig.EXPECTED_SIGNATURE_SHA256,
        )
        val guardStatus = SecurityGuard.status(context)

        val usbDebugging = readGlobalSetting(context, Settings.Global.ADB_ENABLED) == 1
        val developerOptions =
            readGlobalSetting(context, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED) == 1
        val accessibilityEnabled = isTripValueAccessibilityEnabled(context)
        val notificationStatus = readNotificationPermission(context)
        val batteryStatus = readBatteryOptimization(context)
        val overlayGranted = readOverlayPermission(context)

        val signatureStatus = integrity.signature.status
        val integrityStatus = if (integrity.integrityIssues.isEmpty()) {
            "OK"
        } else {
            integrity.integrityIssues.joinToString("; ")
        }

        val riskLevel = computeRiskLevel(
            debugBuild = integrity.debugBuild,
            rootDetected = integrity.rootDetected,
            emulatorDetected = integrity.emulatorDetected,
            fridaDetected = integrity.fridaDetected,
            magiskDetected = integrity.magiskDetected,
            hookingDetected = integrity.hookingDetected,
            usbDebuggingEnabled = usbDebugging,
            developerOptionsEnabled = developerOptions,
            apkSignatureStatus = signatureStatus,
            apkIntegrityStatus = integrityStatus,
            releaseSignatureMismatch = integrity.releaseSignatureMismatch,
        )

        return Snapshot(
            apkSignatureStatus = signatureStatus,
            apkIntegrityStatus = integrityStatus,
            packageName = packageName,
            appVersion = packageInfo.versionName.orEmpty(),
            versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            },
            debugBuild = integrity.debugBuild,
            rootDetected = integrity.rootDetected,
            emulatorDetected = integrity.emulatorDetected,
            fridaDetected = integrity.fridaDetected,
            magiskDetected = integrity.magiskDetected,
            hookingDetected = integrity.hookingDetected,
            installerPackage = integrity.installerPackage.orEmpty().ifBlank { "unknown" },
            securityGuardDegraded = guardStatus.degradedMode,
            securityGuardSummary = guardStatus.lastSummary,
            usbDebuggingEnabled = usbDebugging,
            developerOptionsEnabled = developerOptions,
            accessibilityEnabled = accessibilityEnabled,
            notificationPermissionGranted = notificationStatus,
            batteryOptimizationIgnored = batteryStatus,
            overlayPermissionGranted = overlayGranted,
            sslPinningStatus = "Not implemented",
            licenseStatus = "Not implemented",
            riskLevel = riskLevel,
        )
    }

    private fun formatReport(snapshot: Snapshot): String = buildString {
        appendLine("===== Security Diagnostics =====")
        appendLine("APK Signature Status: ${snapshot.apkSignatureStatus}")
        appendLine("APK Integrity Status: ${snapshot.apkIntegrityStatus}")
        appendLine("Package Name: ${snapshot.packageName}")
        appendLine("App Version: ${snapshot.appVersion}")
        appendLine("Version Code: ${snapshot.versionCode}")
        appendLine("Debug Build: ${yesNo(snapshot.debugBuild)}")
        appendLine("Installer Package: ${snapshot.installerPackage}")
        appendLine("Root Detection: ${detected(snapshot.rootDetected)}")
        appendLine("Emulator Detection: ${detected(snapshot.emulatorDetected)}")
        appendLine("Frida Detection: ${detected(snapshot.fridaDetected)}")
        appendLine("Magisk Detection: ${detected(snapshot.magiskDetected)}")
        appendLine("Hooking Detection: ${detected(snapshot.hookingDetected)}")
        appendLine("Security Guard Degraded: ${yesNo(snapshot.securityGuardDegraded)}")
        appendLine("Security Guard Summary: ${snapshot.securityGuardSummary}")
        appendLine("USB Debugging Status: ${enabled(snapshot.usbDebuggingEnabled)}")
        appendLine("Developer Options Status: ${enabled(snapshot.developerOptionsEnabled)}")
        appendLine("Accessibility Service Status: ${enabled(snapshot.accessibilityEnabled)}")
        appendLine("Notification Permission Status: ${snapshot.notificationPermissionGranted}")
        appendLine("Battery Optimization Status: ${snapshot.batteryOptimizationIgnored}")
        appendLine("Overlay Permission Status: ${granted(snapshot.overlayPermissionGranted)}")
        appendLine("SSL Pinning Status: ${snapshot.sslPinningStatus}")
        appendLine("License Status: ${snapshot.licenseStatus}")
        snapshot.riskLevel?.let { appendLine("Risk Level: $it") }
    }.trimEnd()

    private fun readGlobalSetting(context: Context, key: String): Int {
        return try {
            Settings.Global.getInt(context.contentResolver, key, 0)
        } catch (_: Exception) {
            0
        }
    }

    private fun isTripValueAccessibilityEnabled(context: Context): Boolean {
        val manager =
            context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        return manager
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { service ->
                service.resolveInfo.serviceInfo.packageName == context.packageName &&
                    service.resolveInfo.serviceInfo.name ==
                    MyAccessibilityService::class.java.name
            }
    }

    private fun readNotificationPermission(context: Context): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) "Granted" else "Denied"
        } else {
            "Not required (API < 33)"
        }
    }

    private fun readBatteryOptimization(context: Context): String {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return if (pm.isIgnoringBatteryOptimizations(context.packageName)) {
            "Ignored (unrestricted)"
        } else {
            "Restricted"
        }
    }

    private fun readOverlayPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    internal fun computeRiskLevel(
        debugBuild: Boolean,
        rootDetected: Boolean,
        emulatorDetected: Boolean,
        fridaDetected: Boolean,
        magiskDetected: Boolean,
        hookingDetected: Boolean,
        usbDebuggingEnabled: Boolean,
        developerOptionsEnabled: Boolean,
        apkSignatureStatus: String,
        apkIntegrityStatus: String,
        releaseSignatureMismatch: Boolean,
    ): String? {
        var level: String? = null

        fun bump(newLevel: String) {
            level = when {
                level == null -> newLevel
                level == "HIGH" || newLevel == "HIGH" -> "HIGH"
                level == "MEDIUM" || newLevel == "MEDIUM" -> "MEDIUM"
                else -> "LOW"
            }
        }

        if (rootDetected || fridaDetected || magiskDetected || hookingDetected) bump("HIGH")
        if (releaseSignatureMismatch ||
            apkSignatureStatus.startsWith("Missing") ||
            apkSignatureStatus.startsWith("Unknown") ||
            apkIntegrityStatus.contains("Unexpected package")
        ) {
            bump("HIGH")
        }
        if (debugBuild || emulatorDetected || usbDebuggingEnabled) bump("MEDIUM")
        if (developerOptionsEnabled ||
            apkIntegrityStatus.contains("Non-production") ||
            apkIntegrityStatus.contains("Debuggable") ||
            apkIntegrityStatus.contains("sideload")
        ) {
            bump("LOW")
        }

        return level
    }

    private fun yesNo(value: Boolean) = if (value) "Yes" else "No"
    private fun detected(value: Boolean) = if (value) "Detected" else "Not detected"
    private fun enabled(value: Boolean) = if (value) "Enabled" else "Disabled"
    private fun granted(value: Boolean) = if (value) "Granted" else "Denied"
}
