# Targeted R8 / ProGuard rules (keeps only bundled offline ML Kit OCR reflection & native bridges)
-keep class com.google.android.gms.dynamite.descriptors.com.google.mlkit.dynamite.text.latin.ModuleDescriptor { *; }
-keep class com.google.mlkit.vision.text.bundled.** { *; }
-keep class com.google.mlkit.vision.text.latin.** { *; }
-keepclassmembers class * {
    native <methods>;
}

# Strip verbose/debug/info logs from third-party libraries in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
