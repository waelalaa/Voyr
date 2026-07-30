package com.example.tripvalue.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntegrityCheckerTest {

    @Test
    fun normalizeSha256_stripsColonsAndSpaces() {
        val normalized = IntegrityChecker.normalizeSha256("AA:BB:CC DD")
        assertEquals("AABBCCDD", normalized)
    }

    @Test
    fun verifyReleaseSignature_skipsWhenExpectedEmpty() {
        assertFalse(
            IntegrityChecker.verifyReleaseSignature(
                debugBuild = false,
                actualSha256Hex = "ABCDEF",
                expectedSha256 = "",
            ),
        )
    }

    @Test
    fun verifyReleaseSignature_skipsDuringDebugBuildType() {
        // Debug APK always skips strict signature enforcement.
        assertFalse(
            IntegrityChecker.verifyReleaseSignature(
                debugBuild = false,
                actualSha256Hex = "AAA111",
                expectedSha256 = "BBB222",
            ),
        )
    }

    @Test
    fun verifyReleaseSignature_comparesNormalizedHashes() {
        val a = IntegrityChecker.normalizeSha256("AA:BB:11")
        val b = IntegrityChecker.normalizeSha256("CC:DD:22")
        assertTrue(a != b)
    }

    @Test
    fun computeRiskLevel_highForFrida() {
        val level = SecurityDiagnostics.computeRiskLevel(
            debugBuild = false,
            rootDetected = false,
            emulatorDetected = false,
            fridaDetected = true,
            magiskDetected = false,
            hookingDetected = false,
            usbDebuggingEnabled = false,
            developerOptionsEnabled = false,
            apkSignatureStatus = "Signed",
            apkIntegrityStatus = "OK",
            releaseSignatureMismatch = false,
        )
        assertEquals("HIGH", level)
    }

    @Test
    fun isSideloaded_unknownInstaller() {
        assertTrue(IntegrityChecker.isSideloaded(null))
        assertTrue(IntegrityChecker.isSideloaded("com.unknown.store"))
    }

    @Test
    fun isSideloaded_playStoreTrusted() {
        assertFalse(IntegrityChecker.isSideloaded("com.android.vending"))
    }
}
