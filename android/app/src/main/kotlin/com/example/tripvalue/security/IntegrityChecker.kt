package com.example.tripvalue.security

import com.example.tripvalue.BuildConfig
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Locale

/**
 * Shared lightweight integrity heuristics used by [SecurityDiagnostics] and [SecurityGuard].
 * All methods are side-effect free and safe to call from a background thread.
 */
object IntegrityChecker {
    const val EXPECTED_PACKAGE = "io.flutter.tripvalue"

    private val FRIDA_PORTS = intArrayOf(27042, 27043, 27044)
    private val FRIDA_PATHS = listOf(
        "/data/local/tmp/frida-server",
        "/data/local/tmp/re.frida.server",
        "/sdcard/frida-server",
    )
    private val MAGISK_PATHS = listOf(
        "/sbin/.magisk",
        "/sbin/.core/mirror",
        "/data/adb/magisk",
        "/cache/.disable_magisk",
        "/dev/.magisk.unblock",
    )
    private val MAGISK_PACKAGES = listOf(
        "com.topjohnwu.magisk",
        "io.github.huskydg.magisk",
    )
    private val ROOT_SU_PATHS = listOf(
        "/system/app/Superuser.apk",
        "/system/xbin/su",
        "/system/bin/su",
        "/sbin/su",
        "/data/local/xbin/su",
        "/data/local/bin/su",
        "/su/bin/su",
    )
    private val HOOK_FRAMEWORK_PATHS = listOf(
        "/system/framework/XposedBridge.jar",
        "/system/lib/libsubstrate.so",
        "/system/lib/libsubstrate-dvm.so",
        "/system/lib64/libsubstrate.so",
        "/data/data/de.robv.android.xposed.installer",
    )
    private val HOOK_PACKAGES = listOf(
        "de.robv.android.xposed.installer",
        "org.meowcat.edxposed.manager",
        "io.github.lsposed.manager",
        "com.saurik.substrate",
    )

    data class SignatureInfo(
        val status: String,
        val sha256Colon: String?,
        val sha256Hex: String?,
    )

    data class IntegrityResult(
        val packageName: String,
        val expectedPackage: Boolean,
        val debugBuild: Boolean,
        val signature: SignatureInfo,
        val integrityIssues: List<String>,
        val installerPackage: String?,
        val sideloaded: Boolean,
        val rootDetected: Boolean,
        val emulatorDetected: Boolean,
        val fridaDetected: Boolean,
        val magiskDetected: Boolean,
        val hookingDetected: Boolean,
        val releaseSignatureMismatch: Boolean,
    ) {
        val hasThreat: Boolean
            get() = rootDetected ||
                emulatorDetected ||
                fridaDetected ||
                magiskDetected ||
                hookingDetected ||
                releaseSignatureMismatch ||
                integrityIssues.isNotEmpty()
    }

    fun evaluate(context: Context, expectedSignatureSha256: String): IntegrityResult {
        val pm = context.packageManager
        val packageName = context.packageName
        val appInfo = pm.getApplicationInfo(packageName, 0)
        val debugBuild = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val signature = readSignature(pm, packageName, debugBuild)
        val installer = readInstallerPackage(pm, packageName)
        val sideloaded = isSideloaded(installer)

        val integrityIssues = mutableListOf<String>()
        if (packageName != EXPECTED_PACKAGE) {
            integrityIssues.add("Unexpected package name")
        }
        if (debugBuild && !BuildConfig.DEBUG) {
            integrityIssues.add("Debuggable release build")
        }
        if (signature.status.startsWith("Missing") || signature.status.startsWith("Unknown")) {
            integrityIssues.add("Signature unreadable")
        }
        if (signature.status.startsWith("Debug/test")) {
            integrityIssues.add("Non-production signing key")
        }
        if (sideloaded) {
            integrityIssues.add("Unknown or sideload installer")
        }

        val releaseSignatureMismatch = verifyReleaseSignature(
            debugBuild = debugBuild,
            actualSha256Hex = signature.sha256Hex,
            expectedSha256 = expectedSignatureSha256,
        )
        if (releaseSignatureMismatch) {
            integrityIssues.add("Release signature mismatch")
        }

        return IntegrityResult(
            packageName = packageName,
            expectedPackage = packageName == EXPECTED_PACKAGE,
            debugBuild = debugBuild,
            signature = signature,
            integrityIssues = integrityIssues,
            installerPackage = installer,
            sideloaded = sideloaded,
            rootDetected = detectRoot(),
            emulatorDetected = detectEmulator(),
            fridaDetected = detectFrida(),
            magiskDetected = detectMagisk(context),
            hookingDetected = detectHooking(context),
            releaseSignatureMismatch = releaseSignatureMismatch,
        )
    }

