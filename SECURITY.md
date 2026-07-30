# TripValue Security Hardening

This document describes Android-side protections added for reverse-engineering resistance, tampering detection, and runtime instrumentation awareness. All checks are **non-blocking**: they log, report via diagnostics, and may set an optional degraded-mode flag — they never crash the app or interrupt Uber ride detection.

## Release build hardening

| Setting | Location | Value |
|---------|----------|-------|
| R8 minify | `android/app/build.gradle.kts` | `isMinifyEnabled = true` (release) |
| Resource shrink | `android/app/build.gradle.kts` | `isShrinkResources = true` (release) |
| Debuggable | release build type | `false` |
| ProGuard rules | `android/app/proguard-rules.pro` | Flutter, ML Kit, Tesseract, security keep rules |
| Verbose log strip | `proguard-rules.pro` | `Log.v`, `Log.d`, `Log.i` removed in release |
| Error/warn logs | preserved | `Log.w`, `Log.e` kept for crash diagnosis |

### Configure release signing certificate hash

Before shipping a production release, set `EXPECTED_SIGNATURE_SHA256` in `android/app/build.gradle.kts` under the `release` build type:

```kotlin
buildConfigField(
    "String",
    "EXPECTED_SIGNATURE_SHA256",
    "\"YOUR_RELEASE_CERT_SHA256_HEX\"",
)
```

Obtain the SHA-256 fingerprint from your release keystore:

```bash
keytool -list -v -keystore path/to/release.jks -alias your_alias
```

Copy the **SHA-256** value as uppercase hex **without colons** (e.g. `A1B2C3...`). The placeholder `PLACEHOLDER_RELEASE_CERT_SHA256` disables strict mismatch detection until replaced.

While `EXPECTED_SIGNATURE_SHA256` is empty or placeholder, signature mismatch is not flagged (debug builds always skip verification).

## Security module layout

```
android/app/src/main/kotlin/com/example/tripvalue/security/
├── IntegrityChecker.kt      # Shared heuristics (root, Frida, Magisk, hooking, signature)
├── AppIntegrityChecker.kt   # Facade returning OK / issue summary
├── SecurityGuard.kt         # Async background monitor + degraded-mode flag
├── SecurityDiagnostics.kt   # Read-only diagnostics screen report
└── KeystoreHelper.kt        # Android Keystore scaffold for future native secrets
```

## Runtime detections

All detections run on a **daemon background thread** (`TripValue-SecurityGuard`), not on the accessibility or OCR hot path.

| Detection | Method | Notes |
|-----------|--------|-------|
| APK signature | Compare SHA-256 to `BuildConfig.EXPECTED_SIGNATURE_SHA256` | Release only; skipped if expected hash unset |
| Package name | Must be `io.flutter.tripvalue` | Repackaging indicator |
| Debuggable release | `FLAG_DEBUGGABLE` when `BuildConfig.DEBUG == false` | Tampered manifest |
| Installer source | Play Store / OEM stores vs unknown sideload | Informational LOW risk |
| Root | `su` paths, `which su`, test-keys | Heuristic |
| Emulator | Build fingerprint, model, hardware (goldfish/ranchu) | Heuristic |
| Frida | Known paths + localhost ports 27042–27044 | 150 ms socket timeout each |
| Magisk | Paths + known package names | Heuristic |
| Hooking | Xposed / LSPosed / Substrate paths and packages | Heuristic |

### Async schedule

- **Initial check:** 3 seconds after `MainActivity.onCreate` (UI already visible).
- **Periodic check:** every 30 minutes on the same background executor.
- **Never** invoked from `MyAccessibilityService`, `OcrCaptureService`, or ride pipeline code.

### Response on detection

1. `Log.w("TripValueSecurity", …)` — always (release-safe).
2. `AcceptanceDiagnostics.append("SECURITY_ALERT", …)` — visible in diagnostics.
3. `SharedPreferences` flag `TripValueSecurityGuard.degraded_mode = true` — optional future use; **does not** alter ride logic today.
4. No dialog, crash, or service stop.

## Android Keystore scaffold

`KeystoreHelper` provides AES-GCM encryption via Android Keystore for future native secrets. **No migration was performed** — sensitive Supabase credentials live in Dart (`lib/core/config/supabase_config.dart`) and Flutter Secure Storage is recommended for session tokens on the Flutter side.

Use when adding Android-native secrets:

```kotlin
KeystoreHelper.putSecret(context, "my_key", "secret_value")
val value = KeystoreHelper.getSecret(context, "my_key")
```

## Diagnostics integration

- **Security screen:** `SecurityDiagnostics.collect()` — unchanged entry point from Flutter via `getAcceptanceDiagnostics`.
- **SecurityGuard status:** degraded flag and last summary included in diagnostics report.
- **AcceptanceDiagnostics:** security reports appended on diagnostics refresh; alerts on threat detection.

## Performance impact

| Phase | Typical cost | Frequency |
|-------|--------------|-----------|
| Startup check | < 50 ms (background) | Once, +3 s delay |
| Periodic check | < 50 ms | Every 30 min |
| Frida port probe | <= 450 ms worst case (3 x 150 ms) | Same as above |
| Accessibility / OCR | **0 ms** | Never on hot path |

R8 release builds may slightly improve startup vs debug due to smaller DEX; first release build takes longer to compile.

## What is NOT implemented

- SSL/certificate pinning (Supabase client — Dart layer)
- License / entitlement server attestation
- Play Integrity API / SafetyNet
- Native anti-debug ptrace checks
- Obfuscation of Dart/Flutter assets (Android Kotlin only)
- Automatic blocking of ride flow on any detection
- Migration of Flutter SharedPreferences to Keystore (not required today)

## Verification commands

```bash
# Debug unit tests (includes security + ScreenMetrics)
cd android && ./gradlew :app:testDebugUnitTest

# Release Kotlin compile
cd android && ./gradlew :app:compileReleaseKotlin

# Full release APK (requires signing config)
cd android && ./gradlew :app:assembleRelease
```

## Files changed (this hardening pass)

- `android/app/build.gradle.kts` — R8, shrinkResources, BuildConfig, debuggable
- `android/app/proguard-rules.pro` — new
- `android/app/src/main/kotlin/com/example/tripvalue/security/*.kt` — module
- `android/app/src/main/kotlin/com/example/tripvalue/MainActivity.kt` — SecurityGuard init
- `android/app/src/test/kotlin/.../ScreenMetricsTest.kt` — restored
- `android/app/src/test/kotlin/.../security/IntegrityCheckerTest.kt` — new
- `SECURITY.md` — this file
