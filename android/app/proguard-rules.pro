# TripValue release ProGuard / R8 rules
# Keep crash diagnosis: Log.w and Log.e are NOT stripped.

# --- Strip verbose logging in release (keep w/e for diagnostics) ---
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# --- Flutter embedding ---
-keep class io.flutter.app.** { *; }
-keep class io.flutter.plugin.** { *; }
-keep class io.flutter.util.** { *; }
-keep class io.flutter.view.** { *; }
-keep class io.flutter.** { *; }
-keep class io.flutter.plugins.** { *; }
-dontwarn io.flutter.embedding.**

# --- Kotlin / coroutines metadata ---
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes InnerClasses
-keepattributes EnclosingMethod
-keepclassmembers class kotlin.Metadata { *; }

# --- ML Kit text recognition ---
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# --- Tesseract (tess-two) ---
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.rmtheis.** { *; }
-dontwarn com.googlecode.tesseract.android.**

# --- TripValue security & native entry points ---
-keep class com.example.tripvalue.security.** { *; }
-keep class com.example.tripvalue.MainActivity { *; }
-keep class com.example.tripvalue.MyAccessibilityService { *; }
-keep class com.example.tripvalue.OcrCaptureService { *; }
-keep class com.example.tripvalue.BuildConfig { *; }

# --- Accessibility & method channels ---
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# --- Supabase / auth (Dart-side; keep plugin registrants) ---
-keep class io.supabase.** { *; }
-dontwarn io.supabase.**

# --- Gson / JSON (device cache) ---
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# --- Preserve line numbers for crash reports ---
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