    fun readSignature(pm: PackageManager, packageName: String, debugBuild: Boolean): SignatureInfo {
        return try {
            val packageInfo = pm.getPackageInfo(
                packageName,
                PackageManager.GET_SIGNING_CERTIFICATES,
            )
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                packageInfo.signatures
            }
            if (signatures.isNullOrEmpty()) {
                SignatureInfo("Missing", null, null)
            } else {
                val digest = MessageDigest.getInstance("SHA-256")
                val bytes = digest.digest(signatures[0].toByteArray())
                val colon = bytes.joinToString(":") { byte -> "%02X".format(Locale.US, byte) }
                val hex = bytes.joinToString("") { byte -> "%02X".format(Locale.US, byte) }
                val label = when {
                    debugBuild -> "Debug/test signing"
                    Build.TAGS.orEmpty().contains("test-keys") -> "Debug/test signing"
                    else -> "Signed"
                }
                SignatureInfo("$label (SHA-256: ${colon.take(47)}…)", colon, hex)
            }
        } catch (_: Exception) {
            SignatureInfo("Unknown", null, null)
        }
    }

    fun verifyReleaseSignature(
        debugBuild: Boolean,
        actualSha256Hex: String?,
        expectedSha256: String,
    ): Boolean {
        if (BuildConfig.DEBUG || debugBuild) return false
        val expected = normalizeSha256(expectedSha256)
        if (expected.isBlank() || expected == "PLACEHOLDER_RELEASE_CERT_SHA256") return false
        val actual = normalizeSha256(actualSha256Hex.orEmpty())
        if (actual.isBlank()) return true
        return actual != expected
    }

    fun normalizeSha256(value: String): String =
        value.uppercase(Locale.US).replace(":", "").replace(" ", "").trim()

    fun readInstallerPackage(pm: PackageManager, packageName: String): String? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(packageName)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun isSideloaded(installer: String?): Boolean {
        if (installer.isNullOrBlank()) return true
        val trusted = setOf(
            "com.android.vending",
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.samsung.android.packageinstaller",
            "com.huawei.appmarket",
            "com.xiaomi.mipicks",
        )
        return installer !in trusted
    }

    fun detectRoot(): Boolean {
        if (Build.TAGS.orEmpty().contains("test-keys")) return true
        if (ROOT_SU_PATHS.any { File(it).exists() }) return true
        return try {
            Runtime.getRuntime().exec(arrayOf("/system/xbin/which", "su"))
                .inputStream.bufferedReader()
                .readLine()
                .orEmpty()
                .isNotBlank()
        } catch (_: Exception) {
            false
        }
    }

    fun detectEmulator(): Boolean {
        val fingerprint = Build.FINGERPRINT.orEmpty().lowercase(Locale.US)
        val model = Build.MODEL.orEmpty().lowercase(Locale.US)
        val manufacturer = Build.MANUFACTURER.orEmpty().lowercase(Locale.US)
        val brand = Build.BRAND.orEmpty().lowercase(Locale.US)
        val device = Build.DEVICE.orEmpty().lowercase(Locale.US)
        val product = Build.PRODUCT.orEmpty().lowercase(Locale.US)
        val hardware = Build.HARDWARE.orEmpty().lowercase(Locale.US)

        if (fingerprint.startsWith("generic") ||
            fingerprint.contains("emulator") ||
            fingerprint.contains("sdk_gphone") ||
            fingerprint.contains("vbox") ||
            fingerprint.contains("test-keys")
        ) {
            return true
        }
        if (model.contains("emulator") ||
            model.contains("android sdk built for x86") ||
            model.contains("sdk_gphone") ||
            model.contains("google_sdk")
        ) {
            return true
        }
        if (manufacturer.contains("genymotion") || brand.startsWith("generic")) return true
        if (device.contains("generic") || product.contains("sdk") || product.contains("emulator")) {
            return true
        }
        if (hardware.contains("goldfish") || hardware.contains("ranchu")) return true
        return false
    }

    fun detectFrida(): Boolean {
        if (FRIDA_PATHS.any { File(it).exists() }) return true
        return FRIDA_PORTS.any { port ->
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 150)
                    true
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    fun detectMagisk(context: Context): Boolean {
        if (MAGISK_PATHS.any { File(it).exists() }) return true
        val pm = context.packageManager
        return MAGISK_PACKAGES.any { pkg ->
            try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
    }

    fun detectHooking(context: Context): Boolean {
        if (HOOK_FRAMEWORK_PATHS.any { File(it).exists() }) return true
        val pm = context.packageManager
        return HOOK_PACKAGES.any { pkg ->
            try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
    }
}
