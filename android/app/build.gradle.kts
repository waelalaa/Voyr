plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("dev.flutter.flutter-gradle-plugin")
}

android {
    namespace = "com.example.tripvalue"
    compileSdk = flutter.compileSdkVersion.toInt()
    ndkVersion = flutter.ndkVersion

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    defaultConfig {
        applicationId = "io.flutter.tripvalue"
        minSdk = flutter.minSdkVersion
        targetSdk = flutter.targetSdkVersion.toInt()
        versionCode = flutter.versionCode.toInt()
        versionName = flutter.versionName
        // Set to release keystore cert SHA-256 (hex, no colons) before shipping.
        // See SECURITY.md — keytool -list -v -keystore your-release.jks
        buildConfigField(
            "String",
            "EXPECTED_SIGNATURE_SHA256",
            "\"\"",
        )
    }

    buildTypes {
        debug {
            isDebuggable = true
            buildConfigField("String", "EXPECTED_SIGNATURE_SHA256", "\"\"")
        }
        release {
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Replace PLACEHOLDER with your release certificate SHA-256 (uppercase hex).
            buildConfigField(
                "String",
                "EXPECTED_SIGNATURE_SHA256",
                "\"PLACEHOLDER_RELEASE_CERT_SHA256\"",
            )
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

flutter {
    source = "../.."
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.rmtheis:tess-two:9.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}

tasks.configureEach {
    if (name == "packageDebugUnitTestForUnitTest") {
        dependsOn("copyFlutterAssetsDebug")
    }
}
